package com.example

import android.app.Application
import android.content.Context
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AudioFileManager
import com.example.audio.AudioPlayer
import com.example.audio.AudioRecorder
import com.example.audio.SoundEffectsManager
import com.example.data.AppDatabase
import com.example.data.NotebookPreferences
import com.example.data.VoiceNoteDao
import com.example.data.VoiceNoteRepository
import com.example.data.VoiceNoteRepositoryImpl
import com.example.transcription.AudioTranscriber
import com.example.transcription.WhisperModelStatus
import com.example.ui.BottomTab
import com.example.ui.VoiceNoteViewModel
import com.example.ui.VoiceNotebookScreen
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BatchAndReminderFeedbackTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var dao: VoiceNoteDao
    private lateinit var audioFileManager: AudioFileManager
    private lateinit var repository: VoiceNoteRepository
    private lateinit var prefs: NotebookPreferences

    private val noopRecorder = object : AudioRecorder {
        override val isRecording: Boolean get() = false
        override val isPaused: Boolean get() = false
        override fun start(outputFile: File) = Result.success(Unit)
        override fun pause() = Result.success(Unit)
        override fun resume() = Result.success(Unit)
        override fun stop() = Result.failure<File>(IllegalStateException("unused"))
        override fun cancel() {}
        override fun getMaxAmplitude(): Int = 0
    }

    private val noopPlayer = object : AudioPlayer {
        override val isPlaying: Boolean get() = false
        override val currentPosition: Int get() = 0
        override val duration: Int get() = 0
        override fun play(file: File, onCompletion: () -> Unit, onError: (String) -> Unit) = Result.success(Unit)
        override fun pause() {}
        override fun resume() {}
        override fun stop() {}
        override fun seekTo(positionMs: Int) {}
        override fun release() {}
    }

    @Before
    fun setup() {
        app = ApplicationProvider.getApplicationContext()
        context = app
        context.getSharedPreferences("ai_voice_notebook_prefs", Context.MODE_PRIVATE)
            .edit().clear().commit()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        AppDatabase.setTestInstance(database)
        dao = database.voiceNoteDao()
        audioFileManager = AudioFileManager(context)
        repository = VoiceNoteRepositoryImpl(dao, audioFileManager)
        prefs = NotebookPreferences(context)
    }

    @After
    fun teardown() {
        AppDatabase.setTestInstance(null)
        database.close()
    }

    @Test
    fun reminderDetection_triggersHapticAndSoundFeedback_onlyWhenReminderDetected() = runBlocking<Unit> {
        var nextTranscript = "Remind me to take medicine in 10 minutes"
        val fakeTranscriber = object : AudioTranscriber {
            override fun getModelStatus() = WhisperModelStatus(
                isAvailable = true,
                modelFile = File(context.cacheDir, "ggml-tiny.bin").apply { writeText("model") },
                statusDescription = "Ready"
            )
            override suspend fun downloadModel(onProgress: (Float) -> Unit) = Result.success(File(""))
            override suspend fun transcribe(audioFile: File, language: String) = Result.success(nextTranscript)
            override fun release() {}
        }

        var reminderFeedbackCount = 0
        val spySoundEffects = object : SoundEffectsManager(context) {
            override fun playReminderDetectedSound() {
                reminderFeedbackCount++
                super.playReminderDetectedSound()
            }
        }

        // Disable cloud AI for reminder interpretation so deterministic local reminder detection runs
        prefs.setFullAiMode(false)

        val viewModel = VoiceNoteViewModel(
            application = app,
            repository = repository,
            audioRecorder = noopRecorder,
            audioPlayer = noopPlayer,
            audioFileManager = audioFileManager,
            audioTranscriber = fakeTranscriber,
            notebookPreferences = prefs,
            soundEffectsManager = spySoundEffects
        )

        val collectJob = launch(Dispatchers.Unconfined) {
            viewModel.uiState.collect {}
        }

        val reminderAudio = File(context.filesDir, "rem_audio.m4a").apply { writeText("audio") }
        val reminderNote = repository.saveNote(title = "Voice Note 1", file = reminderAudio, durationMs = 2000L)

        viewModel.startTranscribe(reminderNote)
        for (i in 1..40) {
            ShadowLooper.idleMainLooper()
            if (reminderFeedbackCount > 0 && repository.getNoteById(reminderNote.id)?.reminderTask != null) break
            delay(20)
        }
        assertEquals("Reminder detection should trigger haptic & sound feedback once", 1, reminderFeedbackCount)

        // Ordinary note without reminder intent must NOT trigger reminder detection feedback
        nextTranscript = "Bought groceries milk and eggs today"
        val regularAudio = File(context.filesDir, "reg_audio.m4a").apply { writeText("audio") }
        val regularNote = repository.saveNote(title = "Voice Note 2", file = regularAudio, durationMs = 2000L)

        viewModel.startTranscribe(regularNote)
        for (i in 1..40) {
            ShadowLooper.idleMainLooper()
            if (repository.getNoteById(regularNote.id)?.transcription == nextTranscript) break
            delay(20)
        }
        assertEquals("Ordinary non-reminder note must not trigger reminder feedback", 1, reminderFeedbackCount)

        // Verify bundled reminder sound asset is present and valid WAV
        val wavBytes = context.resources.openRawResource(R.raw.reminder_detected).use { it.readBytes() }
        assertTrue("Bundled reminder sound WAV should be non-empty", wavBytes.size > 44)
        assertEquals("RIFF", String(wavBytes, 0, 4))
        assertEquals("WAVE", String(wavBytes, 8, 4))

        collectJob.cancel()
    }

    @Test
    fun batchArchiveAndDelete_uiLongPressAndTopBarActions_workEndToEnd() {
        val f1 = File(context.filesDir, "batch_1.m4a").apply { writeText("audio1") }
        val f2 = File(context.filesDir, "batch_2.m4a").apply { writeText("audio2") }
        val f3 = File(context.filesDir, "batch_3.m4a").apply { writeText("audio3") }

        val (n1, n2, n3) = runBlocking {
            Triple(
                repository.saveNote(title = "First Recording", file = f1, durationMs = 3000L),
                repository.saveNote(title = "Second Recording", file = f2, durationMs = 4000L),
                repository.saveNote(title = "Third Recording", file = f3, durationMs = 5000L)
            )
        }

        val viewModel = VoiceNoteViewModel(
            application = app,
            repository = repository,
            audioRecorder = noopRecorder,
            audioPlayer = noopPlayer,
            audioFileManager = audioFileManager,
            notebookPreferences = prefs
        )

        composeTestRule.setContent {
            MyApplicationTheme {
                VoiceNotebookScreen(viewModel = viewModel)
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            !viewModel.uiState.value.isLoading &&
                viewModel.uiState.value.notes.size == 3 &&
                composeTestRule.onAllNodes(androidx.compose.ui.test.hasTestTag("note_card_${n3.id}")).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.waitForIdle()

        // 1. Long-press newest card (title/header area) to enter selection mode
        composeTestRule.onNodeWithTag("note_card_${n3.id}").performTouchInput {
            longClick(androidx.compose.ui.geometry.Offset(width * 0.35f, height * 0.16f))
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("batch_selection_top_bar").assertIsDisplayed()
        composeTestRule.onNodeWithTag("batch_selection_count_text").assertTextEquals("1 selected")

        // 2. Tap second card to add it to batch selection
        composeTestRule.onNodeWithTag("note_card_${n2.id}").performTouchInput {
            click(androidx.compose.ui.geometry.Offset(width * 0.35f, height * 0.16f))
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("batch_selection_count_text").assertTextEquals("2 selected")

        // 3. Batch archive the 2 selected cards
        composeTestRule.onNodeWithTag("batch_archive_button").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            viewModel.uiState.value.archivedNotesCount == 2
        }
        composeTestRule.waitForIdle()

        assertEquals(2, viewModel.uiState.value.archivedNotesCount)
        assertEquals(1, viewModel.uiState.value.totalNotesCount)
        assertFalse(viewModel.uiState.value.isSelectionMode)

        // 4. Switch to Archives tab, long-press, select all, and batch delete
        composeTestRule.onNodeWithTag("bottom_tab_archives").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            viewModel.uiState.value.selectedTab == BottomTab.ARCHIVES &&
                viewModel.uiState.value.notes.size == 2 &&
                composeTestRule.onAllNodes(androidx.compose.ui.test.hasTestTag("note_card_${n3.id}")).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("note_card_${n3.id}").performTouchInput {
            longClick(androidx.compose.ui.geometry.Offset(width * 0.35f, height * 0.16f))
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("batch_select_all_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("batch_selection_count_text").assertTextEquals("2 selected")

        composeTestRule.onNodeWithTag("batch_delete_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("batch_delete_confirmation_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("confirm_batch_delete_button").performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            viewModel.uiState.value.allNotesCount == 1
        }
        composeTestRule.waitForIdle()

        assertEquals(1, viewModel.uiState.value.allNotesCount)
        assertEquals(0, viewModel.uiState.value.archivedNotesCount)
        assertFalse("Archived note 3 audio should be deleted", f3.exists())
        assertFalse("Archived note 2 audio should be deleted", f2.exists())
        assertTrue("Remaining note 1 audio should remain intact", f1.exists())
        val remaining = runBlocking { repository.getAllNotesSnapshot() }
        assertEquals(n1.id, remaining.single().id)
    }

    @Test
    fun apiProfilesSection_displaysMaskedBackupKeyFirstAndLastChars_andActiveInUseIndicator() {
        val keyStorage = com.example.ai.security.SecureKeyStorage(context)
        keyStorage.clearAllKeysForTesting()
        keyStorage.saveProfileKey(
            com.example.data.NotebookPreferences.MAIN_GEMINI_PROFILE_ID,
            "TEST_MAIN_000000000000000000000000"
        )
        keyStorage.saveProfileKey(
            "backup_1",
            "TEST_KEY_J_0000000000000000000000000000000000_END111"
        )
        keyStorage.saveProfileKey(
            "backup_2",
            "TEST_KEY_K_0000000000000000000000000000000000_END222"
        )

        val profiles = listOf(
            com.example.ai.model.ApiProfile(
                id = com.example.data.NotebookPreferences.MAIN_GEMINI_PROFILE_ID,
                name = "Main Gemini API"
            ),
            com.example.ai.model.ApiProfile(
                id = "backup_1",
                name = "Work Backup"
            ),
            com.example.ai.model.ApiProfile(
                id = "backup_2",
                name = "Personal Backup"
            )
        )

        composeTestRule.setContent {
            MyApplicationTheme {
                androidx.compose.foundation.layout.Column(
                    modifier = androidx.compose.ui.Modifier.verticalScroll(rememberScrollState())
                ) {
                    com.example.ui.components.ApiProfilesSection(
                        profiles = profiles,
                        activeProfileId = "backup_1",
                        lastUsedProfileId = "backup_1",
                        lastUsedTaskLabel = "Audio Transcription",
                        lastUsedTimestampMs = System.currentTimeMillis(),
                        getMaskedKey = { p ->
                            keyStorage.getMaskedProfileKey(p.id, com.example.ai.model.AiProviderType.GEMINI)
                        },
                        onTestAndSaveMainKey = { _, _, _ -> },
                        onResetMainKeyToDefault = {},
                        onTestAndAddGeminiProfile = { _, _, _, _ -> },
                        onTestAndUpdateBackupProfile = { _, _, _, _ -> },
                        onSaveProfile = { _, _ -> },
                        onDeleteProfile = {},
                        onTestProfile = { _, _ -> }
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("active_gemini_key_banner").assertIsDisplayed()
        composeTestRule.onNodeWithTag("active_key_badge_backup_1").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("profile_key_preview_backup_1").performScrollTo().assertTextEquals("TEST_KEY_J••••END111")
        composeTestRule.onNodeWithTag("profile_key_preview_backup_2").performScrollTo().assertTextEquals("TEST_KEY_K••••END222")
        composeTestRule.onAllNodes(androidx.compose.ui.test.hasTestTag("active_key_badge_default_gemini"))
            .fetchSemanticsNodes().let { assertTrue("Main key should not show In Use while backup_1 is active", it.isEmpty()) }
    }
}
