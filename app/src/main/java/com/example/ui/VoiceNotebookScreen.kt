package com.example.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.components.BatchDeleteConfirmationDialog
import com.example.ui.components.DeleteConfirmationDialog
import com.example.ui.components.EditTitleDialog
import com.example.ui.components.FormatTranscriptDialog
import com.example.ui.components.GeminiTranscribeDialog
import com.example.ui.components.NoteItemCard
import com.example.ui.components.PermissionRationaleCard
import com.example.ui.components.RecordingBottomBar
import com.example.ui.components.ReminderEditorDialog
import com.example.ui.components.SaveNoteDialog
import com.example.ui.components.SettingsDialog
import com.example.ui.components.TranscribeDialog

/**
 * Main application screen for AI Voice Notebook.
 * Coordinates note listing, audio playback, microphone recording bar, and search.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceNotebookScreen(
    viewModel: VoiceNoteViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val notesListState = rememberLazyListState()
    val archivesListState = rememberLazyListState()
    val remindersListState = rememberLazyListState()
    val activeListState = when (uiState.selectedTab) {
        BottomTab.NOTES -> notesListState
        BottomTab.ARCHIVES -> archivesListState
        BottomTab.REMINDERS -> remindersListState
    }

    var isSearchExpanded by remember { mutableStateOf(false) }
    var hasPermissionDenied by remember { mutableStateOf(false) }

    // Launcher for POST_NOTIFICATIONS runtime permission on Android 13+
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { /* Handled gracefully */ }

    // Launcher for Storage Access Framework (SAF) folder picker (Play Policy compliant)
    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            try {
                val flags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                context.contentResolver.takePersistableUriPermission(treeUri, flags)
            } catch (_: SecurityException) {
                // Persistable permission may not be offered on custom/OEM document providers
            }
            val folderName = com.example.audio.AudioFileManager(context).resolveFolderDisplayName(treeUri)
            viewModel.setStorageFolder(treeUri.toString(), folderName)
        }
    }

    LaunchedEffect(Unit) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            val notifGranted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!notifGranted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    // Launcher for RECORD_AUDIO runtime permission
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            hasPermissionDenied = false
            viewModel.startPushToTalkRecording()
            viewModel.lockRecording()
        } else {
            hasPermissionDenied = true
        }
    }

    fun handleRecordClick() {
        val permissionCheck = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        )
        if (permissionCheck == PackageManager.PERMISSION_GRANTED) {
            hasPermissionDenied = false
            viewModel.startRecording()
        } else {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun handlePushToTalkStart() {
        val permissionCheck = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        )
        if (permissionCheck == PackageManager.PERMISSION_GRANTED) {
            hasPermissionDenied = false
            viewModel.startPushToTalkRecording()
        } else {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    // Auto-scroll to newly created note without requiring manual scrolling
    LaunchedEffect(uiState.newlyCreatedNoteId) {
        uiState.newlyCreatedNoteId?.let {
            notesListState.animateScrollToItem(0)
            if (uiState.selectedTab != BottomTab.NOTES) {
                activeListState.animateScrollToItem(0)
            }
            viewModel.clearNewlyCreatedNoteId()
        }
    }

    // React to messages via Snackbar
    LaunchedEffect(uiState.errorMessage) {
        uiState.errorMessage?.let { error ->
            snackbarHostState.showSnackbar(error)
            viewModel.clearErrorMessage()
        }
    }

    LaunchedEffect(uiState.infoMessage) {
        uiState.infoMessage?.let { info ->
            snackbarHostState.showSnackbar(info)
            viewModel.clearInfoMessage()
        }
    }

    BackHandler(enabled = uiState.isSelectionMode) {
        viewModel.clearSelection()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("voice_notebook_screen")
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.padding(bottom = 18.dp)
                )
            },
            topBar = {
                if (uiState.isSelectionMode) {
                    val selectedNotes = uiState.notes.filter { it.id in uiState.selectedNoteIds }
                    val shouldUnarchive = uiState.selectedTab == BottomTab.ARCHIVES ||
                        (selectedNotes.isNotEmpty() && selectedNotes.all { it.isArchived })

                    TopAppBar(
                        navigationIcon = {
                            IconButton(
                                onClick = { viewModel.clearSelection() },
                                modifier = Modifier.testTag("batch_close_selection_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Exit selection mode"
                                )
                            }
                        },
                        title = {
                            Text(
                                text = "${uiState.selectedNoteIds.size} selected",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                modifier = Modifier.testTag("batch_selection_count_text")
                            )
                        },
                        actions = {
                            IconButton(
                                onClick = { viewModel.toggleSelectAll(uiState.notes) },
                                modifier = Modifier.testTag("batch_select_all_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SelectAll,
                                    contentDescription = "Select or deselect all notes"
                                )
                            }
                            IconButton(
                                onClick = { viewModel.batchSetArchived(!shouldUnarchive) },
                                modifier = Modifier.testTag("batch_archive_button")
                            ) {
                                Icon(
                                    imageVector = if (shouldUnarchive) Icons.Default.Unarchive else Icons.Default.Archive,
                                    contentDescription = if (shouldUnarchive) "Unarchive selected notes" else "Archive selected notes"
                                )
                            }
                            IconButton(
                                onClick = { viewModel.promptBatchDeleteNotes() },
                                modifier = Modifier.testTag("batch_delete_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = "Delete selected notes",
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            navigationIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            actionIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ),
                        modifier = Modifier.testTag("batch_selection_top_bar")
                    )
                } else {
                    TopAppBar(
                        title = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Default.GraphicEq,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Column {
                                    Text(
                                        text = when (uiState.selectedTab) {
                                            BottomTab.NOTES -> "AI Voice Notebook"
                                            BottomTab.ARCHIVES -> "Archives"
                                            BottomTab.REMINDERS -> "Reminders"
                                        },
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                    )
                                    val subtitleText = when (uiState.selectedTab) {
                                        BottomTab.NOTES -> "${uiState.totalNotesCount} ${if (uiState.totalNotesCount == 1) "recording" else "recordings"}"
                                        BottomTab.ARCHIVES -> "${uiState.archivedNotesCount} ${if (uiState.archivedNotesCount == 1) "archived note" else "archived notes"}"
                                        BottomTab.REMINDERS -> "${uiState.activeRemindersCount} active ${if (uiState.activeRemindersCount == 1) "reminder" else "reminders"}"
                                    }
                                    Text(
                                        text = subtitleText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        },
                        actions = {
                            IconButton(
                                onClick = {
                                    isSearchExpanded = !isSearchExpanded
                                    if (!isSearchExpanded) {
                                        viewModel.setSearchQuery("")
                                    }
                                },
                                modifier = Modifier.testTag("search_toggle_button")
                            ) {
                                Icon(
                                    imageVector = if (isSearchExpanded) Icons.Default.Close else Icons.Default.Search,
                                    contentDescription = if (isSearchExpanded) "Close search" else "Search notes"
                                )
                            }
                            IconButton(
                                onClick = { viewModel.showSettingsDialog() },
                                modifier = Modifier.testTag("settings_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Settings,
                                    contentDescription = "Open Settings"
                                )
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        )
                    )
                }
            },
            bottomBar = {
                // Reserve exact height of the bottom tab bar so list items and snackbars stay cleanly above it
                Spacer(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .height(68.dp)
                )
            }
        ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Collapsible Search Input
            AnimatedVisibility(visible = isSearchExpanded) {
                OutlinedTextField(
                    value = uiState.searchQuery,
                    onValueChange = { viewModel.setSearchQuery(it) },
                    placeholder = { Text("Search by title or tags...") },
                    leadingIcon = {
                        Icon(Icons.Default.Search, contentDescription = null)
                    },
                    trailingIcon = {
                        if (uiState.searchQuery.isNotEmpty()) {
                            IconButton(onClick = { viewModel.setSearchQuery("") }) {
                                Icon(Icons.Default.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .testTag("search_text_field"),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                    )
                )
            }

            // Permission Banner (if previously denied)
            if (hasPermissionDenied) {
                PermissionRationaleCard(
                    onRequestPermission = {
                        permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }

            // Main Content Area
            if (uiState.isLoading) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(modifier = Modifier.testTag("loading_indicator"))
                }
            } else if (uiState.notes.isEmpty()) {
                // Empty state
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                            modifier = Modifier.size(96.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Mic,
                                    contentDescription = null,
                                    modifier = Modifier.size(48.dp),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(20.dp))

                        val emptyTitle = when {
                            uiState.searchQuery.isNotBlank() -> "No Matching Notes"
                            uiState.selectedTab == BottomTab.ARCHIVES -> "No Archived Notes"
                            uiState.selectedTab == BottomTab.REMINDERS -> "No Reminders Yet"
                            else -> "Your Notebook is Empty"
                        }
                        val emptySubtitle = when {
                            uiState.searchQuery.isNotBlank() -> "No voice notes match \"${uiState.searchQuery}\". Try another search term."
                            uiState.selectedTab == BottomTab.ARCHIVES -> "Archive recordings from any note's menu to keep your main workspace focused."
                            uiState.selectedTab == BottomTab.REMINDERS -> "Say 'Remind me to...' in a voice note or tap Set Reminder on any note."
                            else -> "Push & hold the mic button below to record, drag to Discard, Lock, or Pause, and release to save."
                        }

                        Text(
                            text = emptyTitle,
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        Text(
                            text = emptySubtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                    }
                }
            } else {
                // Notes List (keyed by tab so LazyListState never cross-matches keys across tabs)
                key(uiState.selectedTab) {
                    LazyColumn(
                        state = activeListState,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("notes_lazy_column"),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(
                            items = uiState.notes,
                            key = { it.id }
                        ) { note ->
                            val isCurrent = uiState.playbackState.currentNoteId == note.id
                            NoteItemCard(
                                note = note,
                                isCurrentPlaying = isCurrent,
                                isPlaying = isCurrent && uiState.playbackState.isPlaying,
                                currentPositionMs = if (isCurrent) uiState.playbackState.currentPositionMs else 0L,
                                playbackDurationMs = if (isCurrent) uiState.playbackState.durationMs else note.durationMs,
                                isTranscribing = uiState.transcribingNoteId == note.id,
                                isAiTranscribing = uiState.aiTranscribingNoteId == note.id,
                                transcriptionMode = uiState.settings.transcriptionMode,
                                fullAiMode = uiState.settings.fullAiMode,
                                isSelectionMode = uiState.isSelectionMode,
                                isSelected = note.id in uiState.selectedNoteIds,
                                onLongPress = { viewModel.startSelection(note) },
                                onToggleSelect = { viewModel.toggleNoteSelection(note.id) },
                                onTogglePlay = { viewModel.togglePlayNote(note) },
                                onSeek = { seekPos -> viewModel.seekPlayback(seekPos) },
                                onToggleStar = { viewModel.toggleStarred(note) },
                                onToggleArchive = { viewModel.toggleArchived(note) },
                                onEditTitle = { viewModel.promptEditTitle(note) },
                                onDelete = { viewModel.promptDeleteNote(note) },
                                onTranscribe = { viewModel.startTranscribe(note) },
                                onAiTranscribe = { viewModel.startAiTranscribe(note) },
                                onFormatTranscript = { viewModel.promptFormatTranscript(note) },
                                onEditReminder = { viewModel.promptEditReminder(note) },
                                onSaveTranscriptionEdit = { newTranscript ->
                                    viewModel.editNoteTranscription(note.id, newTranscript)
                                },
                                onUndoTranscriptionEdit = {
                                    viewModel.undoNoteTranscription(note.id)
                                }
                            )
                        }
                    }
                }
            }
        }
    }

        // Bottom Menu Tab Bar + Protruding Mic Button & Spread-Out Gesture Targets overlaid cleanly at BottomCenter
        RecordingBottomBar(
            selectedTab = uiState.selectedTab,
            isSettingsOpen = uiState.isSettingsDialogVisible,
            activeRemindersCount = uiState.activeRemindersCount,
            recordingStatus = uiState.recordingStatus,
            isRecordingLocked = uiState.isRecordingLocked,
            micInputMode = uiState.settings.micInputMode,
            onSelectTab = { viewModel.selectTab(it) },
            onOpenSettings = { viewModel.showSettingsDialog() },
            onStartRecording = { handleRecordClick() },
            onPauseRecording = { viewModel.pauseRecordingWithFeedback() },
            onResumeRecording = { viewModel.resumeRecordingWithFeedback() },
            onStopRecording = { viewModel.stopLockedRecording() },
            onCancelRecording = { viewModel.cancelLockedRecording() },
            onLockRecording = { viewModel.lockRecording() },
            onTargetHover = { viewModel.onMicTargetHover() },
            onPushToTalkStart = { handlePushToTalkStart() },
            onPushToTalkStop = { duration -> viewModel.stopPushToTalkRecording(duration) },
            onPushToTalkCancel = { viewModel.cancelPushToTalkRecording() },
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }

    // Save Recording Dialog
    if (uiState.isSaveDialogVisible) {
        SaveNoteDialog(
            initialTitle = uiState.proposedTitle,
            durationMs = uiState.pendingDurationMs,
            file = uiState.pendingSavedFile,
            onSave = { title, tags -> viewModel.confirmSaveRecording(title, tags) },
            onDiscard = { viewModel.discardPendingRecording() }
        )
    }

    // Rename Note Dialog
    uiState.editingNote?.let { note ->
        EditTitleDialog(
            initialTitle = note.title,
            onConfirm = { newTitle -> viewModel.confirmEditTitle(newTitle) },
            onDismiss = { viewModel.dismissEditTitleDialog() }
        )
    }

    // Delete Confirmation Dialog
    uiState.noteToDelete?.let { note ->
        DeleteConfirmationDialog(
            noteTitle = note.title,
            onConfirm = { viewModel.confirmDeleteNote() },
            onDismiss = { viewModel.dismissDeleteDialog() }
        )
    }

    // Batch Delete Confirmation Dialog
    if (uiState.isBatchDeleteDialogVisible && uiState.selectedNoteIds.isNotEmpty()) {
        BatchDeleteConfirmationDialog(
            selectedCount = uiState.selectedNoteIds.size,
            onConfirm = { viewModel.confirmBatchDeleteNotes() },
            onDismiss = { viewModel.dismissBatchDeleteDialog() }
        )
    }

    // Offline Whisper Transcription Dialog
    uiState.activeTranscribeDialogNote?.let { note ->
        uiState.modelStatus?.let { status ->
            TranscribeDialog(
                note = note,
                modelStatus = status,
                isDownloadingModel = uiState.isDownloadingModel,
                downloadProgress = uiState.modelDownloadProgress,
                isTranscribing = uiState.transcribingNoteId == note.id,
                onDownloadModel = { viewModel.downloadWhisperModel() },
                onStartTranscribe = { language -> viewModel.startTranscribe(note, language) },
                onDismiss = { viewModel.dismissTranscribeDialog() }
            )
        }
    }

    // Google Gemini AI Transcription Dialog
    uiState.activeAiTranscribeDialogNote?.let { note ->
        GeminiTranscribeDialog(
            note = note,
            isApiKeyConfigured = uiState.isGeminiApiKeyConfigured,
            isTranscribing = uiState.aiTranscribingNoteId == note.id,
            initialFormat = uiState.settings.defaultTranscriptionFormat,
            onConfirm = { format -> viewModel.startAiTranscribe(note, format) },
            onDismiss = { viewModel.dismissAiTranscribeDialog() }
        )
    }

    // Format Transcript Dialog
    uiState.activeFormatDialogNote?.let { note ->
        FormatTranscriptDialog(
            note = note,
            initialFormat = uiState.settings.defaultTranscriptionFormat,
            onConfirm = { format -> viewModel.formatNoteTranscript(note, format) },
            onDismiss = { viewModel.dismissFormatTranscriptDialog() }
        )
    }

    // Voice Note Reminder Editor Dialog
    uiState.activeReminderDialogNote?.let { note ->
        ReminderEditorDialog(
            note = note,
            onSave = { task, timestampMs, isEnabled ->
                viewModel.saveReminderDetails(note, task, timestampMs, isEnabled)
            },
            onDeleteReminder = {
                viewModel.deleteReminder(note)
            },
            onDismiss = {
                viewModel.dismissReminderDialog()
            }
        )
    }

    // Settings Dialog
    if (uiState.isSettingsDialogVisible) {
        SettingsDialog(
            settings = uiState.settings,
            isGeminiConfigured = uiState.isGeminiApiKeyConfigured,
            isWhisperModelAvailable = uiState.modelStatus?.isAvailable == true,
            usageRecords = uiState.usageRecords,
            profileQuotaStatuses = uiState.profileQuotaStatuses,
            activeProfileId = uiState.activeGeminiProfileId,
            lastUsedProfileId = uiState.lastUsedGeminiProfileId,
            lastUsedTaskLabel = uiState.lastUsedGeminiTaskLabel,
            lastUsedTimestampMs = uiState.lastUsedGeminiTimestampMs,
            totalNotesCount = uiState.allNotesCount,
            totalStorageBytes = uiState.totalStorageBytes,
            getMaskedKey = { viewModel.getMaskedKey(it) },
            getMaskedProfileKey = { viewModel.getMaskedProfileKey(it) },
            onSaveApiKey = { provider, key -> viewModel.saveApiKey(provider, key) },
            onRemoveApiKey = { provider -> viewModel.removeApiKey(provider) },
            onTestAndSaveMainKey = { key, model, onResult -> viewModel.testAndSaveMainGeminiKey(key, model, onResult) },
            onTestAndAddGeminiProfile = { name, key, model, onResult -> viewModel.testAndAddGeminiProfile(name, key, model, onResult) },
            onTestAndUpdateBackupProfile = { profile, name, key, onResult -> viewModel.testAndUpdateBackupGeminiProfile(profile, name, key, onResult) },
            onSaveProfile = { profile, key -> viewModel.saveProfile(profile, key) },
            onDeleteProfile = { viewModel.deleteProfile(it) },
            onTestProfile = { profile, onResult -> viewModel.testProfile(profile, onResult = onResult) },
            onResetUsage = { viewModel.resetAiUsage() },
            onFullAiModeChange = { viewModel.setFullAiMode(it) },
            onTranscriptionModeChange = { viewModel.setTranscriptionMode(it) },
            onMicInputModeChange = { viewModel.setMicInputMode(it) },
            onAutoTitleChange = { viewModel.setAutoTitleGeneration(it) },
            onAutoTranscribeChange = { viewModel.setAutoTranscription(it) },
            onFormatChange = { viewModel.setDefaultTranscriptionFormat(it) },
            onReminderDetectionChange = { viewModel.setAutoReminderDetection(it) },
            onReminderSchedulingChange = { viewModel.setAutoReminderScheduling(it) },
            onDownloadWhisperModel = { viewModel.downloadWhisperModel() },
            onSelectStorageFolder = { folderPickerLauncher.launch(null) },
            onResetStorageFolder = { viewModel.setStorageFolder(null, null) },
            onDeleteAllNotes = { viewModel.deleteAllVoiceNotes() },
            onDismiss = { viewModel.dismissSettingsDialog() }
        )
    }
}
