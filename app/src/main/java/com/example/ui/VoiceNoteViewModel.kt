package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.AiManager
import com.example.ai.model.AiProviderType
import com.example.ai.model.AiTask
import com.example.ai.model.AiUsageRecord
import com.example.ai.model.ApiProfile
import com.example.ai.model.ProfileQuotaStatus
import com.example.ai.model.TaskAiConfig
import com.example.audio.AndroidAudioPlayer
import com.example.audio.AndroidAudioRecorder
import com.example.audio.AudioFileManager
import com.example.audio.AudioPlayer
import com.example.audio.AudioRecorder
import com.example.audio.SoundEffectsManager
import com.example.data.AppDatabase
import com.example.data.MicInputMode
import com.example.data.NotebookPreferences
import android.content.Intent
import android.util.Log
import com.example.data.NotebookSettings
import com.example.data.VoiceNoteRepository
import com.example.data.VoiceNoteRepositoryImpl
import com.example.model.VoiceNote
import com.example.reminder.ReminderAction
import com.example.reminder.ReminderBroadcastReceiver
import com.example.reminder.ReminderManager
import com.example.transcription.AudioTranscriber
import com.example.transcription.GeminiAudioTranscriber
import com.example.transcription.GeminiTranscriptionFormat
import com.example.transcription.WhisperAudioTranscriber
import com.example.transcription.WhisperModelStatus
import com.example.util.TitleGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed interface RecordingStatus {
    object Idle : RecordingStatus
    data class Recording(val durationMs: Long, val amplitude: Int) : RecordingStatus
    data class Paused(val durationMs: Long) : RecordingStatus
}

enum class BottomTab(val label: String) {
    NOTES("Notes"),
    ARCHIVES("Archives"),
    REMINDERS("Reminders")
}

data class PlaybackState(
    val currentNoteId: Long? = null,
    val isPlaying: Boolean = false,
    val currentPositionMs: Long = 0L,
    val durationMs: Long = 0L
)

data class NotebookUiState(
    val notes: List<VoiceNote> = emptyList(),
    val isLoading: Boolean = false,
    val searchQuery: String = "",
    val recordingStatus: RecordingStatus = RecordingStatus.Idle,
    val playbackState: PlaybackState = PlaybackState(),
    val errorMessage: String? = null,
    val infoMessage: String? = null,
    val isSaveDialogVisible: Boolean = false,
    val pendingSavedFile: File? = null,
    val pendingDurationMs: Long = 0L,
    val proposedTitle: String = "",
    val editingNote: VoiceNote? = null,
    val noteToDelete: VoiceNote? = null,
    val transcribingNoteId: Long? = null,
    val activeTranscribeDialogNote: VoiceNote? = null,
    val modelStatus: WhisperModelStatus? = null,
    val isDownloadingModel: Boolean = false,
    val modelDownloadProgress: Float? = null,
    val aiTranscribingNoteId: Long? = null,
    val activeAiTranscribeDialogNote: VoiceNote? = null,
    val activeReminderDialogNote: VoiceNote? = null,
    val isGeminiApiKeyConfigured: Boolean = false,
    val isSettingsDialogVisible: Boolean = false,
    val newlyCreatedNoteId: Long? = null,
    val settings: NotebookSettings = NotebookSettings(),
    val fullAiMode: Boolean = true,
    val usageRecords: List<AiUsageRecord> = emptyList(),
    val profileQuotaStatuses: List<ProfileQuotaStatus> = emptyList(),
    val activeFormatDialogNote: VoiceNote? = null,
    val selectedTab: BottomTab = BottomTab.NOTES,
    val isRecordingLocked: Boolean = false,
    val totalNotesCount: Int = 0,
    val archivedNotesCount: Int = 0,
    val activeRemindersCount: Int = 0,
    val allNotesCount: Int = 0,
    val totalStorageBytes: Long = 0L,
    val selectedNoteIds: Set<Long> = emptySet(),
    val isBatchDeleteDialogVisible: Boolean = false,
    val activeGeminiProfileId: String? = null,
    val lastUsedGeminiProfileId: String? = null,
    val lastUsedGeminiTaskLabel: String? = null,
    val lastUsedGeminiTimestampMs: Long = 0L
) {
    val isSelectionMode: Boolean
        get() = selectedNoteIds.isNotEmpty()
}

private data class DialogsAndMessages(
    val isSaveDialogVisible: Boolean = false,
    val pendingSavedFile: File? = null,
    val pendingDurationMs: Long = 0L,
    val proposedTitle: String = "",
    val editingNote: VoiceNote? = null,
    val noteToDelete: VoiceNote? = null,
    val errorMessage: String? = null,
    val infoMessage: String? = null,
    val transcribingNoteId: Long? = null,
    val activeTranscribeDialogNote: VoiceNote? = null,
    val modelStatus: WhisperModelStatus? = null,
    val isDownloadingModel: Boolean = false,
    val modelDownloadProgress: Float? = null,
    val aiTranscribingNoteId: Long? = null,
    val activeAiTranscribeDialogNote: VoiceNote? = null,
    val activeReminderDialogNote: VoiceNote? = null,
    val isSettingsDialogVisible: Boolean = false,
    val newlyCreatedNoteId: Long? = null,
    val settings: NotebookSettings = NotebookSettings(),
    val activeFormatDialogNote: VoiceNote? = null,
    val selectedTab: BottomTab = BottomTab.NOTES,
    val isRecordingLocked: Boolean = false,
    val usageRevision: Long = 0L,
    val selectedNoteIds: Set<Long> = emptySet(),
    val isBatchDeleteDialogVisible: Boolean = false,
    val inFlightProfileId: String? = null
)

class VoiceNoteViewModel(
    application: Application,
    private val repository: VoiceNoteRepository,
    private val audioRecorder: AudioRecorder,
    private val audioPlayer: AudioPlayer,
    private val audioFileManager: AudioFileManager,
    private val audioTranscriber: AudioTranscriber = WhisperAudioTranscriber(application),
    private val geminiTranscriber: GeminiAudioTranscriber = GeminiAudioTranscriber(application),
    private val notebookPreferences: NotebookPreferences = NotebookPreferences(application),
    private val reminderManager: ReminderManager = ReminderManager(application),
    val aiManager: AiManager = AiManager(application),
    val soundEffectsManager: SoundEffectsManager = SoundEffectsManager(application),
    private val startSoundIsolationDelayMs: Long = DEFAULT_START_SOUND_ISOLATION_DELAY_MS
) : AndroidViewModel(application) {

    private val _searchQuery = MutableStateFlow("")
    private val _recordingStatus = MutableStateFlow<RecordingStatus>(RecordingStatus.Idle)
    private val _playbackState = MutableStateFlow(PlaybackState())
    private val _dialogsAndMessages = MutableStateFlow(DialogsAndMessages(settings = notebookPreferences.settings.value))

    private var recordingTimerJob: Job? = null
    private var pendingStartRecordingJob: Job? = null
    private var pendingPauseAfterStart: Boolean = false
    private var pendingStopAfterStart: Boolean = false
    private var recordingElapsedMs: Long = 0L
    private var lastResumeTimestamp: Long = 0L

    private var playbackPollingJob: Job? = null

    private val transcriptionMutex = Mutex()
    private var preferredLanguage: String = "auto"

    init {
        audioFileManager.setCustomStorageFolder(notebookPreferences.settings.value.customStorageFolderUri)
        viewModelScope.launch {
            notebookPreferences.settings.collect { newSettings ->
                audioFileManager.setCustomStorageFolder(newSettings.customStorageFolderUri)
                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(settings = newSettings)
            }
        }
        viewModelScope.launch {
            aiManager.usageTracker.profileUsageVersion.collect { rev ->
                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(usageRevision = rev)
            }
        }
        viewModelScope.launch {
            aiManager.inFlightProfileId.collect { inFlightId ->
                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(inFlightProfileId = inFlightId)
            }
        }
    }

    // Combined reactive UI State flow (exactly 5 flows for standard type-safe combine)
    val uiState: StateFlow<NotebookUiState> = combine(
        repository.getAllNotes(),
        _searchQuery,
        _recordingStatus,
        _playbackState,
        _dialogsAndMessages
    ) { allNotes, query, recStatus, playState, dm ->
        val searchFiltered = if (query.isBlank()) {
            allNotes
        } else {
            allNotes.filter {
                it.title.contains(query, ignoreCase = true) ||
                it.tags.contains(query, ignoreCase = true) ||
                (it.transcription?.contains(query, ignoreCase = true) == true)
            }
        }

        val tabFilteredNotes = when (dm.selectedTab) {
            BottomTab.NOTES -> searchFiltered.filter { !it.isArchived }
            BottomTab.ARCHIVES -> searchFiltered.filter { it.isArchived }
            BottomTab.REMINDERS -> searchFiltered.filter {
                it.reminderTimestamp != null || !it.reminderTask.isNullOrBlank() || it.reminderStatus != "NONE"
            }.sortedWith(
                compareBy<VoiceNote> { it.reminderStatus == "COMPLETED" || it.reminderStatus == "CANCELLED" }
                    .thenBy { it.reminderTimestamp ?: Long.MAX_VALUE }
            )
        }

        val totalNotesCount = allNotes.count { !it.isArchived }
        val archivedNotesCount = allNotes.count { it.isArchived }
        val activeRemindersCount = allNotes.count {
            it.isReminderEnabled && it.reminderStatus != "COMPLETED" && it.reminderStatus != "CANCELLED"
        }
        val allNotesCount = allNotes.size
        val totalStorageBytes = allNotes.sumOf { it.fileSizeBytes.coerceAtLeast(0L) }
        val visibleIds = tabFilteredNotes.map { it.id }.toSet()
        val activeSelection = dm.selectedNoteIds.intersect(visibleIds)

        val activeGeminiId = dm.inFlightProfileId ?: aiManager.resolveActiveProfileId(
            task = AiTask.TRANSCRIPTION,
            config = dm.settings.transcriptionAiConfig,
            profiles = dm.settings.apiProfiles
        )
        val rawLastUsedId = aiManager.usageTracker.getLastUsedProfileId()
        val validLastUsedId = rawLastUsedId?.takeIf { id ->
            dm.settings.apiProfiles.any { it.id == id } &&
                !aiManager.secureKeyStorage.getProfileKey(id, AiProviderType.GEMINI).isNullOrBlank()
        }

        NotebookUiState(
            notes = tabFilteredNotes,
            isLoading = false,
            searchQuery = query,
            recordingStatus = recStatus,
            playbackState = playState,
            errorMessage = dm.errorMessage,
            infoMessage = dm.infoMessage,
            isSaveDialogVisible = dm.isSaveDialogVisible,
            pendingSavedFile = dm.pendingSavedFile,
            pendingDurationMs = dm.pendingDurationMs,
            proposedTitle = dm.proposedTitle,
            editingNote = dm.editingNote,
            noteToDelete = dm.noteToDelete,
            transcribingNoteId = dm.transcribingNoteId,
            activeTranscribeDialogNote = dm.activeTranscribeDialogNote,
            modelStatus = dm.modelStatus,
            isDownloadingModel = dm.isDownloadingModel,
            modelDownloadProgress = dm.modelDownloadProgress,
            aiTranscribingNoteId = dm.aiTranscribingNoteId,
            activeAiTranscribeDialogNote = dm.activeAiTranscribeDialogNote,
            activeReminderDialogNote = dm.activeReminderDialogNote,
            isGeminiApiKeyConfigured = aiManager.secureKeyStorage.isKeyAvailable(AiProviderType.GEMINI) ||
                dm.settings.apiProfiles.any { profile ->
                    profile.isEnabled && !aiManager.secureKeyStorage.getProfileKey(profile.id, AiProviderType.GEMINI).isNullOrBlank()
                },
            isSettingsDialogVisible = dm.isSettingsDialogVisible,
            newlyCreatedNoteId = dm.newlyCreatedNoteId,
            settings = dm.settings,
            fullAiMode = dm.settings.fullAiMode,
            usageRecords = aiManager.usageTracker.getAllUsage(),
            profileQuotaStatuses = dm.settings.apiProfiles.map { aiManager.usageTracker.getProfileQuotaStatus(it) },
            activeFormatDialogNote = dm.activeFormatDialogNote,
            selectedTab = dm.selectedTab,
            isRecordingLocked = dm.isRecordingLocked,
            totalNotesCount = totalNotesCount,
            archivedNotesCount = archivedNotesCount,
            activeRemindersCount = activeRemindersCount,
            allNotesCount = allNotesCount,
            totalStorageBytes = totalStorageBytes,
            selectedNoteIds = activeSelection,
            isBatchDeleteDialogVisible = dm.isBatchDeleteDialogVisible && activeSelection.isNotEmpty(),
            activeGeminiProfileId = activeGeminiId,
            lastUsedGeminiProfileId = validLastUsedId,
            lastUsedGeminiTaskLabel = if (validLastUsedId != null) aiManager.usageTracker.getLastUsedTask()?.displayName else null,
            lastUsedGeminiTimestampMs = if (validLastUsedId != null) aiManager.usageTracker.getLastUsedTimestampMs() else 0L
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = NotebookUiState(isLoading = true)
    )

    val currentInfoMessage: String?
        get() = _dialogsAndMessages.value.infoMessage

    val currentErrorMessage: String?
        get() = _dialogsAndMessages.value.errorMessage

    fun startRecording() {
        pendingStartRecordingJob?.cancel()
        pendingStartRecordingJob = null
        pendingPauseAfterStart = false
        pendingStopAfterStart = false
        stopPlayback()
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(isRecordingLocked = false)

        if (!startAudioCaptureInternal()) return
    }

    private fun startAudioCaptureInternal(): Boolean {
        val newFile = audioFileManager.createOutputFile()
        val result = audioRecorder.start(newFile)

        return if (result.isSuccess) {
            recordingElapsedMs = 0L
            lastResumeTimestamp = System.currentTimeMillis()
            _recordingStatus.value = RecordingStatus.Recording(0L, 0)
            startRecordingTimer()
            true
        } else {
            _recordingStatus.value = RecordingStatus.Idle
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                isRecordingLocked = false,
                errorMessage = "Failed to start recording: ${result.exceptionOrNull()?.message}"
            )
            false
        }
    }

    fun pauseRecording() {
        if (pendingStartRecordingJob?.isActive == true) {
            pendingPauseAfterStart = true
            recordingTimerJob?.cancel()
            _recordingStatus.value = RecordingStatus.Paused(recordingElapsedMs)
            return
        }
        val result = audioRecorder.pause()
        if (result.isSuccess) {
            recordingTimerJob?.cancel()
            val sessionDuration = System.currentTimeMillis() - lastResumeTimestamp
            recordingElapsedMs += sessionDuration
            _recordingStatus.value = RecordingStatus.Paused(recordingElapsedMs)
        } else {
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                errorMessage = "Failed to pause: ${result.exceptionOrNull()?.message}"
            )
        }
    }

    fun resumeRecording() {
        val result = audioRecorder.resume()
        if (result.isSuccess) {
            lastResumeTimestamp = System.currentTimeMillis()
            _recordingStatus.value = RecordingStatus.Recording(recordingElapsedMs, 0)
            startRecordingTimer()
        } else {
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                errorMessage = "Failed to resume: ${result.exceptionOrNull()?.message}"
            )
        }
    }

    /**
     * Stops audio recording and immediately saves the audio to persistent storage.
     * No modal title/tag dialog blocks the user. The audio is safely stored before any
     * transcription or AI processing, ensuring failures never destroy a note.
     */
    fun stopRecording() {
        if (pendingStartRecordingJob?.isActive == true) {
            // Mic has not opened yet because start chime/vibration is still playing.
            // Defer stop or discard cleanly if too short rather than failing with empty file.
            pendingStopAfterStart = true
            return
        }
        recordingTimerJob?.cancel()
        if (_recordingStatus.value is RecordingStatus.Recording) {
            val sessionDuration = System.currentTimeMillis() - lastResumeTimestamp
            recordingElapsedMs += sessionDuration
        }

        val totalDuration = recordingElapsedMs

        val result = audioRecorder.stop()
        if (result.isSuccess) {
            val file = result.getOrThrow()
            _recordingStatus.value = RecordingStatus.Idle
            recordingElapsedMs = 0L

            val defaultTitle = "Voice Note " + SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date())

            viewModelScope.launch {
                try {
                    // 1. Immediately persist the recording to Room
                    val savedNote = repository.saveNote(
                        title = defaultTitle,
                        file = file,
                        durationMs = totalDuration,
                        tags = ""
                    )

                    // 2. Update UI: trigger auto-scroll to the newest note and show confirmation
                    val nextTab = if (_dialogsAndMessages.value.selectedTab == BottomTab.ARCHIVES) {
                        BottomTab.NOTES
                    } else {
                        _dialogsAndMessages.value.selectedTab
                    }
                    _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                        isSaveDialogVisible = false,
                        pendingSavedFile = null,
                        pendingDurationMs = 0L,
                        proposedTitle = "",
                        newlyCreatedNoteId = savedNote.id,
                        isRecordingLocked = false,
                        selectedTab = nextTab,
                        infoMessage = "Voice note saved."
                    )

                    // 3. Initiate automatic transcription workflow if enabled in settings
                    val currentSettings = _dialogsAndMessages.value.settings
                    if (currentSettings.autoTranscription) {
                        processAutomaticTranscription(savedNote)
                    }
                } catch (e: Exception) {
                    _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                        isRecordingLocked = false,
                        errorMessage = "Failed to save voice note: ${e.message}"
                    )
                }
            }
        } else {
            _recordingStatus.value = RecordingStatus.Idle
            recordingElapsedMs = 0L
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                isRecordingLocked = false,
                errorMessage = "Recording ended: ${result.exceptionOrNull()?.message ?: "File was empty"}"
            )
        }
    }

    fun cancelRecording() {
        pendingStartRecordingJob?.cancel()
        pendingStartRecordingJob = null
        pendingPauseAfterStart = false
        pendingStopAfterStart = false
        recordingTimerJob?.cancel()
        audioRecorder.cancel()
        _recordingStatus.value = RecordingStatus.Idle
        recordingElapsedMs = 0L
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(isRecordingLocked = false)
    }

    fun lockRecording() {
        if (_recordingStatus.value !is RecordingStatus.Idle) {
            soundEffectsManager.playLockSound()
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(isRecordingLocked = true)
        }
    }

    fun pauseRecordingWithFeedback() {
        if (_recordingStatus.value is RecordingStatus.Recording) {
            pauseRecording()
            soundEffectsManager.playPauseSound()
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(isRecordingLocked = true)
        }
    }

    fun resumeRecordingWithFeedback() {
        if (_recordingStatus.value is RecordingStatus.Paused) {
            pendingPauseAfterStart = false
            soundEffectsManager.playResumeSound()
            if (pendingStartRecordingJob?.isActive != true) {
                resumeRecording()
            } else {
                _recordingStatus.value = RecordingStatus.Recording(recordingElapsedMs, 0)
            }
        }
    }

    fun stopLockedRecording() {
        if (_recordingStatus.value !is RecordingStatus.Idle) {
            if (pendingStartRecordingJob?.isActive == true && !_dialogsAndMessages.value.isRecordingLocked) {
                cancelLockedRecording()
                return
            }
            stopRecording()
            soundEffectsManager.playStopSound()
        }
    }

    fun cancelLockedRecording() {
        if (_recordingStatus.value !is RecordingStatus.Idle) {
            cancelRecording()
            soundEffectsManager.playCancelSound()
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                infoMessage = "Recording discarded."
            )
        }
    }

    fun onMicTargetHover() {
        soundEffectsManager.playHoverTick()
    }

    /**
     * Initiates Push to Talk recording: plays the WhatsApp-style start chime + stronger haptic pulse
     * immediately, updates UI to active recording right away, and waits for the start chime and
     * vibration to finish before opening the microphone so they are never captured in the audio.
     */
    fun startPushToTalkRecording() {
        pendingStartRecordingJob?.cancel()
        pendingStartRecordingJob = null
        pendingPauseAfterStart = false
        pendingStopAfterStart = false
        stopPlayback()

        soundEffectsManager.playStartSound()

        if (startSoundIsolationDelayMs <= 0L) {
            startRecording()
            return
        }

        recordingElapsedMs = 0L
        lastResumeTimestamp = System.currentTimeMillis()
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(isRecordingLocked = false)
        _recordingStatus.value = RecordingStatus.Recording(0L, 0)

        pendingStartRecordingJob = viewModelScope.launch {
            delay(startSoundIsolationDelayMs)
            pendingStartRecordingJob = null
            if (_recordingStatus.value is RecordingStatus.Idle) return@launch

            val started = startAudioCaptureInternal()
            if (started) {
                if (pendingStopAfterStart) {
                    pendingStopAfterStart = false
                    stopRecording()
                } else if (pendingPauseAfterStart) {
                    pendingPauseAfterStart = false
                    pauseRecording()
                }
            }
        }
    }

    /**
     * Completes Push to Talk recording when the mic button is released:
     * - If released before mic opened or held less than 350ms, treats as quick tap & discards cleanly.
     * - Otherwise stops the microphone FIRST so the stop chime is never recorded, then plays stop sound.
     */
    fun stopPushToTalkRecording(holdDurationMs: Long = 0L) {
        if (_recordingStatus.value !is RecordingStatus.Recording) return

        val isStillIsolatingStartSound = pendingStartRecordingJob?.isActive == true
        val duration = if (holdDurationMs > 0L) holdDurationMs else recordingElapsedMs + (System.currentTimeMillis() - lastResumeTimestamp)
        if (isStillIsolatingStartSound || duration < 350L) {
            cancelRecording()
            soundEffectsManager.playCancelSound()
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                infoMessage = "Hold the button to record, release to save."
            )
            return
        }

        stopRecording()
        soundEffectsManager.playStopSound()
    }

    /**
     * Cancels Push to Talk recording (e.g. when user drags to Discard).
     */
    fun cancelPushToTalkRecording() {
        if (_recordingStatus.value !is RecordingStatus.Idle) {
            cancelRecording()
            soundEffectsManager.playCancelSound()
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                infoMessage = "Recording discarded."
            )
        }
    }

    fun setMicInputMode(mode: MicInputMode) {
        notebookPreferences.setMicInputMode(mode)
    }

    private fun startRecordingTimer() {
        recordingTimerJob?.cancel()
        recordingTimerJob = viewModelScope.launch {
            while (isActive && audioRecorder.isRecording && !audioRecorder.isPaused) {
                delay(50)
                val currentSessionDuration = System.currentTimeMillis() - lastResumeTimestamp
                val currentTotalDuration = recordingElapsedMs + currentSessionDuration
                val amp = audioRecorder.getMaxAmplitude()
                _recordingStatus.value = RecordingStatus.Recording(currentTotalDuration, amp)
            }
        }
    }

    // --- Save / Discard Dialog Actions (Maintained for backward compatibility) ---

    fun confirmSaveRecording(title: String, tags: String) {
        val file = _dialogsAndMessages.value.pendingSavedFile
        val duration = _dialogsAndMessages.value.pendingDurationMs

        if (file != null) {
            viewModelScope.launch {
                try {
                    val savedNote = repository.saveNote(
                        title = title.ifBlank { _dialogsAndMessages.value.proposedTitle },
                        file = file,
                        durationMs = duration,
                        tags = tags
                    )

                    _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                        isSaveDialogVisible = false,
                        pendingSavedFile = null,
                        pendingDurationMs = 0L,
                        proposedTitle = "",
                        newlyCreatedNoteId = savedNote.id,
                        infoMessage = "Voice note saved."
                    )

                    if (_dialogsAndMessages.value.settings.autoTranscription) {
                        processAutomaticTranscription(savedNote)
                    }
                } catch (e: Exception) {
                    _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                        isSaveDialogVisible = false,
                        pendingSavedFile = null,
                        pendingDurationMs = 0L,
                        proposedTitle = "",
                        errorMessage = "Failed to save note: ${e.message}"
                    )
                }
            }
        } else {
            dismissSaveDialog()
        }
    }

    fun discardPendingRecording() {
        val file = _dialogsAndMessages.value.pendingSavedFile
        if (file != null) {
            audioFileManager.deleteAudioFile(file.absolutePath)
        }
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
            isSaveDialogVisible = false,
            pendingSavedFile = null,
            pendingDurationMs = 0L,
            proposedTitle = "",
            infoMessage = "Recording discarded"
        )
    }

    private fun dismissSaveDialog() {
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
            isSaveDialogVisible = false,
            pendingSavedFile = null,
            pendingDurationMs = 0L,
            proposedTitle = ""
        )
    }

    // --- Audio Playback Logic ---

    fun togglePlayNote(note: VoiceNote) {
        val currentPlayState = _playbackState.value

        if (currentPlayState.currentNoteId == note.id) {
            if (currentPlayState.isPlaying) {
                audioPlayer.pause()
                _playbackState.value = currentPlayState.copy(isPlaying = false)
                playbackPollingJob?.cancel()
            } else {
                audioPlayer.resume()
                _playbackState.value = currentPlayState.copy(isPlaying = true)
                startPlaybackPolling(note.id)
            }
        } else {
            audioPlayer.stop()
            playbackPollingJob?.cancel()

            val file = File(note.filePath)
            if (!file.exists()) {
                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                    errorMessage = "Audio file not found on device storage"
                )
                return
            }

            val result = audioPlayer.play(
                file = file,
                onCompletion = {
                    _playbackState.value = PlaybackState()
                    playbackPollingJob?.cancel()
                },
                onError = { err ->
                    _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                        errorMessage = err
                    )
                    _playbackState.value = PlaybackState()
                    playbackPollingJob?.cancel()
                }
            )

            if (result.isSuccess) {
                _playbackState.value = PlaybackState(
                    currentNoteId = note.id,
                    isPlaying = true,
                    currentPositionMs = 0L,
                    durationMs = note.durationMs
                )
                startPlaybackPolling(note.id)
            }
        }
    }

    fun seekPlayback(positionMs: Long) {
        audioPlayer.seekTo(positionMs.toInt())
        _playbackState.value = _playbackState.value.copy(currentPositionMs = positionMs)
    }

    fun stopPlayback() {
        playbackPollingJob?.cancel()
        audioPlayer.stop()
        _playbackState.value = PlaybackState()
    }

    private fun startPlaybackPolling(noteId: Long) {
        playbackPollingJob?.cancel()
        playbackPollingJob = viewModelScope.launch {
            while (isActive && audioPlayer.isPlaying) {
                delay(100)
                val pos = audioPlayer.currentPosition.toLong()
                val dur = audioPlayer.duration.toLong().coerceAtLeast(1L)
                _playbackState.value = _playbackState.value.copy(
                    currentNoteId = noteId,
                    isPlaying = true,
                    currentPositionMs = pos,
                    durationMs = dur
                )
            }
        }
    }

    // --- Note Management Actions ---

    fun selectTab(tab: BottomTab) {
        if (_dialogsAndMessages.value.selectedTab != tab) {
            soundEffectsManager.playTabSelectSound()
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                selectedTab = tab,
                selectedNoteIds = emptySet(),
                isBatchDeleteDialogVisible = false
            )
        }
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun toggleStarred(note: VoiceNote) {
        viewModelScope.launch {
            repository.toggleStarred(note.id)
        }
    }

    fun toggleArchived(note: VoiceNote) {
        viewModelScope.launch {
            repository.toggleArchived(note.id)
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                infoMessage = if (note.isArchived) "Restored to Notes" else "Moved to Archives"
            )
        }
    }

    fun promptEditTitle(note: VoiceNote) {
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(editingNote = note)
    }

    fun confirmEditTitle(newTitle: String) {
        val note = _dialogsAndMessages.value.editingNote ?: return
        viewModelScope.launch {
            repository.updateNoteTitle(note.id, newTitle)
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                editingNote = null,
                infoMessage = "Title updated"
            )
        }
    }

    fun dismissEditTitleDialog() {
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(editingNote = null)
    }

    fun editNoteTranscription(noteId: Long, newTranscription: String) {
        viewModelScope.launch {
            try {
                repository.editTranscription(noteId, newTranscription)
                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                    infoMessage = "Transcription updated"
                )
            } catch (e: Exception) {
                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                    errorMessage = "Failed to update transcription: ${e.message}"
                )
            }
        }
    }

    fun undoNoteTranscription(noteId: Long) {
        viewModelScope.launch {
            try {
                val success = repository.undoTranscription(noteId)
                if (success) {
                    _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                        infoMessage = "Transcription reverted to previous version"
                    )
                } else {
                    _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                        infoMessage = "No previous version available to undo"
                    )
                }
            } catch (e: Exception) {
                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                    errorMessage = "Failed to undo transcription: ${e.message}"
                )
            }
        }
    }

    fun promptDeleteNote(note: VoiceNote) {
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(noteToDelete = note)
    }

    fun confirmDeleteNote() {
        val note = _dialogsAndMessages.value.noteToDelete ?: return
        if (_playbackState.value.currentNoteId == note.id) {
            stopPlayback()
        }
        viewModelScope.launch {
            reminderManager.cancelAlarm(note.id)
            repository.deleteNote(note)
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                noteToDelete = null,
                selectedNoteIds = _dialogsAndMessages.value.selectedNoteIds - note.id,
                infoMessage = "Note and audio file deleted"
            )
        }
    }

    fun dismissDeleteDialog() {
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(noteToDelete = null)
    }

    // --- Batch Multi-Select / Archive / Delete Actions ---

    fun startSelection(note: VoiceNote) {
        val updated = _dialogsAndMessages.value.selectedNoteIds + note.id
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(selectedNoteIds = updated)
    }

    fun toggleNoteSelection(noteId: Long) {
        val current = _dialogsAndMessages.value.selectedNoteIds
        val updated = if (current.contains(noteId)) current - noteId else current + noteId
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
            selectedNoteIds = updated,
            isBatchDeleteDialogVisible = if (updated.isEmpty()) false else _dialogsAndMessages.value.isBatchDeleteDialogVisible
        )
    }

    fun toggleSelectAll(visibleNotes: List<VoiceNote>) {
        if (visibleNotes.isEmpty()) return
        val visibleIds = visibleNotes.map { it.id }.toSet()
        val current = _dialogsAndMessages.value.selectedNoteIds
        val allSelected = visibleIds.all { it in current }
        val updated = if (allSelected) emptySet() else current + visibleIds
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
            selectedNoteIds = updated,
            isBatchDeleteDialogVisible = if (updated.isEmpty()) false else _dialogsAndMessages.value.isBatchDeleteDialogVisible
        )
    }

    fun clearSelection() {
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
            selectedNoteIds = emptySet(),
            isBatchDeleteDialogVisible = false
        )
    }

    fun batchSetArchived(archive: Boolean) {
        val selectedIds = _dialogsAndMessages.value.selectedNoteIds
        if (selectedIds.isEmpty()) return
        viewModelScope.launch {
            val allNotes = repository.getAllNotesSnapshot()
            val targetIds = allNotes.filter { it.id in selectedIds }.map { it.id }
            if (targetIds.isEmpty()) {
                clearSelection()
                return@launch
            }
            repository.setNotesArchived(targetIds, archive)
            val count = targetIds.size
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                selectedNoteIds = emptySet(),
                isBatchDeleteDialogVisible = false,
                infoMessage = if (archive) {
                    "Moved $count ${if (count == 1) "note" else "notes"} to Archives"
                } else {
                    "Restored $count ${if (count == 1) "note" else "notes"} to Notes"
                }
            )
        }
    }

    fun promptBatchDeleteNotes() {
        if (_dialogsAndMessages.value.selectedNoteIds.isNotEmpty()) {
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(isBatchDeleteDialogVisible = true)
        }
    }

    fun dismissBatchDeleteDialog() {
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(isBatchDeleteDialogVisible = false)
    }

    fun confirmBatchDeleteNotes() {
        val selectedIds = _dialogsAndMessages.value.selectedNoteIds
        if (selectedIds.isEmpty()) {
            dismissBatchDeleteDialog()
            return
        }
        val currentPlayingId = _playbackState.value.currentNoteId
        if (currentPlayingId != null && currentPlayingId in selectedIds) {
            stopPlayback()
        }
        viewModelScope.launch {
            val notesToDelete = repository.getAllNotesSnapshot().filter { it.id in selectedIds }
            notesToDelete.forEach { note ->
                reminderManager.cancelAlarm(note.id)
            }
            val deletedCount = repository.deleteNotes(notesToDelete)
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                selectedNoteIds = emptySet(),
                isBatchDeleteDialogVisible = false,
                infoMessage = if (deletedCount == 1) {
                    "1 note and audio file deleted"
                } else {
                    "$deletedCount notes and audio files deleted"
                }
            )
        }
    }

    fun deleteAllVoiceNotes() {
        stopPlayback()
        if (_recordingStatus.value !is RecordingStatus.Idle) {
            cancelRecording()
        }
        viewModelScope.launch {
            try {
                com.example.reminder.ReminderRinger.stopRinging()
                val snapshot = repository.getAllNotesSnapshot()
                snapshot.forEach { note ->
                    reminderManager.cancelAlarm(note.id)
                }
                val deletedCount = repository.deleteAllNotes()
                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                    noteToDelete = null,
                    editingNote = null,
                    activeReminderDialogNote = null,
                    infoMessage = if (deletedCount > 0) {
                        "Deleted all $deletedCount voice notes and cleared audio storage."
                    } else {
                        "Storage is already empty."
                    }
                )
            } catch (e: Exception) {
                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                    errorMessage = "Failed to delete all voice notes: ${e.message}"
                )
            }
        }
    }

    fun setStorageFolder(uriString: String?, displayName: String?) {
        notebookPreferences.setStorageFolder(uriString, displayName)
        audioFileManager.setCustomStorageFolder(uriString)
        if (uriString.isNullOrBlank()) {
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                infoMessage = "Storage folder reset to Default App Storage."
            )
            return
        }
        val label = displayName?.takeIf { it.isNotBlank() } ?: uriString
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val paths = repository.getAllNotesSnapshot().map { it.filePath }
                val synced = audioFileManager.syncExistingFilesToSelectedFolder(paths)
                val msg = if (synced > 0) {
                    "Storage folder set to \"$label\" ($synced recordings synced)."
                } else {
                    "Storage folder set to \"$label\"."
                }
                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(infoMessage = msg)
            } catch (_: Exception) {
                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                    infoMessage = "Storage folder set to \"$label\"."
                )
            }
        }
    }

    fun clearErrorMessage() {
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(errorMessage = null)
    }

    fun clearInfoMessage() {
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(infoMessage = null)
    }

    fun clearNewlyCreatedNoteId() {
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(newlyCreatedNoteId = null)
    }

    // --- Settings Dialog & Persistence Actions ---

    fun showSettingsDialog() {
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(isSettingsDialogVisible = true)
    }

    fun dismissSettingsDialog() {
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(isSettingsDialogVisible = false)
    }

    fun setAutoTitleGeneration(enabled: Boolean) {
        notebookPreferences.setAutoTitleGeneration(enabled)
    }

    fun setAutoTranscription(enabled: Boolean) {
        notebookPreferences.setAutoTranscription(enabled)
    }

    fun setAutoGeminiFallback(enabled: Boolean) {
        notebookPreferences.setAutoGeminiFallback(enabled)
    }

    fun setCloudAiEnabled(enabled: Boolean) {
        notebookPreferences.setCloudAiEnabled(enabled)
    }

    fun setDefaultTranscriptionFormat(format: GeminiTranscriptionFormat) {
        notebookPreferences.setDefaultTranscriptionFormat(format)
    }

    fun setTranscriptionMode(mode: com.example.data.TranscriptionMode) {
        notebookPreferences.setTranscriptionMode(mode)
    }

    fun setAutoReminderDetection(enabled: Boolean) {
        notebookPreferences.setAutoReminderDetection(enabled)
    }

    fun setAutoReminderScheduling(enabled: Boolean) {
        notebookPreferences.setAutoReminderScheduling(enabled)
    }

    fun setFullAiMode(enabled: Boolean) {
        notebookPreferences.setFullAiMode(enabled)
    }

    fun updateTaskAiConfig(config: TaskAiConfig) {
        notebookPreferences.setTaskConfig(config)
    }

    fun saveApiKey(provider: AiProviderType, key: String) {
        aiManager.secureKeyStorage.saveApiKey(provider, key)
        if (provider == AiProviderType.GEMINI) {
            aiManager.secureKeyStorage.saveProfileKey(NotebookPreferences.MAIN_GEMINI_PROFILE_ID, key)
        }
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
            infoMessage = "Main Gemini API key saved."
        )
    }

    fun removeApiKey(provider: AiProviderType) {
        aiManager.secureKeyStorage.removeApiKey(provider)
        if (provider == AiProviderType.GEMINI) {
            aiManager.secureKeyStorage.removeProfileKey(NotebookPreferences.MAIN_GEMINI_PROFILE_ID)
        }
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
            infoMessage = "Custom Main Gemini API key cleared (using built-in default if available)."
        )
    }

    fun getMaskedKey(provider: AiProviderType): String {
        return aiManager.secureKeyStorage.getMaskedKey(provider)
    }

    fun hasKey(provider: AiProviderType): Boolean {
        return aiManager.secureKeyStorage.isKeyAvailable(provider)
    }

    fun testAiConfig(config: TaskAiConfig, onResult: (Result<String>) -> Unit) {
        viewModelScope.launch {
            val result = aiManager.testTaskConfig(config)
            onResult(result)
        }
    }

    fun resetAiUsage() {
        aiManager.usageTracker.resetAll()
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
            infoMessage = "AI usage statistics have been reset."
        )
    }

    fun saveProfile(profile: ApiProfile, apiKey: String? = null) {
        notebookPreferences.saveProfile(profile)
        if (!apiKey.isNullOrBlank()) {
            aiManager.secureKeyStorage.saveProfileKey(profile.id, apiKey)
            if (profile.id == NotebookPreferences.MAIN_GEMINI_PROFILE_ID) {
                aiManager.secureKeyStorage.saveApiKey(AiProviderType.GEMINI, apiKey)
            }
        }
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
            infoMessage = "'${profile.name}' updated."
        )
    }

    fun testAndSaveMainGeminiKey(
        apiKey: String,
        model: String = com.example.ai.provider.DEFAULT_GEMINI_MODEL,
        onResult: (Result<String>) -> Unit
    ) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) {
            onResult(Result.failure(IllegalArgumentException("Please enter a Gemini API key.")))
            return
        }
        val resolvedModel = model.ifBlank { com.example.ai.provider.DEFAULT_GEMINI_MODEL }
        viewModelScope.launch {
            val verification = aiManager.verifyGeminiKeyForStorage(
                apiKey = cleanKey,
                modelName = resolvedModel
            )
            if (verification.canSave) {
                aiManager.secureKeyStorage.saveApiKey(AiProviderType.GEMINI, cleanKey)
                aiManager.secureKeyStorage.saveProfileKey(NotebookPreferences.MAIN_GEMINI_PROFILE_ID, cleanKey)
                val existingMain = notebookPreferences.getProfile(NotebookPreferences.MAIN_GEMINI_PROFILE_ID)
                if (existingMain != null) {
                    notebookPreferences.saveProfile(existingMain.copy(model = resolvedModel))
                }
                if (verification.isQuotaLimited) {
                    aiManager.usageTracker.recordProfileFailure(
                        NotebookPreferences.MAIN_GEMINI_PROFILE_ID,
                        AiTask.TRANSCRIPTION,
                        AiProviderType.GEMINI,
                        isQuotaBlocked = true
                    )
                } else {
                    aiManager.usageTracker.recordProfileSuccess(
                        NotebookPreferences.MAIN_GEMINI_PROFILE_ID,
                        AiTask.TRANSCRIPTION,
                        AiProviderType.GEMINI
                    )
                }
                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                    infoMessage = if (verification.isQuotaLimited) {
                        "Main Gemini API key saved (currently at quota limit 429 — will resume automatically once quota renews)."
                    } else {
                        "Main Gemini API key verified and saved."
                    }
                )
                onResult(Result.success(verification.message))
            } else {
                val err = verification.error ?: IllegalStateException(verification.message)
                onResult(Result.failure(err))
            }
        }
    }

    /**
     * Verifies a new external Gemini API key via live test call; adds it to the backup list
     * when it connects OR when it returns HTTP 429 (valid key whose quota will renew soon).
     */
    fun testAndAddGeminiProfile(
        name: String,
        apiKey: String,
        model: String = com.example.ai.provider.DEFAULT_GEMINI_MODEL,
        onResult: (Result<ApiProfile>) -> Unit
    ) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) {
            onResult(Result.failure(IllegalArgumentException("Please enter a Gemini API key.")))
            return
        }
        val resolvedModel = model.ifBlank { com.example.ai.provider.DEFAULT_GEMINI_MODEL }
        viewModelScope.launch {
            val verification = aiManager.verifyGeminiKeyForStorage(
                apiKey = cleanKey,
                modelName = resolvedModel
            )
            if (verification.canSave) {
                val currentProfiles = notebookPreferences.getAllProfiles()
                val backupCount = currentProfiles.count { it.id != NotebookPreferences.MAIN_GEMINI_PROFILE_ID }
                val finalName = name.trim().ifBlank { "Backup Gemini ${backupCount + 1}" }
                val newProfile = ApiProfile(
                    name = finalName,
                    provider = AiProviderType.GEMINI,
                    model = resolvedModel,
                    isEnabled = true
                )
                notebookPreferences.saveProfile(newProfile)
                aiManager.secureKeyStorage.saveProfileKey(newProfile.id, cleanKey)
                if (verification.isQuotaLimited) {
                    aiManager.usageTracker.recordProfileFailure(
                        newProfile.id,
                        AiTask.TRANSCRIPTION,
                        AiProviderType.GEMINI,
                        isQuotaBlocked = true
                    )
                } else {
                    aiManager.usageTracker.recordProfileSuccess(
                        newProfile.id,
                        AiTask.TRANSCRIPTION,
                        AiProviderType.GEMINI
                    )
                }
                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                    infoMessage = if (verification.isQuotaLimited) {
                        "Added '$finalName' (valid key — currently at quota limit 429; saved for automatic use once quota renews)."
                    } else {
                        "Connected & added '$finalName' to your backup Gemini APIs."
                    }
                )
                onResult(Result.success(newProfile))
            } else {
                val err = verification.error
                    ?: IllegalStateException(verification.message.ifBlank { "Connection test failed. Key was not added." })
                onResult(Result.failure(err))
            }
        }
    }

    /**
     * Updates an existing backup Gemini API's nickname and/or API key.
     * If a new key is provided, verifies it first and accepts both connected keys and valid 429-limited keys.
     */
    fun testAndUpdateBackupGeminiProfile(
        profile: ApiProfile,
        newName: String,
        newApiKey: String?,
        onResult: (Result<ApiProfile>) -> Unit
    ) {
        val cleanName = newName.trim().ifBlank { profile.name }
        val cleanKey = newApiKey?.trim().orEmpty()
        val resolvedModel = com.example.ai.provider.DEFAULT_GEMINI_MODEL

        if (cleanKey.isBlank()) {
            val updated = profile.copy(name = cleanName, model = resolvedModel)
            notebookPreferences.saveProfile(updated)
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                infoMessage = "Updated '$cleanName'."
            )
            onResult(Result.success(updated))
            return
        }

        viewModelScope.launch {
            val verification = aiManager.verifyGeminiKeyForStorage(
                apiKey = cleanKey,
                modelName = resolvedModel
            )
            if (verification.canSave) {
                val updated = profile.copy(name = cleanName, model = resolvedModel)
                notebookPreferences.saveProfile(updated)
                aiManager.secureKeyStorage.saveProfileKey(updated.id, cleanKey)
                if (verification.isQuotaLimited) {
                    aiManager.usageTracker.recordProfileFailure(
                        updated.id,
                        AiTask.TRANSCRIPTION,
                        AiProviderType.GEMINI,
                        isQuotaBlocked = true
                    )
                } else {
                    aiManager.usageTracker.recordProfileSuccess(
                        updated.id,
                        AiTask.TRANSCRIPTION,
                        AiProviderType.GEMINI
                    )
                }
                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                    infoMessage = if (verification.isQuotaLimited) {
                        "Updated '$cleanName' (valid key — currently at quota limit 429; ready once quota renews)."
                    } else {
                        "Verified & updated key for '$cleanName'."
                    }
                )
                onResult(Result.success(updated))
            } else {
                val err = verification.error
                    ?: IllegalStateException(verification.message.ifBlank { "Connection test failed. Key was not updated." })
                onResult(Result.failure(err))
            }
        }
    }

    fun deleteProfile(profileId: String) {
        val profile = notebookPreferences.getProfile(profileId)
        val name = profile?.name ?: "Gemini API"
        notebookPreferences.deleteProfile(profileId)
        aiManager.secureKeyStorage.removeProfileKey(profileId)
        aiManager.usageTracker.resetProfileUsage(profileId)
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
            infoMessage = "'$name' removed."
        )
    }

    fun saveProfileApiKey(profileId: String, key: String) {
        aiManager.secureKeyStorage.saveProfileKey(profileId, key)
        if (profileId == NotebookPreferences.MAIN_GEMINI_PROFILE_ID) {
            aiManager.secureKeyStorage.saveApiKey(AiProviderType.GEMINI, key)
        }
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
            infoMessage = "API key saved."
        )
    }

    fun removeProfileApiKey(profileId: String) {
        aiManager.secureKeyStorage.removeProfileKey(profileId)
        if (profileId == NotebookPreferences.MAIN_GEMINI_PROFILE_ID) {
            aiManager.secureKeyStorage.removeApiKey(AiProviderType.GEMINI)
        }
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
            infoMessage = "API key removed."
        )
    }

    fun getMaskedProfileKey(profile: ApiProfile): String {
        return aiManager.secureKeyStorage.getMaskedProfileKey(profile.id, AiProviderType.GEMINI)
    }

    fun testProfile(profile: ApiProfile, task: AiTask = AiTask.TRANSCRIPTION, onResult: (Result<String>) -> Unit) {
        viewModelScope.launch {
            val result = aiManager.testProfile(profile, task)
            onResult(result)
        }
    }

    fun promptFormatTranscript(note: VoiceNote) {
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(activeFormatDialogNote = note)
    }

    fun dismissFormatTranscriptDialog() {
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(activeFormatDialogNote = null)
    }

    fun formatNoteTranscript(note: VoiceNote, targetFormat: GeminiTranscriptionFormat) {
        val transcript = note.transcription
        if (transcript.isNullOrBlank()) {
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                activeFormatDialogNote = null,
                errorMessage = "Note has no transcript to format."
            )
            return
        }

        val currentSettings = _dialogsAndMessages.value.settings
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
            activeFormatDialogNote = null,
            aiTranscribingNoteId = note.id,
            infoMessage = "Formatting transcript to ${targetFormat.displayName}..."
        )

        viewModelScope.launch {
            val result = aiManager.formatTranscript(
                text = transcript,
                targetFormat = targetFormat,
                config = currentSettings.formattingAiConfig,
                isFullAiMode = currentSettings.fullAiMode,
                isExplicitUserAction = true,
                profiles = currentSettings.apiProfiles
            )

            if (result.isSuccess) {
                val formatted = result.getOrThrow()
                repository.editTranscription(note.id, formatted)
                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                    aiTranscribingNoteId = null,
                    infoMessage = "Transcript formatted to ${targetFormat.displayName}"
                )
            } else {
                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                    aiTranscribingNoteId = null,
                    errorMessage = "Formatting failed: ${result.exceptionOrNull()?.message}"
                )
            }
        }
    }

    // --- Reminder Actions ---

    fun promptEditReminder(note: VoiceNote) {
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(activeReminderDialogNote = note)
    }

    fun dismissReminderDialog() {
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(activeReminderDialogNote = null)
    }

    fun saveReminderDetails(note: VoiceNote, task: String, timestampMs: Long?, isEnabled: Boolean) {
        viewModelScope.launch {
            if (isEnabled && timestampMs != null && timestampMs > System.currentTimeMillis()) {
                val scheduled = reminderManager.scheduleAlarm(
                    noteId = note.id,
                    title = task.ifBlank { note.title },
                    text = note.transcription ?: "Voice note reminder",
                    targetTimestampMs = timestampMs
                )
                repository.updateReminderDetails(
                    id = note.id,
                    timestamp = timestampMs,
                    task = task.ifBlank { note.title },
                    isEnabled = scheduled,
                    status = if (scheduled) "SCHEDULED" else "UNSCHEDULED"
                )
                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                    activeReminderDialogNote = null,
                    infoMessage = if (scheduled) {
                        "Reminder scheduled for ${AudioFileManager.formatTimestamp(timestampMs)}"
                    } else {
                        "Reminder saved, but alarm scheduling failed (check alarm/notification permissions)."
                    }
                )
            } else {
                reminderManager.cancelAlarm(note.id)
                val status = if (note.reminderStatus == "COMPLETED") {
                    "COMPLETED"
                } else if (isEnabled && timestampMs == null) {
                    "UNSCHEDULED"
                } else {
                    "CANCELLED"
                }
                repository.updateReminderDetails(
                    id = note.id,
                    timestamp = timestampMs,
                    task = task.ifBlank { note.title },
                    isEnabled = false,
                    status = status
                )
                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                    activeReminderDialogNote = null,
                    infoMessage = if (!isEnabled) "Reminder disabled." else "Reminder updated."
                )
            }
        }
    }

    fun markReminderCompleted(noteId: Long) {
        viewModelScope.launch {
            reminderManager.cancelAlarm(noteId)
            com.example.reminder.ReminderRinger.stopRinging()
            val note = repository.getNoteById(noteId)
            if (note != null) {
                repository.updateReminderDetails(
                    id = noteId,
                    timestamp = note.reminderTimestamp,
                    task = note.reminderTask,
                    isEnabled = false,
                    status = "COMPLETED"
                )
                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                    infoMessage = "Reminder marked as completed."
                )
            }
        }
    }

    fun deleteReminder(note: VoiceNote) {
        viewModelScope.launch {
            reminderManager.cancelAlarm(note.id)
            repository.updateReminderDetails(note.id, null, null, false, "NONE")
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                activeReminderDialogNote = null,
                infoMessage = "Reminder removed."
            )
        }
    }

    // --- Automatic Transcription Orchestration ---

    /**
     * Intelligently orchestrates automatic transcription following recording save.
     * Uses local Whisper first where available; optionally falls back to Gemini AI when
     * local transcription fails, returns empty/hallucinatory text, or when the user requires
     * specialized Romanized Bangla or English translation formats.
     */
    private fun processAutomaticTranscription(note: VoiceNote) {
        val currentSettings = _dialogsAndMessages.value.settings
        if (!currentSettings.autoTranscription) return

        val mode = currentSettings.transcriptionMode
        val format = currentSettings.defaultTranscriptionFormat
        val taskConfig = currentSettings.transcriptionAiConfig
        val provider = taskConfig.provider
        val isCloudConfigured = taskConfig.enabled &&
                (aiManager.hasEligibleApiKey(AiTask.TRANSCRIPTION, taskConfig, currentSettings.apiProfiles) ||
                        (provider == AiProviderType.GEMINI && geminiTranscriber.isApiKeyConfigured()))
        val audioFile = File(note.filePath)
        if (!audioFile.exists() || audioFile.length() == 0L) return

        when (mode) {
            com.example.data.TranscriptionMode.AUTO_SELECT -> {
                // Mode A: Auto-select
                // When Full AI Mode is ON and cloud AI is configured, transcribe instantly with Cloud AI (Gemini).
                // If Full AI Mode is OFF, use local Whisper.
                if (currentSettings.fullAiMode && isCloudConfigured) {
                    _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                        aiTranscribingNoteId = note.id,
                        infoMessage = "Voice note saved. Transcribing with ${provider.displayName}..."
                    )
                    viewModelScope.launch {
                        var completedTranscript: String? = null
                        transcriptionMutex.withLock {
                            try {
                                val aiResult = aiManager.transcribeAudio(
                                    audioFile = audioFile,
                                    format = format,
                                    config = taskConfig,
                                    isFullAiMode = currentSettings.fullAiMode,
                                    isExplicitUserAction = false,
                                    profiles = currentSettings.apiProfiles
                                )
                                if (aiResult.isSuccess) {
                                    val transcript = aiResult.getOrThrow()
                                    repository.updateTranscription(note.id, transcript)
                                    _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                                        aiTranscribingNoteId = null,
                                        infoMessage = "AI transcription completed (${format.displayName})"
                                    )
                                    completedTranscript = transcript
                                } else {
                                    // Fallback to local Whisper if model is available
                                    val whisperStatus = audioTranscriber.getModelStatus()
                                    if (whisperStatus.isAvailable) {
                                        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                                            aiTranscribingNoteId = null,
                                            transcribingNoteId = note.id,
                                            infoMessage = "AI transcription failed, trying local Whisper..."
                                        )
                                        val whisperResult = audioTranscriber.transcribe(audioFile, preferredLanguage)
                                        val whisperText = whisperResult.getOrNull()?.trim()
                                        if (whisperResult.isSuccess && !whisperText.isNullOrBlank()) {
                                            repository.updateTranscription(note.id, whisperText)
                                            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                                                transcribingNoteId = null,
                                                infoMessage = "Transcribed with local Whisper"
                                            )
                                            completedTranscript = whisperText
                                        } else {
                                            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                                                transcribingNoteId = null,
                                                errorMessage = "Transcription failed: ${aiResult.exceptionOrNull()?.message}"
                                            )
                                        }
                                    } else {
                                        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                                            aiTranscribingNoteId = null,
                                            errorMessage = "AI transcription failed: ${aiResult.exceptionOrNull()?.message}"
                                        )
                                    }
                                }
                            } catch (e: Exception) {
                                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                                    aiTranscribingNoteId = null,
                                    errorMessage = "Transcription error: ${e.message}"
                                )
                            }
                        }
                        completedTranscript?.let { applyTitleAndReminders(note, it) }
                    }
                } else {
                    // Full AI Mode is OFF: Transcribe locally with Whisper
                    val whisperStatus = audioTranscriber.getModelStatus()
                    if (whisperStatus.isAvailable) {
                        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                            transcribingNoteId = note.id,
                            infoMessage = "Voice note saved. Transcribing locally..."
                        )
                        viewModelScope.launch {
                            transcriptionMutex.withLock {
                                try {
                                    val whisperResult = audioTranscriber.transcribe(audioFile, preferredLanguage)
                                    val whisperText = whisperResult.getOrNull()?.trim()
                                    if (whisperResult.isSuccess && !whisperText.isNullOrBlank()) {
                                        repository.updateTranscription(note.id, whisperText)
                                        applyTitleAndReminders(note, whisperText)
                                        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                                            transcribingNoteId = null,
                                            infoMessage = "Transcription saved to note"
                                        )
                                    } else {
                                        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                                            transcribingNoteId = null,
                                            errorMessage = "Local transcription failed: ${whisperResult.exceptionOrNull()?.message ?: "No speech recognized"}"
                                        )
                                    }
                                } catch (e: Exception) {
                                    _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                                        transcribingNoteId = null,
                                        errorMessage = "Transcription error: ${e.message}"
                                    )
                                }
                            }
                        }
                    } else {
                        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                            activeTranscribeDialogNote = note,
                            modelStatus = whisperStatus,
                            infoMessage = "Voice note saved locally (Offline Whisper required)."
                        )
                    }
                }
            }

            com.example.data.TranscriptionMode.LOCAL_ONLY -> {
                // Mode B: Local AI only
                // Strictly offline Whisper. NEVER send audio to cloud services.
                val whisperStatus = audioTranscriber.getModelStatus()
                if (whisperStatus.isAvailable) {
                    _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                        transcribingNoteId = note.id,
                        infoMessage = "Transcribing with local Whisper..."
                    )
                    viewModelScope.launch {
                        transcriptionMutex.withLock {
                            try {
                                val result = audioTranscriber.transcribe(audioFile, preferredLanguage)
                                if (result.isSuccess) {
                                    val transcript = result.getOrThrow()
                                    repository.updateTranscription(note.id, transcript)
                                    applyTitleAndReminders(note, transcript)
                                    _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                                        transcribingNoteId = null,
                                        infoMessage = "Transcription saved to note (Local Whisper)"
                                    )
                                } else {
                                    _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                                        transcribingNoteId = null,
                                        errorMessage = "Local transcription failed: ${result.exceptionOrNull()?.message}"
                                    )
                                }
                            } catch (e: Exception) {
                                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                                    transcribingNoteId = null,
                                    errorMessage = "Local transcription error: ${e.message}"
                                )
                            }
                        }
                    }
                } else {
                    _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                        activeTranscribeDialogNote = note,
                        modelStatus = whisperStatus,
                        infoMessage = "Local model required. Please download Whisper model to transcribe."
                    )
                }
            }

            com.example.data.TranscriptionMode.CLOUD_ONLY -> {
                // Mode C: Cloud AI only
                if (!currentSettings.fullAiMode) {
                    _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                        infoMessage = "Voice note saved. Automatic cloud transcription is paused (Full AI Mode is off)."
                    )
                    return
                }

                if (!isCloudConfigured) {
                    _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                        errorMessage = "API key for ${provider.displayName} is not configured in Settings. Audio preserved."
                    )
                    return
                }

                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                    aiTranscribingNoteId = note.id,
                    infoMessage = "Transcribing with ${provider.displayName} (${format.displayName})..."
                )
                viewModelScope.launch {
                    var completedTranscript: String? = null
                    transcriptionMutex.withLock {
                        try {
                            val aiResult = aiManager.transcribeAudio(
                                audioFile = audioFile,
                                format = format,
                                config = taskConfig,
                                isFullAiMode = currentSettings.fullAiMode,
                                isExplicitUserAction = false,
                                profiles = currentSettings.apiProfiles
                            )
                            if (aiResult.isSuccess) {
                                val transcript = aiResult.getOrThrow()
                                repository.updateTranscription(note.id, transcript)
                                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                                    aiTranscribingNoteId = null,
                                    infoMessage = "AI transcription completed (${format.displayName})"
                                )
                                completedTranscript = transcript
                            } else {
                                val errDetail = (aiResult.exceptionOrNull()?.message ?: "Unknown error").trimEnd('.')
                                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                                    aiTranscribingNoteId = null,
                                    errorMessage = "Cloud transcription failed: $errDetail. Recording preserved."
                                )
                            }
                        } catch (e: Exception) {
                            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                                aiTranscribingNoteId = null,
                                errorMessage = "Cloud transcription error: ${e.message}. Recording preserved."
                            )
                        }
                    }
                    completedTranscript?.let { applyTitleAndReminders(note, it) }
                }
            }
        }
    }

    private suspend fun applyTitleAndReminders(note: VoiceNote, transcript: String) {
        val currentSettings = _dialogsAndMessages.value.settings
        val intelligentTitle = TitleGenerator.generateTitle(transcript)

        // 2. Reminder Detection & Scheduling
        if (currentSettings.autoReminderDetection) {
            val localDetection = reminderManager.detectReminder(transcript)
            val isCloudKeyAvailable = aiManager.hasEligibleApiKey(
                task = AiTask.REMINDER_INTERPRETATION,
                config = currentSettings.reminderAiConfig,
                profiles = currentSettings.apiProfiles
            ) || (currentSettings.reminderAiConfig.provider == AiProviderType.GEMINI && geminiTranscriber.isApiKeyConfigured())

            val reminder = if (currentSettings.reminderAiConfig.enabled &&
                currentSettings.fullAiMode &&
                isCloudKeyAvailable
            ) {
                val aiResult = aiManager.interpretReminder(
                    transcript = transcript,
                    config = currentSettings.reminderAiConfig,
                    isFullAiMode = true,
                    isExplicitUserAction = false,
                    profiles = currentSettings.apiProfiles
                )
                if (aiResult.isSuccess && aiResult.getOrThrow().action != ReminderAction.IGNORE) {
                    val aiReminder = aiResult.getOrThrow()
                    // If local regex detected a relative delay (e.g. 10s, 20s), refine targetTimestampMs
                    if (localDetection?.targetTimestampMs != null) {
                        aiReminder.copy(
                            targetTimestampMs = localDetection.targetTimestampMs,
                            isExplicitDateTime = true
                        )
                    } else {
                        aiReminder
                    }
                } else {
                    localDetection
                }
            } else {
                localDetection
            }

            if (reminder != null && reminder.action != ReminderAction.IGNORE) {
                // Determine short, natural, humanized action title (e.g. "ওষুধ খাও", "App টি চেক করো")
                val rawAction = if (!reminder.taskSummary.isNullOrBlank() && reminder.taskSummary != transcript) {
                    reminder.taskSummary
                } else {
                    intelligentTitle ?: "Voice Note"
                }
                val actionTitle = TitleGenerator.humanizeActionTitle(rawAction)

                // Save action title to note title
                repository.updateNoteTitle(note.id, actionTitle)

                when (reminder.action) {
                    ReminderAction.CANCEL -> {
                        val targetNote = reminder.targetQuery?.let { query ->
                            repository.findActiveReminderByQuery(query)
                        } ?: note
                        reminderManager.cancelAlarm(targetNote.id)
                        soundEffectsManager.playCancelSound()
                        repository.updateReminderDetails(
                            id = targetNote.id,
                            timestamp = targetNote.reminderTimestamp,
                            task = targetNote.reminderTask,
                            isEnabled = false,
                            status = "CANCELLED"
                        )
                        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                            infoMessage = "Reminder cancelled for \"${targetNote.reminderTask ?: targetNote.title}\""
                        )
                    }
                    ReminderAction.UPDATE -> {
                        val targetNote = reminder.targetQuery?.let { query ->
                            repository.findActiveReminderByQuery(query)
                        } ?: note
                        val now = System.currentTimeMillis()
                        val relSec = reminder.relativeSeconds
                            ?: localDetection?.relativeSeconds
                            ?: ReminderManager.extractRelativeSeconds(transcript)

                        var updateTime = if (relSec != null && relSec > 0) {
                            now + (relSec * 1000L)
                        } else {
                            reminder.targetTimestampMs
                        }

                        if (updateTime == null || updateTime <= now) {
                            if (localDetection?.targetTimestampMs != null && localDetection.targetTimestampMs > now) {
                                updateTime = localDetection.targetTimestampMs
                            } else if (updateTime != null && (now - updateTime) < 30_000L) {
                                updateTime = now + 5_000L
                            }
                        }
                        if (updateTime != null && updateTime > now) {
                            soundEffectsManager.playReminderDetectedSound()
                            val scheduled = reminderManager.scheduleAlarm(
                                noteId = targetNote.id,
                                title = actionTitle,
                                text = targetNote.transcription ?: "Voice note reminder",
                                targetTimestampMs = updateTime
                            )
                            repository.updateReminderDetails(
                                id = targetNote.id,
                                timestamp = updateTime,
                                task = actionTitle,
                                isEnabled = scheduled,
                                status = if (scheduled) "SCHEDULED" else "UNSCHEDULED"
                            )
                            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                                infoMessage = if (scheduled) {
                                    "Reminder rescheduled for ${AudioFileManager.formatTimestamp(updateTime)}"
                                } else {
                                    "Reminder rescheduled, but alarm scheduling failed (check alarm/notification permissions)."
                                }
                            )
                        }
                    }
                    ReminderAction.CREATE -> {
                        soundEffectsManager.playReminderDetectedSound()
                        val now = System.currentTimeMillis()
                        // Prioritize fresh relativeSeconds calculation so AI network latency does NOT swallow tight constraints
                        val relativeSec = reminder.relativeSeconds
                            ?: localDetection?.relativeSeconds
                            ?: ReminderManager.extractRelativeSeconds(transcript)

                        var targetTime = if (relativeSec != null && relativeSec > 0) {
                            // FRESH calculation at scheduling moment: 5s constraint fires 5s from NOW
                            now + (relativeSec * 1000L)
                        } else {
                            reminder.targetTimestampMs
                        }

                        // Refine or adjust targetTime if missing, or if network roundtrip made it slightly in the past
                        if (targetTime == null || targetTime <= now) {
                            if (localDetection?.targetTimestampMs != null && localDetection.targetTimestampMs > now) {
                                targetTime = localDetection.targetTimestampMs
                            } else if (targetTime != null && (now - targetTime) < 60_000L) {
                                targetTime = now + 5_000L
                            }
                        }

                        // Guarantee at least 2 seconds in future for positive scheduling
                        if (targetTime != null && targetTime <= now) {
                            targetTime = now + 5_000L
                        }

                        if (targetTime != null) {
                            if (currentSettings.autoReminderScheduling) {
                                val scheduled = reminderManager.scheduleAlarm(
                                    noteId = note.id,
                                    title = actionTitle,
                                    text = transcript,
                                    targetTimestampMs = targetTime
                                )
                                repository.updateReminderDetails(
                                    id = note.id,
                                    timestamp = targetTime,
                                    task = actionTitle,
                                    isEnabled = scheduled,
                                    status = if (scheduled) "SCHEDULED" else "UNSCHEDULED"
                                )
                                val delaySecs = ((targetTime - now) / 1000).coerceAtLeast(1L)
                                val timeLabel = if (delaySecs in 1..60) {
                                    "in ${delaySecs}s"
                                } else {
                                    AudioFileManager.formatTimestamp(targetTime)
                                }
                                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                                    infoMessage = if (scheduled) {
                                        "Reminder scheduled: \"$actionTitle\" ($timeLabel)"
                                    } else {
                                        "Reminder detected: $actionTitle (Alarm scheduling failed - check alarm permissions)"
                                    }
                                )

                                // For tight constraints (<= 60s), launch a coroutine timer as a guaranteed immediate trigger
                                val delayMs = targetTime - System.currentTimeMillis()
                                if (delayMs in 100L..60_000L) {
                                    viewModelScope.launch {
                                        delay(delayMs)
                                        try {
                                            val app = getApplication<Application>()
                                            val fireIntent = Intent(app, ReminderBroadcastReceiver::class.java).apply {
                                                action = ReminderBroadcastReceiver.ACTION_FIRE_REMINDER
                                                putExtra(ReminderBroadcastReceiver.EXTRA_NOTE_ID, note.id)
                                                putExtra(ReminderBroadcastReceiver.EXTRA_NOTE_TITLE, actionTitle)
                                                putExtra(ReminderBroadcastReceiver.EXTRA_REMINDER_TASK, actionTitle)
                                                putExtra(ReminderBroadcastReceiver.EXTRA_REMINDER_TEXT, transcript)
                                            }
                                            app.sendBroadcast(fireIntent)
                                        } catch (e: Exception) {
                                            Log.w("VoiceNoteViewModel", "Tight constraint countdown trigger failed", e)
                                        }
                                    }
                                }
                            } else {
                                repository.updateReminderDetails(
                                    id = note.id,
                                    timestamp = targetTime,
                                    task = actionTitle,
                                    isEnabled = false,
                                    status = "UNSCHEDULED"
                                )
                                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                                    infoMessage = "Reminder detected: $actionTitle (Tap bell to schedule)"
                                )
                            }
                        } else {
                            // Date/time missing or ambiguous: preserve reminder intent without scheduling
                            repository.updateReminderDetails(
                                id = note.id,
                                timestamp = null,
                                task = actionTitle,
                               isEnabled = false,
                                status = "UNSCHEDULED"
                            )
                            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                                infoMessage = "Reminder detected: $actionTitle (Tap bell to set time)"
                            )
                        }
                    }
                    else -> {}
                }
            } else {
                // Not a reminder: apply intelligent title to ordinary note
                if (currentSettings.autoTitleGeneration && !intelligentTitle.isNullOrBlank()) {
                    repository.updateNoteTitle(note.id, intelligentTitle)
                }
            }
        } else {
            // Reminder detection disabled: apply intelligent title to ordinary note
            if (currentSettings.autoTitleGeneration && !intelligentTitle.isNullOrBlank()) {
                repository.updateNoteTitle(note.id, intelligentTitle)
            }
        }
    }

    private fun isRepetitiveLoop(text: String): Boolean {
        if (text.length < 30) return false
        val words = text.split("\\s+".toRegex())
        if (words.size < 8) return false
        for (i in 0 until words.size - 5) {
            val phrase = "${words[i]} ${words[i+1]} ${words[i+2]}"
            val count = text.windowed(phrase.length, 1).count { it == phrase }
            if (count >= 3) return true
        }
        return false
    }

    // --- Offline Speech-to-Text Transcription Actions (Manual) ---

    fun promptTranscribe(note: VoiceNote) {
        val status = audioTranscriber.getModelStatus()
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
            activeTranscribeDialogNote = note,
            modelStatus = status
        )
    }

    fun dismissTranscribeDialog() {
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
            activeTranscribeDialogNote = null,
            modelDownloadProgress = null
        )
    }

    fun downloadWhisperModel() {
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
            isDownloadingModel = true,
            modelDownloadProgress = 0f
        )
        viewModelScope.launch {
            val result = audioTranscriber.downloadModel { progress ->
                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                    modelDownloadProgress = progress
                )
            }
            if (result.isSuccess) {
                val updatedStatus = audioTranscriber.getModelStatus()
                val waitingNote = _dialogsAndMessages.value.activeTranscribeDialogNote
                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                    isDownloadingModel = false,
                    modelDownloadProgress = null,
                    modelStatus = updatedStatus,
                    infoMessage = "Whisper model downloaded successfully. Ready for offline transcription."
                )
                if (waitingNote != null && updatedStatus.isAvailable) {
                    startTranscribe(waitingNote, preferredLanguage)
                }
            } else {
                _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                    isDownloadingModel = false,
                    modelDownloadProgress = null,
                    errorMessage = "Failed to download model: ${result.exceptionOrNull()?.message}"
                )
            }
        }
    }

    fun startTranscribe(note: VoiceNote, language: String = preferredLanguage) {
        preferredLanguage = language

        if (_dialogsAndMessages.value.transcribingNoteId == note.id ||
            _dialogsAndMessages.value.aiTranscribingNoteId == note.id
        ) {
            return
        }

        val audioFile = File(note.filePath)
        if (!audioFile.exists() || audioFile.length() == 0L) {
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                activeTranscribeDialogNote = null,
                errorMessage = "Audio file not found on device storage"
            )
            return
        }

        val status = audioTranscriber.getModelStatus()
        if (!status.isAvailable) {
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                modelStatus = status,
                activeTranscribeDialogNote = note,
                errorMessage = "Offline Whisper model is not downloaded yet. Please download it first."
            )
            return
        }

        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
            activeTranscribeDialogNote = null,
            transcribingNoteId = note.id,
            infoMessage = "Transcribing voice note locally... Please wait."
        )

        viewModelScope.launch {
            transcriptionMutex.withLock {
                try {
                    val result = audioTranscriber.transcribe(audioFile, language)
                    if (result.isSuccess) {
                        val transcript = result.getOrThrow()
                        repository.updateTranscription(note.id, transcript)
                        applyTitleAndReminders(note, transcript)
                        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                            transcribingNoteId = null,
                            infoMessage = "Transcription saved to note"
                        )
                    } else {
                        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                            transcribingNoteId = null,
                            errorMessage = "Transcription failed: ${result.exceptionOrNull()?.message}"
                        )
                    }
                } catch (e: Exception) {
                    _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                        transcribingNoteId = null,
                        errorMessage = "Transcription failed: ${e.message}"
                    )
                }
            }
        }
    }

    // --- Google Gemini AI Audio Transcription Actions (Manual) ---

    fun promptAiTranscribe(note: VoiceNote) {
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
            activeAiTranscribeDialogNote = note
        )
    }

    fun dismissAiTranscribeDialog() {
        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
            activeAiTranscribeDialogNote = null
        )
    }

    fun startAiTranscribe(
        note: VoiceNote,
        format: GeminiTranscriptionFormat = _dialogsAndMessages.value.settings.defaultTranscriptionFormat
    ) {
        if (_dialogsAndMessages.value.aiTranscribingNoteId == note.id ||
            _dialogsAndMessages.value.transcribingNoteId == note.id
        ) {
            return
        }

        val audioFile = File(note.filePath)
        if (!audioFile.exists() || audioFile.length() == 0L) {
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                activeAiTranscribeDialogNote = null,
                errorMessage = "Audio file not found on device storage"
            )
            return
        }

        val currentSettings = _dialogsAndMessages.value.settings
        val taskConfig = currentSettings.transcriptionAiConfig
        val provider = taskConfig.provider

        if (!taskConfig.enabled) {
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                activeAiTranscribeDialogNote = null,
                errorMessage = "AI Transcription task is disabled in Settings."
            )
            return
        }

        val hasKey = aiManager.hasEligibleApiKey(
            task = AiTask.TRANSCRIPTION,
            config = taskConfig,
            profiles = currentSettings.apiProfiles
        ) || (provider == AiProviderType.GEMINI && geminiTranscriber.isApiKeyConfigured())
        if (!hasKey) {
            _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                activeAiTranscribeDialogNote = null,
                errorMessage = "API key for ${provider.displayName} is not configured. Please add it in Settings."
            )
            return
        }

        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
            activeAiTranscribeDialogNote = null,
            aiTranscribingNoteId = note.id,
            infoMessage = "Transcribing with ${provider.displayName} (${format.displayName})... Please wait."
        )

        viewModelScope.launch {
            var completedTranscript: String? = null
            transcriptionMutex.withLock {
                try {
                    val result = aiManager.transcribeAudio(
                        audioFile = audioFile,
                        format = format,
                        config = taskConfig,
                        isFullAiMode = currentSettings.fullAiMode,
                        isExplicitUserAction = true,
                        profiles = currentSettings.apiProfiles
                    )
                    if (result.isSuccess) {
                        val transcript = result.getOrThrow()
                        repository.updateTranscription(note.id, transcript)
                        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                            aiTranscribingNoteId = null,
                            infoMessage = "AI transcription completed (${format.displayName})"
                        )
                        completedTranscript = transcript
                    } else {
                        val err = result.exceptionOrNull()?.message ?: "Unknown error"
                        _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                            aiTranscribingNoteId = null,
                            errorMessage = "AI transcription failed: $err"
                        )
                    }
                } catch (e: Exception) {
                    _dialogsAndMessages.value = _dialogsAndMessages.value.copy(
                        aiTranscribingNoteId = null,
                        errorMessage = "AI transcription error: ${e.message}"
                    )
                }
            }
            completedTranscript?.let { applyTitleAndReminders(note, it) }
        }
    }

    override fun onCleared() {
        super.onCleared()
        pendingStartRecordingJob?.cancel()
        recordingTimerJob?.cancel()
        playbackPollingJob?.cancel()
        audioRecorder.cancel()
        audioPlayer.release()
        audioTranscriber.release()
    }

    companion object {
        const val DEFAULT_START_SOUND_ISOLATION_DELAY_MS = 420L

        fun provideFactory(application: Application): androidx.lifecycle.ViewModelProvider.Factory {
            return object : androidx.lifecycle.ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                    val db = AppDatabase.getDatabase(application)
                    val fileManager = AudioFileManager(application)
                    val repo = VoiceNoteRepositoryImpl(db.voiceNoteDao(), fileManager)
                    val recorder = AndroidAudioRecorder(application)
                    val player = AndroidAudioPlayer(application)
                    val transcriber = WhisperAudioTranscriber(application)
                    val geminiTranscriber = GeminiAudioTranscriber(application)
                    val preferences = NotebookPreferences(application)
                    val reminderMgr = ReminderManager(application)
                    val aiMgr = AiManager(application)
                    return VoiceNoteViewModel(
                        application = application,
                        repository = repo,
                        audioRecorder = recorder,
                        audioPlayer = player,
                        audioFileManager = fileManager,
                        audioTranscriber = transcriber,
                        geminiTranscriber = geminiTranscriber,
                        notebookPreferences = preferences,
                        reminderManager = reminderMgr,
                        aiManager = aiMgr
                    ) as T
                }
            }
        }
    }
}
