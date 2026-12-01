package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Title
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.ai.model.AiProviderType
import com.example.ai.model.AiUsageRecord
import com.example.ai.model.ApiProfile
import com.example.ai.model.ProfileQuotaStatus
import com.example.audio.AudioFileManager
import com.example.data.MicInputMode
import com.example.data.NotebookSettings
import com.example.data.TranscriptionMode
import com.example.transcription.GeminiTranscriptionFormat

/**
 * Settings dialog for configuring Full AI Mode, Main & Backup Gemini API keys,
 * memory management, and automations.
 */
@Composable
fun SettingsDialog(
    settings: NotebookSettings,
    isGeminiConfigured: Boolean,
    isWhisperModelAvailable: Boolean,
    usageRecords: List<AiUsageRecord> = emptyList(),
    profileQuotaStatuses: List<ProfileQuotaStatus> = emptyList(),
    activeProfileId: String? = null,
    lastUsedProfileId: String? = null,
    lastUsedTaskLabel: String? = null,
    lastUsedTimestampMs: Long = 0L,
    totalNotesCount: Int = 0,
    totalStorageBytes: Long = 0L,
    getMaskedKey: (AiProviderType) -> String = { "Configured" },
    getMaskedProfileKey: (ApiProfile) -> String = { "Configured" },
    onSaveApiKey: (AiProviderType, String) -> Unit = { _, _ -> },
    onRemoveApiKey: (AiProviderType) -> Unit = {},
    onTestAndSaveMainKey: (String, String, (Result<String>) -> Unit) -> Unit = { _, _, _ -> },
    onTestAndAddGeminiProfile: (String, String, String, (Result<ApiProfile>) -> Unit) -> Unit = { _, _, _, _ -> },
    onTestAndUpdateBackupProfile: (ApiProfile, String, String?, (Result<ApiProfile>) -> Unit) -> Unit = { _, _, _, _ -> },
    onSaveProfile: (ApiProfile, String?) -> Unit = { _, _ -> },
    onDeleteProfile: (String) -> Unit = {},
    onTestProfile: (ApiProfile, (Result<String>) -> Unit) -> Unit = { _, _ -> },
    onResetUsage: () -> Unit = {},
    onFullAiModeChange: (Boolean) -> Unit = {},
    onTranscriptionModeChange: (TranscriptionMode) -> Unit,
    onMicInputModeChange: (MicInputMode) -> Unit = {},
    onAutoTitleChange: (Boolean) -> Unit,
    onAutoTranscribeChange: (Boolean) -> Unit,
    onFormatChange: (GeminiTranscriptionFormat) -> Unit,
    onReminderDetectionChange: (Boolean) -> Unit,
    onReminderSchedulingChange: (Boolean) -> Unit,
    onDownloadWhisperModel: () -> Unit = {},
    onSelectStorageFolder: () -> Unit = {},
    onResetStorageFolder: () -> Unit = {},
    onDeleteAllNotes: () -> Unit = {},
    onDismiss: () -> Unit
) {
    var isAdvancedExpanded by remember { mutableStateOf(false) }
    var showConfirmDeleteAll by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.96f)
                .widthIn(max = 560.dp)
                .clip(RoundedCornerShape(24.dp))
                .testTag("settings_dialog"),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Settings",
                            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Voice Notebook & Recording Preferences",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("close_settings_button")
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Close Settings")
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(14.dp))

                // ==========================================
                // SECTION 1: FULL AI MODE (Master Toggle)
                // ==========================================
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("full_ai_mode_card"),
                    colors = CardDefaults.cardColors(
                        containerColor = if (settings.fullAiMode) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                        }
                    ),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (settings.fullAiMode) Icons.Default.CloudDone else Icons.Default.CloudOff,
                                contentDescription = null,
                                tint = if (settings.fullAiMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                modifier = Modifier.size(28.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Full AI Mode",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = if (settings.fullAiMode) "Cloud AI enabled across configured tasks" else "Offline-first; automatic cloud requests paused",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = settings.fullAiMode,
                                onCheckedChange = onFullAiModeChange,
                                modifier = Modifier.testTag("full_ai_mode_switch")
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f)
                        ) {
                            Text(
                                text = "• Local Mode (Offline): Core audio recording, storage, and playback remain 100% on device. Speech recognition uses local Whisper (if downloaded).\n" +
                                       "• Full AI Mode: Uses Google Gemini AI automatically for transcription, smart reminders, and formatting (with automatic backup key failover).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(16.dp))

                // ==========================================
                // SECTION 2: RECORDING INPUT MODE
                // ==========================================
                Text(
                    text = "RECORDING INPUT MODE",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Choose between traditional tap-to-record or WhatsApp-style push-to-talk.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp, bottom = 8.dp)
                )

                MicInputMode.values().forEach { mode ->
                    val isSelected = settings.micInputMode == mode
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onMicInputModeChange(mode) }
                            .testTag("mic_input_mode_${mode.id}"),
                        colors = CardDefaults.cardColors(
                            containerColor = if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                            }
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = isSelected,
                                onClick = { onMicInputModeChange(mode) }
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = mode.title,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = mode.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(16.dp))

                // ==========================================
                // SECTION 3: AUTOMATIC TRANSCRIPTION MODES
                // ==========================================
                SettingSwitchRow(
                    icon = Icons.Default.Subtitles,
                    title = "Automatic Transcription",
                    subtitle = "Transcribe recordings automatically when recording stops.",
                    checked = settings.autoTranscription,
                    onCheckedChange = onAutoTranscribeChange,
                    testTag = "setting_switch_auto_transcribe"
                )

                if (settings.autoTranscription) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "AUTOMATIC TRANSCRIPTION MODE",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary
                    )

                    TranscriptionMode.values().forEach { mode ->
                        val isSelected = settings.transcriptionMode == mode
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onTranscriptionModeChange(mode) }
                                .testTag("transcription_mode_${mode.id}"),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isSelected) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                }
                            ),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = { onTranscriptionModeChange(mode) }
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = mode.title,
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = mode.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    if (!isWhisperModelAvailable) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(
                            onClick = onDownloadWhisperModel,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("download_model_settings_button")
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Download Whisper Model (39 MB)")
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "DEFAULT TRANSCRIPTION FORMAT",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary
                    )

                    GeminiTranscriptionFormat.values().forEach { format ->
                        val isSelected = settings.defaultTranscriptionFormat == format
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onFormatChange(format) }
                                .testTag("format_option_${format.id}"),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isSelected) {
                                    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f)
                                }
                            ),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = { onFormatChange(format) }
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = format.displayName,
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = format.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(16.dp))

                // ==========================================
                // SECTION 3: SMART AUTOMATION
                // ==========================================
                Text(
                    text = "SMART AUTOMATION",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(8.dp))

                SettingSwitchRow(
                    icon = Icons.Default.Title,
                    title = "Automatic Title Generation",
                    subtitle = "Derives a contextual title from the transcript instead of a generic timestamp.",
                    checked = settings.autoTitleGeneration,
                    onCheckedChange = onAutoTitleChange,
                    testTag = "setting_switch_auto_title"
                )

                Spacer(modifier = Modifier.height(12.dp))

                SettingSwitchRow(
                    icon = Icons.Default.FormatQuote,
                    title = "Automatic Reminder Detection",
                    subtitle = "Identifies reminder requests in English, Bangla, and Banglish.",
                    checked = settings.autoReminderDetection,
                    onCheckedChange = onReminderDetectionChange,
                    testTag = "setting_switch_reminder_detection"
                )

                Spacer(modifier = Modifier.height(12.dp))

                SettingSwitchRow(
                    icon = Icons.Default.Alarm,
                    title = "Automatic Reminder Scheduling",
                    subtitle = "Schedules an alarm automatically when a valid explicit future time is detected.",
                    checked = settings.autoReminderScheduling,
                    onCheckedChange = onReminderSchedulingChange,
                    enabled = settings.autoReminderDetection,
                    testTag = "setting_switch_reminder_scheduling"
                )

                Spacer(modifier = Modifier.height(18.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(16.dp))

                // ==========================================
                // SECTION 4: MEMORY MANAGEMENT
                // ==========================================
                Text(
                    text = "MEMORY MANAGEMENT",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Choose where voice recordings are stored or clear all saved voice notes at once.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp, bottom = 10.dp)
                )

                OutlinedCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("memory_management_card"),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        // Storage usage overview
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Storage,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Voice Notes Storage",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "$totalNotesCount ${if (totalNotesCount == 1) "note" else "notes"} • ${AudioFileManager.formatFileSize(totalStorageBytes)} used",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.testTag("memory_usage_summary_text")
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                        HorizontalDivider()
                        Spacer(modifier = Modifier.height(12.dp))

                        // Storage folder selection
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.FolderOpen,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Storage Folder",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = settings.customStorageFolderName ?: "Default App Storage (Internal)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.testTag("selected_storage_folder_text")
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onSelectStorageFolder,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("choose_storage_folder_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.FolderOpen,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Select Folder")
                            }

                            if (!settings.customStorageFolderUri.isNullOrBlank()) {
                                OutlinedButton(
                                    onClick = onResetStorageFolder,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.testTag("reset_storage_folder_button")
                                ) {
                                    Text("Use Default")
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                        HorizontalDivider()
                        Spacer(modifier = Modifier.height(12.dp))

                        // Delete All Voice Notes button
                        Button(
                            onClick = { showConfirmDeleteAll = true },
                            enabled = totalNotesCount > 0,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                                disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                            ),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("delete_all_notes_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteForever,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (totalNotesCount > 0) {
                                    "Delete All Voice Notes ($totalNotesCount)"
                                } else {
                                    "No Voice Notes to Delete"
                                }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(16.dp))

                // ==========================================
                // SECTION 5: GEMINI AI & BACKUP KEYS
                // ==========================================
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { isAdvancedExpanded = !isAdvancedExpanded }
                        .testTag("toggle_advanced_settings_button"),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isAdvancedExpanded) {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f)
                        }
                    ),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Tune,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                val activeProfile = activeProfileId?.let { id ->
                                    settings.apiProfiles.find { it.id == id }
                                }
                                val activeKeyPreview = activeProfile?.let {
                                    extractKeyPreview(getMaskedProfileKey(it))
                                }?.takeIf { it != "Not Configured" }
                                Text(
                                    text = "Gemini AI & Backup Keys",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = when {
                                        isAdvancedExpanded -> "Tap to collapse Gemini AI & backup key settings"
                                        activeProfile != null && activeKeyPreview != null ->
                                            "In use: ${activeProfile.name} ($activeKeyPreview)"
                                        else -> "Main Gemini key & verified backup keys"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (!isAdvancedExpanded && activeProfile != null && activeKeyPreview != null) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                            IconButton(
                                onClick = { isAdvancedExpanded = !isAdvancedExpanded }
                            ) {
                                Icon(
                                    imageVector = if (isAdvancedExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = if (isAdvancedExpanded) "Collapse" else "Expand",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        AnimatedVisibility(visible = isAdvancedExpanded) {
                            Column(modifier = Modifier.padding(top = 12.dp)) {
                                HorizontalDivider()
                                Spacer(modifier = Modifier.height(14.dp))

                                // Main Gemini API + Verified Backup Gemini APIs
                                ApiProfilesSection(
                                    profiles = settings.apiProfiles,
                                    profileQuotaStatuses = profileQuotaStatuses,
                                    activeProfileId = activeProfileId,
                                    lastUsedProfileId = lastUsedProfileId,
                                    lastUsedTaskLabel = lastUsedTaskLabel,
                                    lastUsedTimestampMs = lastUsedTimestampMs,
                                    getMaskedKey = getMaskedProfileKey,
                                    onTestAndSaveMainKey = onTestAndSaveMainKey,
                                    onResetMainKeyToDefault = { onRemoveApiKey(AiProviderType.GEMINI) },
                                    onTestAndAddGeminiProfile = onTestAndAddGeminiProfile,
                                    onTestAndUpdateBackupProfile = onTestAndUpdateBackupProfile,
                                    onSaveProfile = onSaveProfile,
                                    onDeleteProfile = onDeleteProfile,
                                    onTestProfile = onTestProfile
                                )

                                Spacer(modifier = Modifier.height(16.dp))
                                HorizontalDivider()
                                Spacer(modifier = Modifier.height(14.dp))

                                Text(
                                    text = "AI USAGE SUMMARY",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.secondary
                                )
                                Spacer(modifier = Modifier.height(6.dp))

                                UsageSummaryCard(
                                    usageRecords = usageRecords,
                                    onResetUsage = onResetUsage
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))
            }
        }
    }

    if (showConfirmDeleteAll) {
        AlertDialog(
            onDismissRequest = { showConfirmDeleteAll = false },
            modifier = Modifier.testTag("confirm_delete_all_dialog"),
            icon = {
                Icon(
                    imageVector = Icons.Default.DeleteForever,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = { Text("Delete All Voice Notes?") },
            text = {
                Text(
                    "Are you sure you want to permanently delete all $totalNotesCount voice notes and their audio files? " +
                    "Any scheduled reminders will also be cancelled. This action cannot be undone."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showConfirmDeleteAll = false
                        onDeleteAllNotes()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier.testTag("confirm_delete_all_button")
                ) {
                    Text("Delete All")
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showConfirmDeleteAll = false },
                    modifier = Modifier.testTag("cancel_delete_all_button")
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}


/**
 * Compact usage tracker summary table and reset action.
 */
@Composable
private fun UsageSummaryCard(
    usageRecords: List<AiUsageRecord>,
    onResetUsage: () -> Unit
) {
    OutlinedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("usage_summary_card"),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            if (usageRecords.isEmpty()) {
                Text(
                    text = "No AI requests recorded yet. Requests made by this app will appear here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                usageRecords.forEach { record ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(
                                    text = "${record.task.displayName} • ${record.provider.displayName}",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Success: ${record.successCount} | Failed: ${record.failureCount} | Quota blocked: ${record.quotaBlockedCount}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (record.totalTokens > 0) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                                ) {
                                    Text(
                                        text = "${record.totalTokens} tokens",
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Local counts may differ from provider billing.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = onResetUsage,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.testTag("reset_usage_button")
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Reset")
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
            modifier = Modifier.size(24.dp)
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.outline
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            modifier = Modifier.testTag(testTag)
        )
    }
}
