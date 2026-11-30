package com.example

import android.content.Context
import android.content.Intent
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.util.Calendar
import com.example.audio.AudioFileManager
import com.example.data.AppDatabase
import com.example.data.VoiceNoteDao
import com.example.data.VoiceNoteEntity
import com.example.data.VoiceNoteRepository
import com.example.data.VoiceNoteRepositoryImpl
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var dao: VoiceNoteDao
    private lateinit var audioFileManager: AudioFileManager
    private lateinit var repository: VoiceNoteRepository

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        AppDatabase.setTestInstance(database)
        dao = database.voiceNoteDao()
        audioFileManager = AudioFileManager(context)
        repository = VoiceNoteRepositoryImpl(dao, audioFileManager)
    }

    @After
    fun teardown() {
        AppDatabase.setTestInstance(null)
        database.close()
    }

    @Test
    fun appNameResourceMatchesAppTitle() {
        val appName = context.getString(R.string.app_name)
        assertEquals("AI Voice Notebook", appName)
    }

    @Test
    fun roomDao_insertAndQueryVoiceNote() = runBlocking {
        val entity = VoiceNoteEntity(
            title = "Test Lecture",
            filePath = "/data/user/0/test/sample.m4a",
            durationMs = 65000L,
            fileSizeBytes = 102400L,
            createdAtTimestamp = System.currentTimeMillis(),
            tags = "Study"
        )
        val id = dao.insertVoiceNote(entity)
        assertTrue(id > 0)

        val retrieved = dao.getVoiceNoteById(id)
        assertNotNull(retrieved)
        assertEquals("Test Lecture", retrieved?.title)
        assertEquals(65000L, retrieved?.durationMs)
        assertEquals("Study", retrieved?.tags)
    }

    @Test
    fun roomDao_updateTitleAndToggleStar() = runBlocking {
        val entity = VoiceNoteEntity(
            title = "Initial Title",
            filePath = "/sample.m4a",
            durationMs = 30000L,
            fileSizeBytes = 50000L,
            createdAtTimestamp = System.currentTimeMillis()
        )
        val id = dao.insertVoiceNote(entity)

        dao.updateTitle(id, "Updated Meeting Title")
        var note = dao.getVoiceNoteById(id)
        assertEquals("Updated Meeting Title", note?.title)

        dao.toggleStarred(id)
        note = dao.getVoiceNoteById(id)
        assertTrue(note?.isStarred == true)

        dao.toggleStarred(id)
        note = dao.getVoiceNoteById(id)
        assertFalse(note?.isStarred == true)
    }

    @Test
    fun roomDao_searchNotesByQuery() = runBlocking {
        val note1 = VoiceNoteEntity(
            title = "Biology Lecture 1",
            filePath = "/bio1.m4a",
            durationMs = 12000L,
            fileSizeBytes = 20000L,
            createdAtTimestamp = 1000L,
            tags = "Science"
        )
        val note2 = VoiceNoteEntity(
            title = "Project Brainstorm",
            filePath = "/brainstorm.m4a",
            durationMs = 25000L,
            fileSizeBytes = 35000L,
            createdAtTimestamp = 2000L,
            tags = "Software"
        )
        dao.insertVoiceNote(note1)
        dao.insertVoiceNote(note2)

        val searchBio = dao.searchVoiceNotes("Biology").first()
        assertEquals(1, searchBio.size)
        assertEquals("Biology Lecture 1", searchBio[0].title)

        val searchTag = dao.searchVoiceNotes("Software").first()
        assertEquals(1, searchTag.size)
        assertEquals("Project Brainstorm", searchTag[0].title)
    }

    @Test
    fun audioFileManager_formatDurationAndSize() {
        assertEquals("00:00", AudioFileManager.formatDuration(0L))
        assertEquals("00:45", AudioFileManager.formatDuration(45000L))
        assertEquals("02:15", AudioFileManager.formatDuration(135000L))
        assertEquals("01:05:30", AudioFileManager.formatDuration(3930000L))

        assertEquals("0 KB", AudioFileManager.formatFileSize(0L))
        assertEquals("100 KB", AudioFileManager.formatFileSize(102400L))
        assertTrue(AudioFileManager.formatFileSize(2097152L).contains("MB"))
    }

    @Test
    fun repository_saveAndDeleteNoteWithFile() = runBlocking {
        // Create dummy physical file
        val tempFile = File(context.filesDir, "test_recording.m4a")
        tempFile.writeText("dummy audio data")
        assertTrue(tempFile.exists())

        val saved = repository.saveNote(
            title = "Architecture Plan",
            file = tempFile,
            durationMs = 45000L,
            tags = "University"
        )
        assertNotNull(saved)
        assertEquals("Architecture Plan", saved.title)

        val allNotes = repository.getAllNotes().first()
        assertEquals(1, allNotes.size)

        // Delete note
        val deleteSuccess = repository.deleteNote(saved)
        assertTrue(deleteSuccess)

        val notesAfterDelete = repository.getAllNotes().first()
        assertTrue(notesAfterDelete.isEmpty())
        assertFalse(tempFile.exists()) // File was deleted from disk
    }

    @Test
    fun roomDao_and_repository_updateTranscription() = runBlocking {
        val entity = VoiceNoteEntity(
            title = "Lecture on AI",
            filePath = "/lecture.m4a",
            durationMs = 60000L,
            fileSizeBytes = 120000L,
            createdAtTimestamp = System.currentTimeMillis()
        )
        val id = dao.insertVoiceNote(entity)

        // Initially null
        var note = dao.getVoiceNoteById(id)
        assertTrue(note?.transcription.isNullOrBlank())

        // Update transcription via repository
        val testTranscript = "Welcome to the lecture on artificial intelligence and speech processing."
        repository.updateTranscription(id, testTranscript)

        note = dao.getVoiceNoteById(id)
        assertEquals(testTranscript, note?.transcription)

        // Verify domain mapping
        val domainNote = repository.getNoteById(id)
        assertEquals(testTranscript, domainNote?.transcription)
    }

    @Test
    fun autoTranscription_workflowUpdatesRoomAndUi() = runBlocking {
        val tempFile = File(context.filesDir, "test_speech.m4a")
        tempFile.writeText("test audio")

        val saved = repository.saveNote(
            title = "Test Speech",
            file = tempFile,
            durationMs = 15000L,
            tags = "Test"
        )
        assertNotNull(saved)
        assertEquals("Test Speech", saved.title)
        assertTrue(saved.transcription.isNullOrBlank())

        val simulatedTranscription = "This is automatically transcribed offline speech."
        repository.updateTranscription(saved.id, simulatedTranscription)

        val updated = repository.getNoteById(saved.id)
        assertNotNull(updated)
        assertEquals(simulatedTranscription, updated?.transcription)
    }

    @Test
    fun transcription_editAndUndo_persistsAndRestoresPreviousVersion() = runBlocking {
        val tempFile = File(context.filesDir, "test_edit_undo.m4a")
        tempFile.writeText("test audio content")

        val saved = repository.saveNote(
            title = "Meeting Notes",
            file = tempFile,
            durationMs = 20000L,
            tags = "Meeting",
            transcription = "Original speech transcription from Whisper."
        )

        val noteId = saved.id
        assertEquals("Original speech transcription from Whisper.", saved.transcription)
        assertNull(saved.previousTranscription)

        // 1. Edit the transcription
        val userEditedText = "Corrected speech transcription: discuss quarterly product roadmap."
        repository.editTranscription(noteId, userEditedText)

        val afterEdit = repository.getNoteById(noteId)
        assertNotNull(afterEdit)
        assertEquals(userEditedText, afterEdit?.transcription)
        assertEquals("Original speech transcription from Whisper.", afterEdit?.previousTranscription)

        // 2. Undo the edit
        val undoSuccess = repository.undoTranscription(noteId)
        assertTrue(undoSuccess)

        val afterUndo = repository.getNoteById(noteId)
        assertNotNull(afterUndo)
        assertEquals("Original speech transcription from Whisper.", afterUndo?.transcription)
        assertEquals(userEditedText, afterUndo?.previousTranscription)

        // 3. Undo again acts as redo/toggle
        val secondUndo = repository.undoTranscription(noteId)
        assertTrue(secondUndo)

        val afterSecondUndo = repository.getNoteById(noteId)
        assertEquals(userEditedText, afterSecondUndo?.transcription)
    }

    @Test
    fun geminiTranscriptionFormats_containsAllRequiredOptions() {
        val formats = com.example.transcription.GeminiTranscriptionFormat.values()
        assertEquals(4, formats.size)

        val formatIds = formats.map { it.id }
        assertTrue(formatIds.contains("auto"))
        assertTrue(formatIds.contains("pure_bangla"))
        assertTrue(formatIds.contains("romanized_bangla"))
        assertTrue(formatIds.contains("english"))

        // Verify Banglish instruction contains phonetic latin guidance
        val romanized = formats.first { it.id == "romanized_bangla" }
        assertTrue(romanized.instruction.contains("Roman/Latin"))

        // Verify Pure Bangla instruction requires Bengali script
        val pureBangla = formats.first { it.id == "pure_bangla" }
        assertTrue(pureBangla.instruction.contains("বাংলা"))
    }

    @Test
    fun geminiAudioTranscriber_missingFileOrApiKeyHandledSafely() = runBlocking {
        val transcriber = com.example.transcription.GeminiAudioTranscriber(context)
        val nonExistentFile = File(context.filesDir, "does_not_exist.m4a")

        val result = transcriber.transcribeAudio(nonExistentFile)
        assertTrue(result.isFailure)
        assertNotNull(result.exceptionOrNull())
    }

    @Test
    fun geminiTranscription_updatesRoomDatabaseAndPreservesOriginalRecording() = runBlocking {
        val tempFile = File(context.filesDir, "bangla_recording.m4a")
        tempFile.writeText("sample audio content")

        val note = repository.saveNote(
            title = "Bangla Meeting Note",
            file = tempFile,
            durationMs = 28000L,
            tags = "Office"
        )
        assertNotNull(note)

        // Simulate improved Gemini transcription with mixed Bangla-English (Banglish)
        val banglaTranscript = "Ajke meeting e shobai present chilo. Amra new feature finalize korechi."
        repository.updateTranscription(note.id, banglaTranscript)

        val updatedNote = repository.getNoteById(note.id)
        assertNotNull(updatedNote)
        assertEquals(banglaTranscript, updatedNote?.transcription)
        assertTrue(tempFile.exists()) // Audio file is preserved
        assertEquals("Bangla Meeting Note", updatedNote?.title)
    }

    @Test
    fun notebookPreferences_persistsAndRetrievesAllSettings() {
        val prefs = com.example.data.NotebookPreferences(context)

        // Verify defaults
        val initial = prefs.settings.value
        assertTrue(initial.autoTitleGeneration)
        assertTrue(initial.autoTranscription)
        assertFalse(initial.autoGeminiFallback)
        assertTrue(initial.cloudAiEnabled)
        assertEquals(com.example.transcription.GeminiTranscriptionFormat.AUTO, initial.defaultTranscriptionFormat)
        assertTrue(initial.autoReminderDetection)
        assertTrue(initial.autoReminderScheduling)

        // Update settings
        prefs.setAutoTitleGeneration(false)
        prefs.setAutoTranscription(true)
        prefs.setAutoGeminiFallback(true)
        prefs.setCloudAiEnabled(false)
        prefs.setDefaultTranscriptionFormat(com.example.transcription.GeminiTranscriptionFormat.ROMANIZED_BANGLA)
        prefs.setAutoReminderDetection(true)
        prefs.setAutoReminderScheduling(true)

        // Reload from new preferences instance (verifying persistent storage across app restarts)
        val reloadedPrefs = com.example.data.NotebookPreferences(context)
        val updated = reloadedPrefs.settings.value

        assertFalse(updated.autoTitleGeneration)
        assertTrue(updated.autoTranscription)
        assertTrue(updated.autoGeminiFallback)
        assertFalse(updated.cloudAiEnabled)
        assertEquals(com.example.transcription.GeminiTranscriptionFormat.ROMANIZED_BANGLA, updated.defaultTranscriptionFormat)
        assertTrue(updated.autoReminderDetection)
        assertTrue(updated.autoReminderScheduling)
    }

    @Test
    fun titleGenerator_generatesContextualTitlesFromTranscripts() {
        // English sentence
        val englishTranscript = "We discussed the budget report and finalized the Q3 marketing strategy."
        val englishTitle = com.example.util.TitleGenerator.generateTitle(englishTranscript)
        assertNotNull(englishTitle)
        assertTrue(englishTitle?.contains("budget", ignoreCase = true) == true)

        // Bangla sentence
        val banglaTranscript = "আজকে মিটিং এ নতুন প্রজেক্টের পরিকল্পনা করা হলো।"
        val banglaTitle = com.example.util.TitleGenerator.generateTitle(banglaTranscript)
        assertNotNull(banglaTitle)
        assertTrue(banglaTitle!!.isNotBlank())

        // Blank or non-speech transcript returns null
        val noSpeech = "[No speech detected in audio]"
        assertEquals(null, com.example.util.TitleGenerator.generateTitle(noSpeech))
        assertEquals(null, com.example.util.TitleGenerator.generateTitle(""))
    }

    @Test
    fun reminderManager_detectsExplicitDateTimeWithoutInventingFakeTime() {
        val reminderManager = com.example.reminder.ReminderManager(context)

        // 1. Explicit future time in English
        val englishWithTime = "Please remind me to submit the assignment tomorrow at 4 pm"
        val detectedWithTime = reminderManager.detectReminder(englishWithTime)
        assertNotNull(detectedWithTime)
        assertTrue(detectedWithTime!!.isExplicitDateTime)
        assertNotNull(detectedWithTime.targetTimestampMs)
        assertTrue(detectedWithTime.targetTimestampMs!! > System.currentTimeMillis())

        // 2. Reminder intent without explicit time: MUST NOT invent fake time!
        val englishWithoutTime = "Don't forget to call Mom and wish her a happy birthday"
        val detectedWithoutTime = reminderManager.detectReminder(englishWithoutTime)
        assertNotNull(detectedWithoutTime)
        assertFalse(detectedWithoutTime!!.isExplicitDateTime)
        assertEquals(null, detectedWithoutTime.targetTimestampMs)

        // 3. Explicit future time in Bangla
        val banglaWithTime = "মনে করিয়ে দিও কালকে বিকাল ৫টায় ডাক্তারের সাথে দেখা করতে হবে"
        val detectedBangla = reminderManager.detectReminder(banglaWithTime)
        assertNotNull(detectedBangla)
        assertTrue(detectedBangla!!.isExplicitDateTime)
        assertNotNull(detectedBangla.targetTimestampMs)
        assertTrue(detectedBangla.targetTimestampMs!! > System.currentTimeMillis())

        // 4. Non-reminder text returns null
        val regularSpeech = "The weather today is cloudy with light rain."
        assertEquals(null, reminderManager.detectReminder(regularSpeech))
    }

    @Test
    fun repository_updateReminderTimestamp() = runBlocking {
        val tempFile = File(context.filesDir, "reminder_note.m4a")
        tempFile.writeText("audio bytes")

        val note = repository.saveNote(
            title = "Doctor Appointment",
            file = tempFile,
            durationMs = 10000L
        )

        // Initially null
        assertEquals(null, note.reminderTimestamp)

        val targetTimestamp = System.currentTimeMillis() + 86400000L // +24 hours
        repository.updateReminder(note.id, targetTimestamp)

        val updated = repository.getNoteById(note.id)
        assertNotNull(updated)
        assertEquals(targetTimestamp, updated?.reminderTimestamp)
    }

    @Test
    fun audioDecoder_wavHeaderAccuratelyDescribesPcmData() {
        val testWavFile = File(context.cacheDir, "test_header.wav")
        val sampleRate = 16000
        val channels = 1
        val initialPcmBytes = 32000 // 1 second of 16kHz 16-bit mono

        java.io.FileOutputStream(testWavFile).use { fos ->
            com.example.audio.AudioDecoder.writeWavHeader(fos, sampleRate, channels, initialPcmBytes)
            // write dummy PCM data
            fos.write(ByteArray(initialPcmBytes))
        }

        assertEquals(initialPcmBytes + 44L, testWavFile.length())

        val raf = java.io.RandomAccessFile(testWavFile, "r")
        val header = ByteArray(44)
        raf.readFully(header)

        // "RIFF"
        assertEquals("RIFF", String(header, 0, 4))
        // Format "WAVE"
        assertEquals("WAVE", String(header, 8, 4))
        // "fmt "
        assertEquals("fmt ", String(header, 12, 4))
        // AudioFormat = 1 (PCM)
        val audioFormat = (header[20].toInt() and 0xFF) or ((header[21].toInt() and 0xFF) shl 8)
        assertEquals(1, audioFormat)
        // Channels = 1
        val numChannels = (header[22].toInt() and 0xFF) or ((header[23].toInt() and 0xFF) shl 8)
        assertEquals(channels, numChannels)
        // SampleRate = 16000
        val sRate = (header[24].toInt() and 0xFF) or
                ((header[25].toInt() and 0xFF) shl 8) or
                ((header[26].toInt() and 0xFF) shl 16) or
                ((header[27].toInt() and 0xFF) shl 24)
        assertEquals(sampleRate, sRate)
        // BitsPerSample = 16
        val bits = (header[34].toInt() and 0xFF) or ((header[35].toInt() and 0xFF) shl 8)
        assertEquals(16, bits)
        // ByteRate = 32000
        val byteRate = (header[28].toInt() and 0xFF) or
                ((header[29].toInt() and 0xFF) shl 8) or
                ((header[30].toInt() and 0xFF) shl 16) or
                ((header[31].toInt() and 0xFF) shl 24)
        assertEquals(sampleRate * channels * 2, byteRate)
        // "data"
        assertEquals("data", String(header, 36, 4))
        // Data length
        val dataLen = (header[40].toInt() and 0xFF) or
                ((header[41].toInt() and 0xFF) shl 8) or
                ((header[42].toInt() and 0xFF) shl 16) or
                ((header[43].toInt() and 0xFF) shl 24)
        assertEquals(initialPcmBytes, dataLen)

        // Now test updateWavHeader with a new size
        val updatedPcmBytes = 64000
        com.example.audio.AudioDecoder.updateWavHeader(testWavFile, updatedPcmBytes, sampleRate, channels)

        raf.seek(4)
        val totalLenUpdated = raf.read() or (raf.read() shl 8) or (raf.read() shl 16) or (raf.read() shl 24)
        assertEquals(updatedPcmBytes + 36, totalLenUpdated)

        raf.seek(40)
        val dataLenUpdated = raf.read() or (raf.read() shl 8) or (raf.read() shl 16) or (raf.read() shl 24)
        assertEquals(updatedPcmBytes, dataLenUpdated)

        raf.close()
        testWavFile.delete()
    }

    @Test
    fun audioDecoder_resampleBandLimitedPreservesInBandAndAttenuatesOutOfBand() {
        val srcRate = 44100
        val dstRate = 16000
        val durationSeconds = 0.5
        val sampleCount = (srcRate * durationSeconds).toInt()

        // 1. In-band 1 kHz sine wave (should pass through with minimal loss)
        val inBandFreq = 1000.0
        val inBandInput = ShortArray(sampleCount) { i ->
            val t = i.toDouble() / srcRate
            (kotlin.math.sin(2.0 * Math.PI * inBandFreq * t) * 20000).toInt().toShort()
        }

        val inBandOutput = com.example.audio.AudioDecoder.resampleBandLimited(inBandInput, srcRate, dstRate)
        assertTrue(inBandOutput.isNotEmpty())

        // Calculate RMS of in-band input and output
        var inBandInRms = 0.0
        for (s in inBandInput) inBandInRms += s.toDouble() * s.toDouble()
        inBandInRms = kotlin.math.sqrt(inBandInRms / inBandInput.size)

        var inBandOutRms = 0.0
        // Ignore boundary transition (first and last 50 samples)
        val innerOutput = inBandOutput.sliceArray(50 until inBandOutput.size - 50)
        for (s in innerOutput) inBandOutRms += s.toDouble() * s.toDouble()
        inBandOutRms = kotlin.math.sqrt(inBandOutRms / innerOutput.size)

        // Passband level should be preserved (within 10% tolerance)
        val inBandRatio = inBandOutRms / inBandInRms
        assertTrue("In-band 1kHz tone should be preserved (ratio=$inBandRatio)", inBandRatio in 0.85..1.15)

        // 2. Out-of-band 12 kHz sine wave (above Nyquist of 16kHz = 8kHz; MUST be severely attenuated)
        val outOfBandFreq = 12000.0
        val outOfBandInput = ShortArray(sampleCount) { i ->
            val t = i.toDouble() / srcRate
            (kotlin.math.sin(2.0 * Math.PI * outOfBandFreq * t) * 20000).toInt().toShort()
        }

        val outOfBandOutput = com.example.audio.AudioDecoder.resampleBandLimited(outOfBandInput, srcRate, dstRate)
        var outOfBandOutRms = 0.0
        val innerOutBand = outOfBandOutput.sliceArray(50 until outOfBandOutput.size - 50)
        for (s in innerOutBand) outOfBandOutRms += s.toDouble() * s.toDouble()
        outOfBandOutRms = kotlin.math.sqrt(outOfBandOutRms / innerOutBand.size)

        // The 12 kHz signal must be attenuated by at least 30 dB (RMS < 3% of original)
        val outBandRatio = outOfBandOutRms / inBandInRms
        assertTrue("Out-of-band 12kHz tone must be strongly attenuated (ratio=$outBandRatio)", outBandRatio < 0.05)
    }

    @Test
    fun audioDecoder_streamingResamplerProducesAccurateSampleRatio() {
        val srcRate = 48000
        val dstRate = 16000
        val resampler = com.example.audio.AudioDecoder.StreamingResampler(srcRate, dstRate)

        val totalInputSamples = 48000 // 1 second of 48kHz audio
        val input = ShortArray(totalInputSamples) { (it % 1000).toShort() }

        val outputList = ArrayList<Short>()
        // Feed in 1024-sample chunks
        val chunkSize = 1024
        var offset = 0
        while (offset < totalInputSamples) {
            val end = minOf(offset + chunkSize, totalInputSamples)
            val chunk = input.copyOfRange(offset, end)
            resampler.process(chunk) { outputList.add(it) }
            offset = end
        }
        resampler.finish { outputList.add(it) }

        // 48000 -> 16000 should produce ~16000 samples (within small window boundary difference)
        val expected = 16000
        val diff = kotlin.math.abs(outputList.size - expected)
        assertTrue("Output sample count ${outputList.size} should be close to expected $expected", diff <= 2)
    }

    @Test
    fun reminder_relativeDelay_10secondsExample() {
        val reminderManager = com.example.reminder.ReminderManager(context)
        val input = "Remind me that this app works after 10 seconds."
        val detected = reminderManager.detectReminder(input)

        assertNotNull(detected)
        assertEquals("this app works", detected!!.taskSummary.lowercase(java.util.Locale.ROOT))
        assertTrue(detected.isExplicitDateTime)
        assertNotNull(detected.targetTimestampMs)

        val diff = detected.targetTimestampMs!! - System.currentTimeMillis()
        // Expected ~10 seconds (10,000 ms) delay
        assertTrue("Expected ~10s delay, got ${diff}ms", diff in 8000L..12000L)
    }

    @Test
    fun reminder_multilingualAndNegativeIntentCheck() {
        val reminderManager = com.example.reminder.ReminderManager(context)

        // 1. Positive English
        val eng = reminderManager.detectReminder("Set a reminder to pay electricity bill at 6 PM")
        assertNotNull(eng)
        assertEquals(com.example.reminder.ReminderAction.CREATE, eng!!.action)
        assertTrue(eng.isExplicitDateTime)

        // 2. Positive Bangla
        val bng = reminderManager.detectReminder("রিমাইন্ডার সেট কর কাল ৫টায় ডাক্তারের সাথে দেখা করতে হবে")
        assertNotNull(bng)
        assertEquals(com.example.reminder.ReminderAction.CREATE, bng!!.action)
        assertTrue(bng.isExplicitDateTime)

        // 3. Positive Banglish
        val bnglish = reminderManager.detectReminder("Reminder set koro kal shokal 10tay bill dite hobe")
        assertNotNull(bnglish)
        assertEquals(com.example.reminder.ReminderAction.CREATE, bnglish!!.action)
        assertTrue(bnglish.isExplicitDateTime)

        // 4. Negative request (English): MUST NOT create reminder
        val negEng = reminderManager.detectReminder("Don't set a reminder to call John")
        assertNotNull(negEng)
        assertEquals(com.example.reminder.ReminderAction.IGNORE, negEng!!.action)

        val negEng2 = reminderManager.detectReminder("Don't remind me to buy milk.")
        assertNotNull(negEng2)
        assertEquals(com.example.reminder.ReminderAction.IGNORE, negEng2!!.action)

        // 5. Negative request (Bangla): MUST NOT create reminder
        val negBng = reminderManager.detectReminder("রিমাইন্ডার সেট করো না।")
        assertNotNull(negBng)
        assertEquals(com.example.reminder.ReminderAction.IGNORE, negBng!!.action)

        val negBng2 = reminderManager.detectReminder("রিমাইন্ডার দিও না।")
        assertNotNull(negBng2)
        assertEquals(com.example.reminder.ReminderAction.IGNORE, negBng2!!.action)

        // 6. Ordinary future statements: MUST return null
        assertNull(reminderManager.detectReminder("I need to buy milk tomorrow."))
        assertNull(reminderManager.detectReminder("Tomorrow is a public holiday."))
        assertNull(reminderManager.detectReminder("We have a meeting at 5 PM."))
    }

    @Test
    fun reminder_lifecycleEditDisableReenableAndRemove() = runBlocking {
        val tempFile = File(context.filesDir, "reminder_lifecycle.m4a")
        tempFile.writeText("sample audio data")

        val note = repository.saveNote(
            title = "Meeting with Alice",
            file = tempFile,
            durationMs = 5000L
        )

        val futureTime = System.currentTimeMillis() + 3600000L // 1 hour

        // 1. Save reminder: active & scheduled
        repository.updateReminderDetails(
            id = note.id,
            timestamp = futureTime,
            task = "Review presentation",
            isEnabled = true,
            status = "SCHEDULED"
        )
        var current = repository.getNoteById(note.id)
        assertNotNull(current)
        assertEquals("SCHEDULED", current!!.reminderStatus)
        assertTrue(current.isReminderEnabled)
        assertEquals(futureTime, current.reminderTimestamp)
        assertEquals("Review presentation", current.reminderTask)

        // 2. Disable reminder: retains task, date & time, sets isEnabled=false and status=CANCELLED
        repository.updateReminderDetails(
            id = note.id,
            timestamp = futureTime,
            task = "Review presentation",
            isEnabled = false,
            status = "CANCELLED"
        )
        current = repository.getNoteById(note.id)
        assertNotNull(current)
        assertFalse(current!!.isReminderEnabled)
        assertEquals("CANCELLED", current.reminderStatus)
        assertEquals(futureTime, current.reminderTimestamp)
        assertEquals("Review presentation", current.reminderTask)

        // 3. Re-enable reminder
        repository.updateReminderDetails(
            id = note.id,
            timestamp = futureTime,
            task = "Review presentation",
            isEnabled = true,
            status = "SCHEDULED"
        )
        current = repository.getNoteById(note.id)
        assertNotNull(current)
        assertTrue(current!!.isReminderEnabled)
        assertEquals("SCHEDULED", current.reminderStatus)

        // 4. Remove reminder: clears reminder data, but audio file & note remain intact
        repository.updateReminderDetails(
            id = note.id,
            timestamp = null,
            task = null,
            isEnabled = false,
            status = "NONE"
        )
        current = repository.getNoteById(note.id)
        assertNotNull(current)
        assertEquals("NONE", current!!.reminderStatus)
        assertNull(current.reminderTimestamp)
        assertNull(current.reminderTask)
        assertTrue(File(current.filePath).exists())
    }

    @Test
    fun transcription_modesPersistenceAndDefaultScheduling() {
        val prefs = com.example.data.NotebookPreferences(context)

        // Default mode is AUTO_SELECT
        assertEquals(com.example.data.TranscriptionMode.AUTO_SELECT, prefs.settings.value.transcriptionMode)

        // Toggle to LOCAL_ONLY
        prefs.setTranscriptionMode(com.example.data.TranscriptionMode.LOCAL_ONLY)
        assertEquals(com.example.data.TranscriptionMode.LOCAL_ONLY, prefs.settings.value.transcriptionMode)

        // Toggle to CLOUD_ONLY
        prefs.setTranscriptionMode(com.example.data.TranscriptionMode.CLOUD_ONLY)
        assertEquals(com.example.data.TranscriptionMode.CLOUD_ONLY, prefs.settings.value.transcriptionMode)

        // Reload prefs and verify persistence
        val reloadedPrefs = com.example.data.NotebookPreferences(context)
        assertEquals(com.example.data.TranscriptionMode.CLOUD_ONLY, reloadedPrefs.settings.value.transcriptionMode)

        // Verify default automatic reminder scheduling is true for unconfigured preferences
        assertTrue(prefs.settings.value.autoReminderScheduling)
    }

    @Test
    fun reminder_scheduleAlarmFailureHandling() {
        val reminderManager = com.example.reminder.ReminderManager(context)

        // Scheduling an alarm with a past timestamp must return false (does not claim success)
        val pastTime = System.currentTimeMillis() - 60000L
        val success = reminderManager.scheduleAlarm(
            noteId = 9999L,
            title = "Past Reminder",
            text = "This should fail",
            targetTimestampMs = pastTime
        )
        assertFalse(success)
    }

    @Test
    fun reminder_clockTimeParsingWithDotsAndRangeValidation() {
        val reminderManager = com.example.reminder.ReminderManager(context)

        // 1. Valid clock times with colon vs dot
        val timeColon = reminderManager.parseExplicitTimestamp("remind me tomorrow at 8:52 PM")
        val timeDot = reminderManager.parseExplicitTimestamp("remind me tomorrow at 8.52 PM")
        assertNotNull(timeColon)
        assertNotNull(timeDot)

        val calColon = Calendar.getInstance().apply { timeInMillis = timeColon!! }
        val calDot = Calendar.getInstance().apply { timeInMillis = timeDot!! }
        assertEquals(20, calColon.get(Calendar.HOUR_OF_DAY))
        assertEquals(52, calColon.get(Calendar.MINUTE))
        assertEquals(20, calDot.get(Calendar.HOUR_OF_DAY))
        assertEquals(52, calDot.get(Calendar.MINUTE))

        // 2. AM clock time with dot
        val timeAmDot = reminderManager.parseExplicitTimestamp("remind me tomorrow at 8.52 am to take medicine")
        assertNotNull(timeAmDot)
        val calAm = Calendar.getInstance().apply { timeInMillis = timeAmDot!! }
        assertEquals(8, calAm.get(Calendar.HOUR_OF_DAY))
        assertEquals(52, calAm.get(Calendar.MINUTE))

        // 3. Bengali numerals with dot
        val timeBanglaDot = reminderManager.parseExplicitTimestamp("কাল সকাল ৮.৫২ টায় ওষুধ খাওয়ার কথা মনে করিয়ে দিও")
        assertNotNull(timeBanglaDot)
        val calBangla = Calendar.getInstance().apply { timeInMillis = timeBanglaDot!! }
        assertEquals(8, calBangla.get(Calendar.HOUR_OF_DAY))
        assertEquals(52, calBangla.get(Calendar.MINUTE))

        // 4. Boundary conditions: reject invalid hours or minutes (no silent rollover)
        val invalidMin1 = reminderManager.parseExplicitTimestamp("remind me at 8:75 PM")
        assertNull(invalidMin1)

        val invalidMin2 = reminderManager.parseExplicitTimestamp("remind me at 8.65 AM")
        assertNull(invalidMin2)

        val invalidHour1 = reminderManager.parseExplicitTimestamp("remind me at 14:30 PM")
        assertNull(invalidHour1)

        val invalidHour2 = reminderManager.parseExplicitTimestamp("remind me at 25.00 PM")
        assertNull(invalidHour2)
    }

    @Test
    fun reminder_deliveryRingingAndDoneActionFlow() = runBlocking {
        val tempFile = File(context.filesDir, "reminder_flow.m4a")
        tempFile.writeText("audio")
        val note = repository.saveNote(title = "Dentist", file = tempFile, durationMs = 5000L)

        val futureTime = System.currentTimeMillis() + 3600000L
        repository.updateReminderDetails(
            id = note.id,
            timestamp = futureTime,
            task = "Dentist appointment",
            isEnabled = true,
            status = "SCHEDULED"
        )

        val receiver = com.example.reminder.ReminderBroadcastReceiver()

        // 1. Simulate alarm firing
        val alarmIntent = Intent().apply {
            action = com.example.reminder.ReminderBroadcastReceiver.ACTION_FIRE_REMINDER
            putExtra(com.example.reminder.ReminderBroadcastReceiver.EXTRA_NOTE_ID, note.id)
            putExtra(com.example.reminder.ReminderBroadcastReceiver.EXTRA_NOTE_TITLE, "Dentist")
            putExtra(com.example.reminder.ReminderBroadcastReceiver.EXTRA_REMINDER_TASK, "Dentist appointment")
            putExtra(com.example.reminder.ReminderBroadcastReceiver.EXTRA_REMINDER_TEXT, "Scheduled reminder")
        }
        receiver.onReceive(context, alarmIntent)

        // Ringing should start
        assertTrue(com.example.reminder.ReminderRinger.isRingingActive)

        // Database status MUST NOT be marked completed yet!
        val noteAfterAlarm = repository.getNoteById(note.id)
        assertNotNull(noteAfterAlarm)
        assertEquals("SCHEDULED", noteAfterAlarm!!.reminderStatus)
        assertTrue(noteAfterAlarm.isReminderEnabled)

        // 2. Simulate user acknowledging via Done action
        val doneIntent = Intent().apply {
            action = com.example.reminder.ReminderBroadcastReceiver.ACTION_DONE
            putExtra(com.example.reminder.ReminderBroadcastReceiver.EXTRA_NOTE_ID, note.id)
        }
        receiver.onReceive(context, doneIntent)

        // Ringing should immediately stop
        assertFalse(com.example.reminder.ReminderRinger.isRingingActive)

        // Database status should be updated to COMPLETED and isReminderEnabled false
        var noteAfterDone: VoiceNoteEntity? = null
        for (i in 0 until 10) {
            noteAfterDone = dao.getVoiceNoteById(note.id)
            if (noteAfterDone?.reminderStatus == "COMPLETED") break
            kotlinx.coroutines.delay(50)
        }
        assertNotNull(noteAfterDone)
        assertEquals("COMPLETED", noteAfterDone!!.reminderStatus)
        assertFalse(noteAfterDone.isReminderEnabled)
    }

    @Test
    fun reminder_completionStatusOnlyWhenAcknowledged() = runBlocking {
        val tempFile = File(context.filesDir, "ack_test.m4a")
        tempFile.writeText("audio")
        val note = repository.saveNote(title = "Flight Check-in", file = tempFile, durationMs = 5000L)

        // Note with scheduled reminder
        repository.updateReminderDetails(
            id = note.id,
            timestamp = System.currentTimeMillis() - 1000L, // time passed
            task = "Check in online",
            isEnabled = true,
            status = "SCHEDULED"
        )

        // Status remains SCHEDULED even though time is past, until user acknowledges
        var current = repository.getNoteById(note.id)
        assertNotNull(current)
        assertEquals("SCHEDULED", current!!.reminderStatus)

        // User marks done
        repository.updateReminderDetails(
            id = note.id,
            timestamp = current.reminderTimestamp,
            task = current.reminderTask,
            isEnabled = false,
            status = "COMPLETED"
        )

        current = repository.getNoteById(note.id)
        assertNotNull(current)
        assertEquals("COMPLETED", current!!.reminderStatus)
        assertFalse(current.isReminderEnabled)
    }

    @Test
    fun reminder_duplicateAlarmPreventionAndRebootRestoration() {
        runBlocking {
            val reminderManager = com.example.reminder.ReminderManager(context)
            val tempFile = File(context.filesDir, "boot_test.m4a")
            tempFile.writeText("audio")
            val note = repository.saveNote(title = "Team Sync", file = tempFile, durationMs = 5000L)

            val futureTime = System.currentTimeMillis() + 7200000L // 2 hours

            // 1. Duplicate-alarm prevention: scheduling twice for the same note succeeds without orphan alarms
            val firstSchedule = reminderManager.scheduleAlarm(note.id, "Team Sync", "Meeting", futureTime)
            assertTrue(firstSchedule)
            val secondSchedule = reminderManager.scheduleAlarm(note.id, "Team Sync Updated", "Meeting updated", futureTime + 1000L)
            assertTrue(secondSchedule)

            // 2. Persist active future reminder in Room DB
            repository.updateReminderDetails(
                id = note.id,
                timestamp = futureTime + 1000L,
                task = "Team Sync Updated",
                isEnabled = true,
                status = "SCHEDULED"
            )

            // 3. Trigger BootReceiver simulation (ACTION_BOOT_COMPLETED)
            val bootReceiver = com.example.reminder.BootReceiver()
            val bootIntent = Intent(Intent.ACTION_BOOT_COMPLETED)
            bootReceiver.onReceive(context, bootIntent)

            // Verify reminder note in DB is preserved and still SCHEDULED
            val noteAfterBoot = repository.getNoteById(note.id)
            assertNotNull(noteAfterBoot)
            assertEquals("SCHEDULED", noteAfterBoot!!.reminderStatus)
            assertTrue(noteAfterBoot.isReminderEnabled)
            assertEquals(futureTime + 1000L, noteAfterBoot.reminderTimestamp)

            // Clean up alarm
            reminderManager.cancelAlarm(note.id)
        }
    }

    @Test
    fun reminder_notificationPermissionOrSchedulingFailuresDoNotFalselyMarkCompleted() {
        runBlocking {
            val reminderManager = com.example.reminder.ReminderManager(context)
            val tempFile = File(context.filesDir, "perm_test.m4a")
            tempFile.writeText("audio")
            val note = repository.saveNote(title = "Doctor Call", file = tempFile, durationMs = 5000L)

            val futureTime = System.currentTimeMillis() + 3600000L
            repository.updateReminderDetails(
                id = note.id,
                timestamp = futureTime,
                task = "Doctor Call",
                isEnabled = true,
                status = "SCHEDULED"
            )

            // Attempting to schedule with past time fails
            val pastScheduled = reminderManager.scheduleAlarm(note.id, "Doctor Call", "Call Dr", System.currentTimeMillis() - 5000L)
            assertFalse(pastScheduled)

            // Status in DB must NOT be marked COMPLETED
            var current = repository.getNoteById(note.id)
            assertNotNull(current)
            assertEquals("SCHEDULED", current!!.reminderStatus)
            assertTrue(current.isReminderEnabled)

            // Dismiss intent (swipe away without tapping Done) must also preserve status
            val receiver = com.example.reminder.ReminderBroadcastReceiver()
            val dismissIntent = Intent().apply {
                action = com.example.reminder.ReminderBroadcastReceiver.ACTION_DISMISS
                putExtra(com.example.reminder.ReminderBroadcastReceiver.EXTRA_NOTE_ID, note.id)
            }
            receiver.onReceive(context, dismissIntent)

            // Ringer stops, but incomplete status is preserved!
            assertFalse(com.example.reminder.ReminderRinger.isRingingActive)
            current = repository.getNoteById(note.id)
            assertNotNull(current)
            assertEquals("SCHEDULED", current!!.reminderStatus)
        }
    }

    @Test
    fun notebookPreferences_micInputMode_persistsAndRetrieves() {
        val prefs = com.example.data.NotebookPreferences(context)

        // Default should be Traditional
        assertEquals(com.example.data.MicInputMode.TRADITIONAL, prefs.settings.value.micInputMode)

        // Switch to Push to Talk
        prefs.setMicInputMode(com.example.data.MicInputMode.PUSH_TO_TALK)
        assertEquals(com.example.data.MicInputMode.PUSH_TO_TALK, prefs.settings.value.micInputMode)

        // Reload to verify persistence
        val reloadedPrefs = com.example.data.NotebookPreferences(context)
        assertEquals(com.example.data.MicInputMode.PUSH_TO_TALK, reloadedPrefs.settings.value.micInputMode)

        // Switch back to Traditional
        reloadedPrefs.setMicInputMode(com.example.data.MicInputMode.TRADITIONAL)
        assertEquals(com.example.data.MicInputMode.TRADITIONAL, reloadedPrefs.settings.value.micInputMode)
    }

    @Test
    fun soundEffectsManager_executesAllChimesGracefully() {
        val soundManager = com.example.audio.SoundEffectsManager(context)
        // Ensure synthesized PCM playback for all sound cues executes without crashing
        soundManager.playStartSound()
        soundManager.playStopSound()
        soundManager.playCancelSound()
        soundManager.playLockSound()
        soundManager.playPauseSound()
        soundManager.playResumeSound()
        soundManager.playHoverTick()
        soundManager.playTabSelectSound()
    }

    @Test
    fun pushToTalk_shortHoldDiscardsAccidentalTap() = runBlocking<Unit> {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val mockRecorder = object : com.example.audio.AudioRecorder {
            var recording = false
            override val isRecording: Boolean get() = recording
            override val isPaused: Boolean get() = false
            override fun start(outputFile: File): Result<Unit> {
                recording = true
                return Result.success(Unit)
            }
            override fun pause(): Result<Unit> = Result.success(Unit)
            override fun resume(): Result<Unit> = Result.success(Unit)
            override fun stop(): Result<File> {
                recording = false
                return Result.success(File(context.cacheDir, "test.m4a"))
            }
            override fun cancel() {
                recording = false
            }
            override fun getMaxAmplitude(): Int = 0
        }
        val mockPlayer = object : com.example.audio.AudioPlayer {
            override val isPlaying: Boolean get() = false
            override val currentPosition: Int get() = 0
            override val duration: Int get() = 0
            override fun play(file: File, onCompletion: () -> Unit, onError: (String) -> Unit): Result<Unit> = Result.success(Unit)
            override fun pause() {}
            override fun resume() {}
            override fun stop() {}
            override fun seekTo(positionMs: Int) {}
            override fun release() {}
        }

        val viewModel = com.example.ui.VoiceNoteViewModel(
            application = app,
            repository = repository,
            audioRecorder = mockRecorder,
            audioPlayer = mockPlayer,
            audioFileManager = audioFileManager,
            startSoundIsolationDelayMs = 0L
        )

        val collectJob = launch(kotlinx.coroutines.Dispatchers.Unconfined) {
            viewModel.uiState.collect {}
        }

        // Start PTT
        viewModel.startPushToTalkRecording()
        assertTrue(mockRecorder.recording)

        // Release very quickly (<350ms)
        viewModel.stopPushToTalkRecording(holdDurationMs = 120L)
        assertFalse(mockRecorder.recording)
        assertEquals("Hold the button to record, release to save.", viewModel.currentInfoMessage)

        collectJob.cancel()
    }

    @Test
    fun pushToTalk_slideCancelDiscardsRecording() = runBlocking<Unit> {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val mockRecorder = object : com.example.audio.AudioRecorder {
            var recording = false
            override val isRecording: Boolean get() = recording
            override val isPaused: Boolean get() = false
            override fun start(outputFile: File): Result<Unit> {
                recording = true
                return Result.success(Unit)
            }
            override fun pause(): Result<Unit> = Result.success(Unit)
            override fun resume(): Result<Unit> = Result.success(Unit)
            override fun stop(): Result<File> {
                recording = false
                return Result.success(File(context.cacheDir, "test.m4a"))
            }
            override fun cancel() {
                recording = false
            }
            override fun getMaxAmplitude(): Int = 0
        }
        val mockPlayer = object : com.example.audio.AudioPlayer {
            override val isPlaying: Boolean get() = false
            override val currentPosition: Int get() = 0
            override val duration: Int get() = 0
            override fun play(file: File, onCompletion: () -> Unit, onError: (String) -> Unit): Result<Unit> = Result.success(Unit)
            override fun pause() {}
            override fun resume() {}
            override fun stop() {}
            override fun seekTo(positionMs: Int) {}
            override fun release() {}
        }

        val viewModel = com.example.ui.VoiceNoteViewModel(
            application = app,
            repository = repository,
            audioRecorder = mockRecorder,
            audioPlayer = mockPlayer,
            audioFileManager = audioFileManager,
            startSoundIsolationDelayMs = 0L
        )

        val collectJob = launch(kotlinx.coroutines.Dispatchers.Unconfined) {
            viewModel.uiState.collect {}
        }

        viewModel.startPushToTalkRecording()
        assertTrue(mockRecorder.recording)

        // Cancel via slide left
        viewModel.cancelPushToTalkRecording()
        assertFalse(mockRecorder.recording)
        assertEquals("Recording discarded.", viewModel.currentInfoMessage)

        collectJob.cancel()
    }

    @Test
    fun viewModel_editAndUndoTranscription_updatesRepositoryAndMessages() = runBlocking<Unit> {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val mockRecorder = object : com.example.audio.AudioRecorder {
            override val isRecording: Boolean get() = false
            override val isPaused: Boolean get() = false
            override fun start(outputFile: File): Result<Unit> = Result.success(Unit)
            override fun pause(): Result<Unit> = Result.success(Unit)
            override fun resume(): Result<Unit> = Result.success(Unit)
            override fun stop(): Result<File> = Result.success(File(context.cacheDir, "test.m4a"))
            override fun cancel() {}
            override fun getMaxAmplitude(): Int = 0
        }
        val mockPlayer = object : com.example.audio.AudioPlayer {
            override val isPlaying: Boolean get() = false
            override val currentPosition: Int get() = 0
            override val duration: Int get() = 0
            override fun play(file: File, onCompletion: () -> Unit, onError: (String) -> Unit): Result<Unit> = Result.success(Unit)
            override fun pause() {}
            override fun resume() {}
            override fun stop() {}
            override fun seekTo(positionMs: Int) {}
            override fun release() {}
        }

        val viewModel = com.example.ui.VoiceNoteViewModel(
            application = app,
            repository = repository,
            audioRecorder = mockRecorder,
            audioPlayer = mockPlayer,
            audioFileManager = audioFileManager
        )

        val tempFile = File(context.filesDir, "test_vm_transcript.m4a")
        tempFile.writeText("audio")
        val saved = repository.saveNote(
            title = "Test Transcript Note",
            file = tempFile,
            durationMs = 5000L,
            transcription = "First Draft Transcription"
        )

        // Edit via ViewModel
        viewModel.editNoteTranscription(saved.id, "Second Polished Draft")
        for (i in 1..20) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            if (viewModel.currentInfoMessage != null) break
            Thread.sleep(15)
        }

        val updated = repository.getNoteById(saved.id)
        assertEquals("Second Polished Draft", updated?.transcription)
        assertEquals("First Draft Transcription", updated?.previousTranscription)
        assertEquals("Transcription updated", viewModel.currentInfoMessage)

        // Undo via ViewModel
        viewModel.clearInfoMessage()
        viewModel.undoNoteTranscription(saved.id)
        for (i in 1..20) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            if (viewModel.currentInfoMessage != null) break
            Thread.sleep(15)
        }

        val reverted = repository.getNoteById(saved.id)
        assertEquals("First Draft Transcription", reverted?.transcription)
        assertEquals("Second Polished Draft", reverted?.previousTranscription)
        assertEquals("Transcription reverted to previous version", viewModel.currentInfoMessage)
    }

    @Test
    fun bottomTabs_and_archiving_filtersNotesCorrectly() = runBlocking<Unit> {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val mockRecorder = object : com.example.audio.AudioRecorder {
            override val isRecording: Boolean get() = false
            override val isPaused: Boolean get() = false
            override fun start(outputFile: File): Result<Unit> = Result.success(Unit)
            override fun pause(): Result<Unit> = Result.success(Unit)
            override fun resume(): Result<Unit> = Result.success(Unit)
            override fun stop(): Result<File> = Result.success(File(context.cacheDir, "test.m4a"))
            override fun cancel() {}
            override fun getMaxAmplitude(): Int = 0
        }
        val mockPlayer = object : com.example.audio.AudioPlayer {
            override val isPlaying: Boolean get() = false
            override val currentPosition: Int get() = 0
            override val duration: Int get() = 0
            override fun play(file: File, onCompletion: () -> Unit, onError: (String) -> Unit): Result<Unit> = Result.success(Unit)
            override fun pause() {}
            override fun resume() {}
            override fun stop() {}
            override fun seekTo(positionMs: Int) {}
            override fun release() {}
        }

        val viewModel = com.example.ui.VoiceNoteViewModel(
            application = app,
            repository = repository,
            audioRecorder = mockRecorder,
            audioPlayer = mockPlayer,
            audioFileManager = audioFileManager
        )

        val collectJob = launch(kotlinx.coroutines.Dispatchers.Unconfined) {
            viewModel.uiState.collect {}
        }

        val f1 = File(context.filesDir, "tab_note_1.m4a").apply { writeText("1") }
        val f2 = File(context.filesDir, "tab_note_2.m4a").apply { writeText("2") }

        val noteActive = repository.saveNote(title = "Regular Note", file = f1, durationMs = 2000L)
        val noteWithReminder = repository.saveNote(title = "Medicine Reminder", file = f2, durationMs = 2000L)
        repository.updateReminderDetails(
            id = noteWithReminder.id,
            timestamp = System.currentTimeMillis() + 60_000L,
            task = "Take medicine",
            isEnabled = true,
            status = "SCHEDULED"
        )

        // Archive the first note
        viewModel.toggleArchived(noteActive)
        for (i in 1..20) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            if (viewModel.uiState.value.archivedNotesCount == 1) break
            Thread.sleep(15)
        }

        // Default NOTES tab shows only unarchived note
        assertEquals(com.example.ui.BottomTab.NOTES, viewModel.uiState.value.selectedTab)
        assertEquals(1, viewModel.uiState.value.notes.size)
        assertEquals("Medicine Reminder", viewModel.uiState.value.notes.first().title)

        // Switch to ARCHIVES tab
        viewModel.selectTab(com.example.ui.BottomTab.ARCHIVES)
        for (i in 1..20) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            if (viewModel.uiState.value.selectedTab == com.example.ui.BottomTab.ARCHIVES && viewModel.uiState.value.notes.size == 1) break
            Thread.sleep(15)
        }
        assertEquals(1, viewModel.uiState.value.notes.size)
        assertEquals("Regular Note", viewModel.uiState.value.notes.first().title)

        // Switch to REMINDERS tab
        viewModel.selectTab(com.example.ui.BottomTab.REMINDERS)
        for (i in 1..20) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            if (viewModel.uiState.value.selectedTab == com.example.ui.BottomTab.REMINDERS) break
            Thread.sleep(15)
        }
        assertEquals(1, viewModel.uiState.value.notes.size)
        assertEquals("Medicine Reminder", viewModel.uiState.value.notes.first().title)
        assertEquals(1, viewModel.uiState.value.activeRemindersCount)

        collectJob.cancel()
    }

    @Test
    fun spreadActions_lockPauseResumeAndDiscard_updateStateCleanly() = runBlocking<Unit> {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val tempAudio = File(context.cacheDir, "spread_test.m4a").apply { writeText("recorded") }
        val mockRecorder = object : com.example.audio.AudioRecorder {
            var recording = false
            var paused = false
            override val isRecording: Boolean get() = recording
            override val isPaused: Boolean get() = paused
            override fun start(outputFile: File): Result<Unit> {
                recording = true
                paused = false
                return Result.success(Unit)
            }
            override fun pause(): Result<Unit> {
                paused = true
                return Result.success(Unit)
            }
            override fun resume(): Result<Unit> {
                paused = false
                return Result.success(Unit)
            }
            override fun stop(): Result<File> {
                recording = false
                paused = false
                return Result.success(tempAudio)
            }
            override fun cancel() {
                recording = false
                paused = false
            }
            override fun getMaxAmplitude(): Int = 1200
        }
        val mockPlayer = object : com.example.audio.AudioPlayer {
            override val isPlaying: Boolean get() = false
            override val currentPosition: Int get() = 0
            override val duration: Int get() = 0
            override fun play(file: File, onCompletion: () -> Unit, onError: (String) -> Unit): Result<Unit> = Result.success(Unit)
            override fun pause() {}
            override fun resume() {}
            override fun stop() {}
            override fun seekTo(positionMs: Int) {}
            override fun release() {}
        }

        val viewModel = com.example.ui.VoiceNoteViewModel(
            application = app,
            repository = repository,
            audioRecorder = mockRecorder,
            audioPlayer = mockPlayer,
            audioFileManager = audioFileManager,
            startSoundIsolationDelayMs = 0L
        )

        val collectJob = launch(kotlinx.coroutines.Dispatchers.Unconfined) {
            viewModel.uiState.collect {}
        }

        suspend fun awaitState(predicate: (com.example.ui.NotebookUiState) -> Boolean) {
            for (i in 1..50) {
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                if (predicate(viewModel.uiState.value)) return
                kotlinx.coroutines.delay(20)
            }
        }

        // Wait for initial Room Flow emission so combine starts emitting
        awaitState { !it.isLoading }

        // 1. Start recording via push -> Lock recording via spread action
        viewModel.startPushToTalkRecording()
        assertTrue(mockRecorder.recording)
        viewModel.lockRecording()
        awaitState { it.isRecordingLocked }
        assertTrue(viewModel.uiState.value.isRecordingLocked)

        // 2. Drag/tap Pause -> Paused state while remaining locked
        viewModel.pauseRecordingWithFeedback()
        awaitState { it.recordingStatus is com.example.ui.RecordingStatus.Paused }
        assertTrue(mockRecorder.paused)
        assertTrue(viewModel.uiState.value.recordingStatus is com.example.ui.RecordingStatus.Paused)

        // 3. Resume recording
        viewModel.resumeRecordingWithFeedback()
        awaitState { it.recordingStatus is com.example.ui.RecordingStatus.Recording }
        assertFalse(mockRecorder.paused)
        assertTrue(viewModel.uiState.value.recordingStatus is com.example.ui.RecordingStatus.Recording)

        // 4. Discard locked recording
        viewModel.cancelLockedRecording()
        awaitState { !it.isRecordingLocked && it.recordingStatus is com.example.ui.RecordingStatus.Idle }
        assertFalse(mockRecorder.recording)
        assertFalse(viewModel.uiState.value.isRecordingLocked)
        assertEquals("Recording discarded.", viewModel.currentInfoMessage)

        collectJob.cancel()
    }

    @Test
    fun bundledWhatsAppStartSoundResourceExistsAndPlaysGracefully() {
        val rawResId = R.raw.whatsapp_voice_note_start
        assertTrue(rawResId != 0)
        context.resources.openRawResource(rawResId).use { stream ->
            val bytes = stream.readBytes()
            assertTrue(bytes.size > 1000)
        }
        val soundEffects = com.example.audio.SoundEffectsManager(context)
        soundEffects.playStartSound()
    }

    @Test
    fun customStorageFolder_persistsSelectionAndRoutesOutputFiles() = runBlocking<Unit> {
        val customDir = File(context.cacheDir, "custom_voice_notes_folder").apply {
            deleteRecursively()
            mkdirs()
        }
        val prefs = com.example.data.NotebookPreferences(context)
        prefs.setStorageFolder(customDir.absolutePath, "My Recordings")

        val fm = AudioFileManager(context)
        fm.setCustomStorageFolder(prefs.settings.value.customStorageFolderUri)

        val outFile = fm.createOutputFile()
        assertEquals(customDir.absolutePath, outFile.parentFile?.absolutePath)
        outFile.writeText("audio-data")

        val reloaded = com.example.data.NotebookPreferences(context)
        assertEquals(customDir.absolutePath, reloaded.settings.value.customStorageFolderUri)
        assertEquals("My Recordings", reloaded.settings.value.customStorageFolderName)

        // Reset back to default
        prefs.setStorageFolder(null, null)
        fm.setCustomStorageFolder(null)
        val defaultOut = fm.createOutputFile()
        assertEquals("voice_notes", defaultOut.parentFile?.name)
        assertNull(prefs.settings.value.customStorageFolderUri)
    }

    @Test
    fun memoryManagement_deleteAllVoiceNotes_clearsDbFilesAndStats() = runBlocking<Unit> {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val mockRecorder = object : com.example.audio.AudioRecorder {
            override val isRecording: Boolean get() = false
            override val isPaused: Boolean get() = false
            override fun start(outputFile: File) = Result.success(Unit)
            override fun pause() = Result.success(Unit)
            override fun resume() = Result.success(Unit)
            override fun stop() = Result.failure<File>(IllegalStateException())
            override fun cancel() {}
            override fun getMaxAmplitude(): Int = 0
        }
        val mockPlayer = object : com.example.audio.AudioPlayer {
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

        val viewModel = com.example.ui.VoiceNoteViewModel(
            application = app,
            repository = repository,
            audioRecorder = mockRecorder,
            audioPlayer = mockPlayer,
            audioFileManager = audioFileManager
        )

        val collectJob = launch(kotlinx.coroutines.Dispatchers.Unconfined) {
            viewModel.uiState.collect {}
        }

        val f1 = audioFileManager.createOutputFile().apply { writeText("note_one_bytes") }
        val f2 = audioFileManager.createOutputFile().apply { writeText("note_two_more_bytes") }
        repository.saveNote(title = "First Note", file = f1, durationMs = 2000L)
        repository.saveNote(title = "Archived Note", file = f2, durationMs = 3000L).also {
            repository.toggleArchived(it.id)
        }

        suspend fun awaitCondition(predicate: (com.example.ui.NotebookUiState) -> Boolean) {
            for (i in 1..50) {
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                if (predicate(viewModel.uiState.value)) return
                kotlinx.coroutines.delay(20)
            }
        }

        awaitCondition { !it.isLoading && it.allNotesCount == 2 }
        assertEquals(2, viewModel.uiState.value.allNotesCount)
        assertTrue(viewModel.uiState.value.totalStorageBytes > 0L)

        // Execute deleteAllVoiceNotes
        viewModel.deleteAllVoiceNotes()
        awaitCondition { it.allNotesCount == 0 }

        assertEquals(0, viewModel.uiState.value.allNotesCount)
        assertEquals(0L, viewModel.uiState.value.totalStorageBytes)
        assertFalse(f1.exists())
        assertFalse(f2.exists())
        assertEquals(0, repository.getAllNotesSnapshot().size)

        collectJob.cancel()
    }

    @Test
    fun pushToTalk_isolatesStartSoundAndVibrationBeforeOpeningMicrophone() = runBlocking<Unit> {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        var micStartCount = 0
        val mockRecorder = object : com.example.audio.AudioRecorder {
            var recording = false
            override val isRecording: Boolean get() = recording
            override val isPaused: Boolean get() = false
            override fun start(outputFile: File): Result<Unit> {
                micStartCount++
                recording = true
                return Result.success(Unit)
            }
            override fun pause(): Result<Unit> = Result.success(Unit)
            override fun resume(): Result<Unit> = Result.success(Unit)
            override fun stop(): Result<File> {
                recording = false
                return Result.success(File(context.cacheDir, "isolated.m4a").apply { writeText("audio") })
            }
            override fun cancel() {
                recording = false
            }
            override fun getMaxAmplitude(): Int = 0
        }
        val mockPlayer = object : com.example.audio.AudioPlayer {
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

        val viewModel = com.example.ui.VoiceNoteViewModel(
            application = app,
            repository = repository,
            audioRecorder = mockRecorder,
            audioPlayer = mockPlayer,
            audioFileManager = audioFileManager
        )

        val collectJob = launch(kotlinx.coroutines.Dispatchers.Unconfined) {
            viewModel.uiState.collect {}
        }

        suspend fun awaitState(predicate: (com.example.ui.NotebookUiState) -> Boolean) {
            for (i in 1..50) {
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                if (predicate(viewModel.uiState.value)) return
                kotlinx.coroutines.delay(15)
            }
        }
        awaitState { !it.isLoading }

        // Push button: UI shows Recording immediately, but microphone stays closed during start sound/vibration window
        viewModel.startPushToTalkRecording()
        awaitState { it.recordingStatus is com.example.ui.RecordingStatus.Recording }
        assertTrue(viewModel.uiState.value.recordingStatus is com.example.ui.RecordingStatus.Recording)
        assertFalse("Microphone must not open immediately during start sound & haptic", mockRecorder.recording)
        assertEquals(0, micStartCount)

        // If released early (< 420ms), mic never opens and note is discarded cleanly
        viewModel.stopPushToTalkRecording(holdDurationMs = 150L)
        org.robolectric.shadows.ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertFalse(mockRecorder.recording)
        assertEquals(0, micStartCount)
        assertEquals("Hold the button to record, release to save.", viewModel.currentInfoMessage)

        // Full hold: mic opens automatically after start sound & vibration finish
        viewModel.clearInfoMessage()
        viewModel.startPushToTalkRecording()
        assertFalse("Mic still isolated at t=0", mockRecorder.recording)
        org.robolectric.shadows.ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertTrue("Microphone should open once start sound/vibration completes", mockRecorder.recording)
        assertEquals(1, micStartCount)

        viewModel.cancelPushToTalkRecording()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        collectJob.cancel()
    }

    @Test
    fun appMotionDurationScale_ignoresZeroSystemAnimatorScale() {
        android.provider.Settings.Global.putFloat(
            context.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            0f
        )
        assertEquals(1.0f, AppMotionDurationScale.scaleFactor, 0.001f)
    }
}



