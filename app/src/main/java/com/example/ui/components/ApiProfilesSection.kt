package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Key
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ai.model.AiProviderType
import com.example.ai.model.ApiProfile
import com.example.ai.model.ProfileQuotaStatus
import com.example.ai.provider.DEFAULT_GEMINI_MODEL
import com.example.ai.provider.isGeminiQuotaExceeded
import com.example.ai.provider.isGeminiServerBusy
import com.example.data.NotebookPreferences

/**
 * Simple Google Gemini API management:
 * 1. One working Main Gemini API (built-in default or user's primary key) using the latest Gemini model.
 * 2. Unlimited Backup/External Gemini APIs — every added or updated key is tested live first and
 *    only saved if it connects successfully; listed keys automatically take over when quota/errors hit.
 */
@Composable
fun ApiProfilesSection(
    profiles: List<ApiProfile>,
    profileQuotaStatuses: List<ProfileQuotaStatus> = emptyList(),
    getMaskedKey: (ApiProfile) -> String,
    onTestAndSaveMainKey: (String, String, (Result<String>) -> Unit) -> Unit,
    onResetMainKeyToDefault: () -> Unit,
    onTestAndAddGeminiProfile: (String, String, String, (Result<ApiProfile>) -> Unit) -> Unit,
    onTestAndUpdateBackupProfile: (ApiProfile, String, String?, (Result<ApiProfile>) -> Unit) -> Unit,
    onSaveProfile: (ApiProfile, String?) -> Unit,
    onDeleteProfile: (String) -> Unit,
    onTestProfile: (ApiProfile, (Result<String>) -> Unit) -> Unit
) {
    val mainProfile = profiles.find { it.id == NotebookPreferences.MAIN_GEMINI_PROFILE_ID }
        ?: ApiProfile(
            id = NotebookPreferences.MAIN_GEMINI_PROFILE_ID,
            name = "Main Gemini API",
            provider = AiProviderType.GEMINI,
            model = DEFAULT_GEMINI_MODEL
        )
    val backupProfiles = profiles.filter { it.id != NotebookPreferences.MAIN_GEMINI_PROFILE_ID }
    val statusById = remember(profileQuotaStatuses) { profileQuotaStatuses.associateBy { it.profileId } }

    var isAddingBackup by remember { mutableStateOf(false) }
    var backupListNotice by remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    Column(modifier = Modifier.fillMaxWidth()) {
        // 1. MAIN GEMINI API CARD
        MainGeminiApiCard(
            profile = mainProfile,
            quotaStatus = statusById[mainProfile.id],
            maskedKey = getMaskedKey(mainProfile),
            onTest = { onResult -> onTestProfile(mainProfile, onResult) },
            onTestAndSaveKey = { key, onResult ->
                onTestAndSaveMainKey(key, DEFAULT_GEMINI_MODEL, onResult)
            },
            onResetToDefault = onResetMainKeyToDefault
        )

        Spacer(modifier = Modifier.height(14.dp))

        // 2. BACKUP / EXTERNAL GEMINI APIs HEADER
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = "BACKUP GEMINI APIs",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Add extra Gemini keys. Valid keys (even if currently at 429 quota limit) are saved and used automatically once quota renews.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Button(
                onClick = {
                    isAddingBackup = !isAddingBackup
                    if (isAddingBackup) backupListNotice = null
                },
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.testTag("add_profile_button")
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(if (isAddingBackup) "Close" else "Add Gemini API", style = MaterialTheme.typography.labelMedium)
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        backupListNotice?.let { (noticeText, isWarning) ->
            ConnectionStatusBanner(
                message = noticeText,
                isSuccess = !isWarning,
                isWarning = isWarning
            )
            Spacer(modifier = Modifier.height(8.dp))
        }

        // Add New Gemini API (Test & Verify Gate)
        AnimatedVisibility(visible = isAddingBackup) {
            AddVerifiedGeminiApiCard(
                onTestAndAdd = { name, key, onResult ->
                    onTestAndAddGeminiProfile(name, key, DEFAULT_GEMINI_MODEL) { result ->
                        result.onSuccess { added ->
                            isAddingBackup = false
                            backupListNotice = "Saved '${added.name}' to Backup Gemini APIs. It will be used automatically when available." to false
                        }
                        onResult(result)
                    }
                },
                onCancel = { isAddingBackup = false }
            )
        }

        if (backupProfiles.isEmpty() && !isAddingBackup) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "No backup Gemini APIs added yet. Tap \"Add Gemini API\" to verify and add extra keys for automatic failover.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp)
                )
            }
        } else {
            backupProfiles.forEach { profile ->
                BackupGeminiApiCard(
                    profile = profile,
                    quotaStatus = statusById[profile.id],
                    maskedKey = getMaskedKey(profile),
                    onToggleEnabled = { enabled ->
                        onSaveProfile(profile.copy(isEnabled = enabled), null)
                    },
                    onUpdateBackup = onTestAndUpdateBackupProfile,
                    onDelete = { onDeleteProfile(profile.id) },
                    onTest = onTestProfile
                )
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun MainGeminiApiCard(
    profile: ApiProfile,
    quotaStatus: ProfileQuotaStatus?,
    maskedKey: String,
    onTest: ((Result<String>) -> Unit) -> Unit,
    onTestAndSaveKey: (String, (Result<String>) -> Unit) -> Unit,
    onResetToDefault: () -> Unit
) {
    val isReady = maskedKey != "Not Configured"
    val isQuotaRenewing = isReady && quotaStatus?.isQuotaExhausted == true
    var isTesting by remember { mutableStateOf(false) }
    var testResultText by remember { mutableStateOf<String?>(null) }
    var testIsSuccess by remember { mutableStateOf(false) }
    var testIsWarning by remember { mutableStateOf(false) }
    var isEditingKey by remember { mutableStateOf(false) }
    var keyInput by remember { mutableStateOf("") }
    var isSavingKey by remember { mutableStateOf(false) }

    OutlinedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("main_gemini_api_card"),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "Main Gemini API",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (isReady) "$DEFAULT_GEMINI_MODEL • $maskedKey" else "$DEFAULT_GEMINI_MODEL • No key set yet",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = when {
                        !isReady -> Color(0xFFFFEBEE)
                        isQuotaRenewing -> Color(0xFFFFF8E1)
                        else -> Color(0xFFE8F5E9)
                    }
                ) {
                    Text(
                        text = when {
                            !isReady -> "Key Needed"
                            isQuotaRenewing -> "Quota 429 • Renewing"
                            else -> "Default • Ready"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = when {
                            !isReady -> Color(0xFFC62828)
                            isQuotaRenewing -> Color(0xFFE65100)
                            else -> Color(0xFF2E7D32)
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        isTesting = true
                        testResultText = null
                        onTest { res ->
                            isTesting = false
                            val err = res.exceptionOrNull()
                            val is429 = res.isFailure && isGeminiQuotaExceeded(err)
                            val is503 = res.isFailure && isGeminiServerBusy(err)
                            testIsSuccess = res.isSuccess
                            testIsWarning = is429 || is503
                            testResultText = res.fold(
                                onSuccess = { it },
                                onFailure = {
                                    when {
                                        is429 -> "Key is valid, currently at quota limit (429). Ready automatically once quota renews."
                                        is503 -> "Key is valid, but Gemini servers are temporarily experiencing high demand (503). Retry shortly."
                                        else -> it.message ?: "Connection failed"
                                    }
                                }
                            )
                        }
                    },
                    enabled = !isTesting && !isSavingKey,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("test_profile_button_${profile.id}")
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Text("Test Connection", style = MaterialTheme.typography.labelMedium)
                }

                OutlinedButton(
                    onClick = {
                        isEditingKey = !isEditingKey
                        keyInput = ""
                        testResultText = null
                    },
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.testTag("edit_main_key_button")
                ) {
                    Icon(Icons.Default.Key, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (isEditingKey) "Cancel" else "Change Key", style = MaterialTheme.typography.labelMedium)
                }
            }

            AnimatedVisibility(visible = isEditingKey) {
                Column(modifier = Modifier.padding(top = 10.dp)) {
                    HorizontalDivider()
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = keyInput,
                        onValueChange = { keyInput = it },
                        label = { Text("Paste Main Gemini API Key") },
                        placeholder = { Text("AQ.Ab8... or AIza...") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("main_gemini_key_input")
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (maskedKey.startsWith("Profile Key:") || maskedKey.startsWith("Custom:")) {
                            OutlinedButton(
                                onClick = {
                                    onResetToDefault()
                                    isEditingKey = false
                                    testResultText = null
                                },
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.testTag("reset_main_key_button")
                            ) {
                                Text("Use Built-in")
                            }
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        Button(
                            onClick = {
                                isSavingKey = true
                                testResultText = null
                                onTestAndSaveKey(keyInput) { res ->
                                    isSavingKey = false
                                    val okMsg = res.getOrNull().orEmpty()
                                    testIsSuccess = res.isSuccess && !okMsg.contains("429")
                                    testIsWarning = res.isSuccess && okMsg.contains("429")
                                    testResultText = res.fold(
                                        onSuccess = {
                                            isEditingKey = false
                                            keyInput = ""
                                            it
                                        },
                                        onFailure = { it.message ?: "Connection failed. Key not saved." }
                                    )
                                }
                            },
                            enabled = keyInput.isNotBlank() && !isSavingKey,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.testTag("save_main_key_button")
                        ) {
                            if (isSavingKey) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Testing...")
                            } else {
                                Text("Test & Save")
                            }
                        }
                    }
                }
            }

            testResultText?.let { msg ->
                Spacer(modifier = Modifier.height(8.dp))
                ConnectionStatusBanner(message = msg, isSuccess = testIsSuccess, isWarning = testIsWarning)
            }
        }
    }
}

@Composable
private fun AddVerifiedGeminiApiCard(
    onTestAndAdd: (String, String, (Result<ApiProfile>) -> Unit) -> Unit,
    onCancel: () -> Unit
) {
    var nameInput by remember { mutableStateOf("") }
    var apiKeyInput by remember { mutableStateOf("") }
    var isTesting by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .testTag("profile_editor_card"),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = "Add Backup Gemini API",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "We verify the key with $DEFAULT_GEMINI_MODEL first. Invalid keys are rejected; valid keys (even if at 429 quota limit) are saved for when quota renews.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(10.dp))

            OutlinedTextField(
                value = apiKeyInput,
                onValueChange = {
                    apiKeyInput = it
                    errorMessage = null
                },
                label = { Text("Gemini API Key") },
                placeholder = { Text("Paste your AQ... or AIza... key") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("profile_key_input")
            )

            Spacer(modifier = Modifier.height(8.dp))

            OutlinedTextField(
                value = nameInput,
                onValueChange = { nameInput = it },
                label = { Text("Nickname (Optional)") },
                placeholder = { Text("e.g. Personal Key 2, Work Account") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("profile_name_input")
            )

            errorMessage?.let { err ->
                Spacer(modifier = Modifier.height(8.dp))
                ConnectionStatusBanner(message = err, isSuccess = false)
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    enabled = !isTesting,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text("Cancel")
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = {
                        isTesting = true
                        errorMessage = null
                        onTestAndAdd(nameInput, apiKeyInput) { res ->
                            isTesting = false
                            if (res.isFailure) {
                                errorMessage = res.exceptionOrNull()?.message
                                    ?: "Could not connect with this Gemini API key. Not added."
                            }
                        }
                    },
                    enabled = apiKeyInput.isNotBlank() && !isTesting,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.testTag("save_profile_button")
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Testing...")
                    } else {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Test & Add API")
                    }
                }
            }
        }
    }
}

@Composable
private fun BackupGeminiApiCard(
    profile: ApiProfile,
    quotaStatus: ProfileQuotaStatus?,
    maskedKey: String,
    onToggleEnabled: (Boolean) -> Unit,
    onUpdateBackup: (ApiProfile, String, String?, (Result<ApiProfile>) -> Unit) -> Unit,
    onDelete: () -> Unit,
    onTest: (ApiProfile, (Result<String>) -> Unit) -> Unit
) {
    val isQuotaRenewing = profile.isEnabled && quotaStatus?.isQuotaExhausted == true
    var isTesting by remember { mutableStateOf(false) }
    var testResultText by remember { mutableStateOf<String?>(null) }
    var testIsSuccess by remember { mutableStateOf(false) }
    var testIsWarning by remember { mutableStateOf(false) }

    var isEditing by remember { mutableStateOf(false) }
    var editNameInput by remember(profile.id, profile.name) { mutableStateOf(profile.name) }
    var editKeyInput by remember { mutableStateOf("") }
    var isSavingEdit by remember { mutableStateOf(false) }
    var editErrorText by remember { mutableStateOf<String?>(null) }

    OutlinedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("profile_card_${profile.id}"),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = profile.name,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = if (profile.isEnabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = when {
                                !profile.isEnabled -> MaterialTheme.colorScheme.surfaceVariant
                                isQuotaRenewing -> Color(0xFFFFF8E1)
                                else -> Color(0xFFE8F5E9)
                            }
                        ) {
                            Text(
                                text = when {
                                    !profile.isEnabled -> "Paused"
                                    isQuotaRenewing -> "Quota 429 • Renewing"
                                    else -> "Backup • Ready"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = when {
                                    !profile.isEnabled -> MaterialTheme.colorScheme.onSurfaceVariant
                                    isQuotaRenewing -> Color(0xFFE65100)
                                    else -> Color(0xFF2E7D32)
                                },
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = "$DEFAULT_GEMINI_MODEL • $maskedKey",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Switch(
                    checked = profile.isEnabled,
                    onCheckedChange = onToggleEnabled,
                    modifier = Modifier.testTag("toggle_profile_${profile.id}")
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = {
                            isTesting = true
                            testResultText = null
                            onTest(profile) { result ->
                                isTesting = false
                                val err = result.exceptionOrNull()
                                val is429 = result.isFailure && isGeminiQuotaExceeded(err)
                                val is503 = result.isFailure && isGeminiServerBusy(err)
                                testIsSuccess = result.isSuccess
                                testIsWarning = is429 || is503
                                testResultText = result.fold(
                                    onSuccess = { it },
                                    onFailure = {
                                        when {
                                            is429 -> "Key is valid, currently at quota limit (429). Ready automatically once quota renews."
                                            is503 -> "Key is valid, but Gemini servers are temporarily experiencing high demand (503). Retry shortly."
                                            else -> it.message ?: "Connection failed"
                                        }
                                    }
                                )
                            }
                        },
                        enabled = !isTesting && !isSavingEdit && profile.isEnabled,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.testTag("test_profile_button_${profile.id}")
                    ) {
                        if (isTesting) {
                            CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(4.dp))
                        }
                        Text("Test", style = MaterialTheme.typography.labelSmall)
                    }

                    OutlinedButton(
                        onClick = {
                            isEditing = !isEditing
                            editNameInput = profile.name
                            editKeyInput = ""
                            editErrorText = null
                        },
                        enabled = !isTesting && !isSavingEdit,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.testTag("edit_profile_button_${profile.id}")
                    ) {
                        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(if (isEditing) "Cancel" else "Edit", style = MaterialTheme.typography.labelSmall)
                    }
                }

                IconButton(
                    onClick = onDelete,
                    enabled = !isSavingEdit,
                    modifier = Modifier.testTag("delete_profile_button_${profile.id}")
                ) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "Remove Backup Gemini API",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            AnimatedVisibility(visible = isEditing) {
                Column(modifier = Modifier.padding(top = 10.dp)) {
                    HorizontalDivider()
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = editNameInput,
                        onValueChange = { editNameInput = it },
                        label = { Text("Nickname") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("edit_profile_name_input_${profile.id}")
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = editKeyInput,
                        onValueChange = {
                            editKeyInput = it
                            editErrorText = null
                        },
                        label = { Text("New Gemini API Key") },
                        placeholder = { Text("Paste new AQ... or AIza... key (or leave blank)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("edit_profile_key_input_${profile.id}")
                    )

                    editErrorText?.let { err ->
                        Spacer(modifier = Modifier.height(8.dp))
                        ConnectionStatusBanner(message = err, isSuccess = false)
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        OutlinedButton(
                            onClick = {
                                isEditing = false
                                editKeyInput = ""
                                editErrorText = null
                            },
                            enabled = !isSavingEdit,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Cancel")
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = {
                                isSavingEdit = true
                                editErrorText = null
                                val keyArg = editKeyInput.trim().ifBlank { null }
                                onUpdateBackup(profile, editNameInput, keyArg) { res ->
                                    isSavingEdit = false
                                    if (res.isSuccess) {
                                        isEditing = false
                                        editKeyInput = ""
                                        if (keyArg != null) {
                                            val updatedProfile = res.getOrNull()
                                            testIsSuccess = true
                                            testIsWarning = false
                                            testResultText = "Key verified & saved for ${updatedProfile?.name ?: profile.name}."
                                        }
                                    } else {
                                        editErrorText = res.exceptionOrNull()?.message
                                            ?: "Connection test failed. Key was not updated."
                                    }
                                }
                            },
                            enabled = !isSavingEdit && (editNameInput.isNotBlank() || editKeyInput.isNotBlank()),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.testTag("save_edit_profile_button_${profile.id}")
                        ) {
                            if (isSavingEdit) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Testing...")
                            } else {
                                Text(if (editKeyInput.isNotBlank()) "Test & Save" else "Save")
                            }
                        }
                    }
                }
            }

            testResultText?.let { msg ->
                Spacer(modifier = Modifier.height(6.dp))
                ConnectionStatusBanner(message = msg, isSuccess = testIsSuccess, isWarning = testIsWarning)
            }
        }
    }
}

@Composable
internal fun ConnectionStatusBanner(
    message: String,
    isSuccess: Boolean,
    isWarning: Boolean = false
) {
    val bgColor = when {
        isWarning -> Color(0xFFFFF8E1)
        isSuccess -> Color(0xFFE8F5E9)
        else -> Color(0xFFFFEBEE)
    }
    val fgColor = when {
        isWarning -> Color(0xFFE65100)
        isSuccess -> Color(0xFF2E7D32)
        else -> Color(0xFFC62828)
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = bgColor,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = fgColor,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}
