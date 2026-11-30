package com.example.data

import android.content.Context
import android.content.SharedPreferences
import com.example.ai.model.AiProviderType
import com.example.ai.model.AiTask
import com.example.ai.model.ApiProfile
import com.example.ai.model.ProfileQuotaConfig
import com.example.ai.model.QuotaResetPeriod
import com.example.ai.model.QuotaUnit
import com.example.ai.model.TaskAiConfig
import com.example.transcription.GeminiTranscriptionFormat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Supported automatic transcription modes for AI Voice Notebook.
 */
enum class TranscriptionMode(val id: String, val title: String, val description: String) {
    AUTO_SELECT(
        "auto_select",
        "Auto-select",
        "Uses Gemini cloud AI when enabled, with local Whisper as offline backup."
    ),
    LOCAL_ONLY(
        "local_only",
        "Local AI only",
        "Strictly offline on-device transcription with Whisper. Never sends audio to the cloud."
    ),
    CLOUD_ONLY(
        "cloud_only",
        "Cloud AI only",
        "Transcribes directly with Google Gemini cloud AI for advanced multilingual accuracy."
    )
}

/**
 * Operating mode for voice note recording: Traditional (tap to start/stop) or
 * Push to Talk (hold to record with start/stop sounds, release to save).
 */
enum class MicInputMode(val id: String, val title: String, val description: String) {
    TRADITIONAL(
        "traditional",
        "Traditional (Tap to Record)",
        "Tap the mic button to start recording, and tap stop when you are done."
    ),
    PUSH_TO_TALK(
        "push_to_talk",
        "Push to Talk (WhatsApp style)",
        "Hold the mic button to record with start/stop sounds, release to save."
    )
}

/**
 * Data holder for persistent user settings in AI Voice Notebook.
 */
data class NotebookSettings(
    val autoTitleGeneration: Boolean = true,
    val autoTranscription: Boolean = true,
    val transcriptionMode: TranscriptionMode = TranscriptionMode.AUTO_SELECT,
    val autoGeminiFallback: Boolean = false,
    val cloudAiEnabled: Boolean = true,
    val defaultTranscriptionFormat: GeminiTranscriptionFormat = GeminiTranscriptionFormat.AUTO,
    val autoReminderDetection: Boolean = true,
    val autoReminderScheduling: Boolean = true,
    val fullAiMode: Boolean = true,
    val apiProfiles: List<ApiProfile> = emptyList(),
    val transcriptionAiConfig: TaskAiConfig = TaskAiConfig(task = AiTask.TRANSCRIPTION),
    val reminderAiConfig: TaskAiConfig = TaskAiConfig(task = AiTask.REMINDER_INTERPRETATION),
    val formattingAiConfig: TaskAiConfig = TaskAiConfig(task = AiTask.TRANSCRIPT_FORMATTING),
    val micInputMode: MicInputMode = MicInputMode.TRADITIONAL,
    val customStorageFolderUri: String? = null,
    val customStorageFolderName: String? = null
)

/**
 * Persistent manager for user preferences, backed by Android SharedPreferences.
 * Provides synchronous atomic updates and reactive StateFlow observation.
 */
class NotebookPreferences(context: Context) {

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<NotebookSettings> = _settings.asStateFlow()

    private fun loadSettings(): NotebookSettings {
        val formatId = prefs.getString(KEY_DEFAULT_FORMAT, GeminiTranscriptionFormat.AUTO.id)
            ?: GeminiTranscriptionFormat.AUTO.id
        val format = GeminiTranscriptionFormat.values().find { it.id == formatId }
            ?: GeminiTranscriptionFormat.AUTO

        val savedModeId = prefs.getString(KEY_TRANSCRIPTION_MODE, null)
        val mode = if (savedModeId != null) {
            TranscriptionMode.values().find { it.id == savedModeId } ?: TranscriptionMode.AUTO_SELECT
        } else {
            TranscriptionMode.AUTO_SELECT
        }

        val autoScheduling = if (prefs.contains(KEY_AUTO_REMINDER_SCHEDULING)) {
            prefs.getBoolean(KEY_AUTO_REMINDER_SCHEDULING, true)
        } else {
            true
        }

        val fullAi = prefs.getBoolean(KEY_FULL_AI_MODE, true)
        val profiles = getAllProfiles()

        val micModeId = prefs.getString(KEY_MIC_INPUT_MODE, MicInputMode.TRADITIONAL.id)
        val micMode = MicInputMode.values().find { it.id == micModeId } ?: MicInputMode.TRADITIONAL

        val storageFolderUri = prefs.getString(KEY_STORAGE_FOLDER_URI, null)
        val storageFolderName = prefs.getString(KEY_STORAGE_FOLDER_NAME, null)

        return NotebookSettings(
            autoTitleGeneration = prefs.getBoolean(KEY_AUTO_TITLE, true),
            autoTranscription = prefs.getBoolean(KEY_AUTO_TRANSCRIBE, true),
            transcriptionMode = mode,
            autoGeminiFallback = prefs.getBoolean(KEY_AUTO_FALLBACK, false),
            cloudAiEnabled = prefs.getBoolean(KEY_CLOUD_AI_ENABLED, true),
            defaultTranscriptionFormat = format,
            autoReminderDetection = prefs.getBoolean(KEY_AUTO_REMINDER_DETECTION, true),
            autoReminderScheduling = autoScheduling,
            fullAiMode = fullAi,
            apiProfiles = profiles,
            transcriptionAiConfig = loadTaskConfig(AiTask.TRANSCRIPTION, profiles),
            reminderAiConfig = loadTaskConfig(AiTask.REMINDER_INTERPRETATION, profiles),
            formattingAiConfig = loadTaskConfig(AiTask.TRANSCRIPT_FORMATTING, profiles),
            micInputMode = micMode,
            customStorageFolderUri = storageFolderUri,
            customStorageFolderName = storageFolderName
        )
    }

    fun getAllProfiles(): List<ApiProfile> {
        val jsonString = prefs.getString(KEY_API_PROFILES, null)
        if (jsonString.isNullOrBlank()) {
            val defaults = createDefaultProfiles()
            saveProfilesInternal(defaults)
            return defaults
        }
        return try {
            val array = JSONArray(jsonString)
            val list = mutableListOf<ApiProfile>()
            var migrated = false
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val rawProvider = obj.optString("provider", AiProviderType.GEMINI.id)
                val rawId = obj.optString("id", "")
                // Remove legacy OpenAI-compatible profiles during Gemini-only migration
                if (rawProvider == "openai_compatible" || rawId == "default_openai") {
                    migrated = true
                    continue
                }
                val rawEndpoint = obj.optString("customEndpoint", "")
                val rawModel = obj.optString("model", DEFAULT_GEMINI_MODEL)
                val rawName = obj.optString("name", "")
                val p = parseProfileJson(obj)
                if (p.model != rawModel || p.customEndpoint != rawEndpoint || p.name != rawName) {
                    migrated = true
                }
                list.add(p)
            }
            if (list.isEmpty()) {
                val defaults = createDefaultProfiles()
                saveProfilesInternal(defaults)
                defaults
            } else {
                // Ensure the Main Gemini API profile is always present at index 0
                if (list.none { it.id == MAIN_GEMINI_PROFILE_ID }) {
                    list.add(0, createDefaultProfiles().first())
                    migrated = true
                }
                if (migrated) {
                    saveProfilesInternal(list)
                }
                list
            }
        } catch (e: Exception) {
            val defaults = createDefaultProfiles()
            saveProfilesInternal(defaults)
            defaults
        }
    }

    fun getProfile(profileId: String): ApiProfile? {
        return getAllProfiles().find { it.id == profileId }
    }

    fun saveProfile(profile: ApiProfile) {
        val sanitizedProfile = profile.copy(
            provider = AiProviderType.GEMINI,
            model = if (isDeprecatedGeminiModel(profile.model)) DEFAULT_GEMINI_MODEL else profile.model.trim(),
            customEndpoint = sanitizeGeminiEndpoint(profile.customEndpoint)
        )
        val current = getAllProfiles().toMutableList()
        val index = current.indexOfFirst { it.id == sanitizedProfile.id }
        if (index >= 0) {
            current[index] = sanitizedProfile
        } else {
            current.add(sanitizedProfile)
        }
        saveProfilesInternal(current)
        _settings.value = _settings.value.copy(apiProfiles = current)
    }

    fun deleteProfile(profileId: String) {
        if (profileId == MAIN_GEMINI_PROFILE_ID) return
        val current = getAllProfiles().filter { it.id != profileId }
        saveProfilesInternal(current)
        _settings.value = _settings.value.copy(apiProfiles = current)

        // Reset any task that had this deleted profile selected back to Main Gemini API
        listOf(
            _settings.value.transcriptionAiConfig,
            _settings.value.reminderAiConfig,
            _settings.value.formattingAiConfig
        ).forEach { cfg ->
            if (cfg.preferredProfileId == profileId || cfg.fallbackProfileIds.contains(profileId)) {
                setTaskConfig(
                    cfg.copy(
                        preferredProfileId = if (cfg.preferredProfileId == profileId) MAIN_GEMINI_PROFILE_ID else cfg.preferredProfileId,
                        fallbackProfileIds = cfg.fallbackProfileIds.filter { it != profileId }
                    )
                )
            }
        }
    }

    private fun saveProfilesInternal(profiles: List<ApiProfile>) {
        val array = JSONArray()
        for (p in profiles) {
            val obj = JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("provider", AiProviderType.GEMINI.id)
                put("model", p.model)
                put("customEndpoint", p.customEndpoint)
                put("isEnabled", p.isEnabled)
                val quotaObj = JSONObject().apply {
                    put("hasManualLimit", p.quotaConfig.hasManualLimit)
                    put("limit", p.quotaConfig.limit)
                    put("unit", p.quotaConfig.unit.id)
                    put("resetPeriod", p.quotaConfig.resetPeriod.id)
                    put("periodStartTimestampMs", p.quotaConfig.periodStartTimestampMs)
                }
                put("quotaConfig", quotaObj)
            }
            array.put(obj)
        }
        prefs.edit().putString(KEY_API_PROFILES, array.toString()).apply()
    }

    private fun parseProfileJson(obj: JSONObject): ApiProfile {
        val id = obj.optString("id", java.util.UUID.randomUUID().toString())
        val rawName = obj.optString("name", "Gemini API")
        val name = if (id == MAIN_GEMINI_PROFILE_ID && rawName == "Google Gemini Primary") {
            "Main Gemini API"
        } else {
            rawName
        }
        val rawModel = obj.optString("model", DEFAULT_GEMINI_MODEL)
        val model = if (isDeprecatedGeminiModel(rawModel)) {
            DEFAULT_GEMINI_MODEL
        } else {
            rawModel.trim()
        }
        val rawEndpoint = obj.optString("customEndpoint", "")
        val customEndpoint = sanitizeGeminiEndpoint(rawEndpoint)
        val isEnabled = if (id == MAIN_GEMINI_PROFILE_ID) true else obj.optBoolean("isEnabled", true)

        val quotaObj = obj.optJSONObject("quotaConfig")
        val quotaConfig = if (quotaObj != null) {
            val unitId = quotaObj.optString("unit", QuotaUnit.REQUESTS.id)
            val unit = QuotaUnit.values().find { it.id == unitId } ?: QuotaUnit.REQUESTS
            val periodId = quotaObj.optString("resetPeriod", QuotaResetPeriod.DAILY.id)
            val period = QuotaResetPeriod.values().find { it.id == periodId } ?: QuotaResetPeriod.DAILY
            // Clear legacy hard-coded 1500 limit on default_gemini so real API quota governs failover
            val hasLimit = if (id == MAIN_GEMINI_PROFILE_ID) false else quotaObj.optBoolean("hasManualLimit", false)
            val limitVal = if (id == MAIN_GEMINI_PROFILE_ID) 0L else quotaObj.optLong("limit", 0L)
            ProfileQuotaConfig(
                hasManualLimit = hasLimit,
                limit = limitVal,
                unit = unit,
                resetPeriod = period,
                periodStartTimestampMs = quotaObj.optLong("periodStartTimestampMs", System.currentTimeMillis())
            )
        } else {
            ProfileQuotaConfig()
        }

        return ApiProfile(
            id = id,
            name = name,
            provider = AiProviderType.GEMINI,
            model = model,
            customEndpoint = customEndpoint,
            isEnabled = isEnabled,
            quotaConfig = quotaConfig
        )
    }

    private fun createDefaultProfiles(): List<ApiProfile> {
        return listOf(
            ApiProfile(
                id = MAIN_GEMINI_PROFILE_ID,
                name = "Main Gemini API",
                provider = AiProviderType.GEMINI,
                model = DEFAULT_GEMINI_MODEL,
                customEndpoint = "",
                isEnabled = true,
                quotaConfig = ProfileQuotaConfig(
                    hasManualLimit = false,
                    limit = 0L,
                    unit = QuotaUnit.REQUESTS,
                    resetPeriod = QuotaResetPeriod.DAILY
                )
            )
        )
    }

    private fun loadTaskConfig(task: AiTask, profiles: List<ApiProfile> = getAllProfiles()): TaskAiConfig {
        val prefix = "task_${task.id}"
        val enabled = true
        val rawProvider = prefs.getString("${prefix}_provider", AiProviderType.GEMINI.id) ?: AiProviderType.GEMINI.id
        val provider = AiProviderType.GEMINI

        val rawModel = prefs.getString("${prefix}_model", null)
        val model = if (rawModel.isNullOrBlank() || isDeprecatedGeminiModel(rawModel) || rawProvider != AiProviderType.GEMINI.id) {
            if (rawModel != DEFAULT_GEMINI_MODEL) {
                prefs.edit()
                    .putString("${prefix}_provider", AiProviderType.GEMINI.id)
                    .putString("${prefix}_model", DEFAULT_GEMINI_MODEL)
                    .apply()
            }
            DEFAULT_GEMINI_MODEL
        } else {
            rawModel.trim()
        }

        val rawEndpoint = prefs.getString("${prefix}_endpoint", "") ?: ""
        val endpoint = sanitizeGeminiEndpoint(rawEndpoint)
        if (endpoint != rawEndpoint) {
            prefs.edit().putString("${prefix}_endpoint", endpoint).apply()
        }

        val savedPreferredProfile = prefs.getString("${prefix}_preferred_profile", null)
        val preferredProfileId = if (savedPreferredProfile != null && profiles.any { it.id == savedPreferredProfile }) {
            savedPreferredProfile
        } else {
            val fallbackId = profiles.firstOrNull { it.id == MAIN_GEMINI_PROFILE_ID }?.id
                ?: profiles.firstOrNull()?.id
                ?: MAIN_GEMINI_PROFILE_ID
            if (savedPreferredProfile != null && savedPreferredProfile != fallbackId) {
                prefs.edit().putString("${prefix}_preferred_profile", fallbackId).apply()
            }
            fallbackId
        }

        val fallbacksStr = prefs.getString("${prefix}_fallback_profiles", "") ?: ""
        val validIds = profiles.map { it.id }.toSet()
        val fallbackProfileIds = if (fallbacksStr.isNotBlank()) {
            fallbacksStr.split(",").filter { it.isNotBlank() && validIds.contains(it) && it != preferredProfileId }
        } else {
            profiles.filter { it.id != preferredProfileId }.map { it.id }
        }

        return TaskAiConfig(
            task = task,
            enabled = enabled,
            provider = provider,
            model = model,
            customEndpoint = endpoint,
            preferredProfileId = preferredProfileId,
            fallbackProfileIds = fallbackProfileIds
        )
    }

    fun setTaskConfig(config: TaskAiConfig) {
        val cleanModel = if (isDeprecatedGeminiModel(config.model)) DEFAULT_GEMINI_MODEL else config.model.trim()
        val sanitizedConfig = config.copy(
            provider = AiProviderType.GEMINI,
            model = cleanModel,
            customEndpoint = sanitizeGeminiEndpoint(config.customEndpoint)
        )
        val prefix = "task_${sanitizedConfig.task.id}"
        prefs.edit()
            .putBoolean("${prefix}_enabled", sanitizedConfig.enabled)
            .putString("${prefix}_provider", AiProviderType.GEMINI.id)
            .putString("${prefix}_model", sanitizedConfig.model)
            .putString("${prefix}_endpoint", sanitizedConfig.customEndpoint)
            .putString("${prefix}_preferred_profile", sanitizedConfig.preferredProfileId ?: MAIN_GEMINI_PROFILE_ID)
            .putString("${prefix}_fallback_profiles", sanitizedConfig.fallbackProfileIds.joinToString(","))
            .apply()

        _settings.value = when (sanitizedConfig.task) {
            AiTask.TRANSCRIPTION -> _settings.value.copy(transcriptionAiConfig = sanitizedConfig)
            AiTask.REMINDER_INTERPRETATION -> _settings.value.copy(reminderAiConfig = sanitizedConfig)
            AiTask.TRANSCRIPT_FORMATTING -> _settings.value.copy(formattingAiConfig = sanitizedConfig)
        }
    }

    fun setFullAiMode(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_FULL_AI_MODE, enabled).apply()
        _settings.value = _settings.value.copy(fullAiMode = enabled)
    }

    fun setTranscriptionMode(mode: TranscriptionMode) {
        prefs.edit().putString(KEY_TRANSCRIPTION_MODE, mode.id).apply()
        _settings.value = _settings.value.copy(transcriptionMode = mode)
    }

    fun setAutoTitleGeneration(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_TITLE, enabled).apply()
        _settings.value = _settings.value.copy(autoTitleGeneration = enabled)
    }

    fun setAutoTranscription(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_TRANSCRIBE, enabled).apply()
        _settings.value = _settings.value.copy(autoTranscription = enabled)
    }

    fun setAutoGeminiFallback(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_FALLBACK, enabled).apply()
        _settings.value = _settings.value.copy(autoGeminiFallback = enabled)
    }

    fun setCloudAiEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_CLOUD_AI_ENABLED, enabled).apply()
        _settings.value = _settings.value.copy(cloudAiEnabled = enabled)
    }

    fun setDefaultTranscriptionFormat(format: GeminiTranscriptionFormat) {
        prefs.edit().putString(KEY_DEFAULT_FORMAT, format.id).apply()
        _settings.value = _settings.value.copy(defaultTranscriptionFormat = format)
    }

    fun setAutoReminderDetection(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_REMINDER_DETECTION, enabled).apply()
        _settings.value = _settings.value.copy(autoReminderDetection = enabled)
    }

    fun setAutoReminderScheduling(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_REMINDER_SCHEDULING, enabled).apply()
        _settings.value = _settings.value.copy(autoReminderScheduling = enabled)
    }

    fun setMicInputMode(mode: MicInputMode) {
        prefs.edit().putString(KEY_MIC_INPUT_MODE, mode.id).apply()
        _settings.value = _settings.value.copy(micInputMode = mode)
    }

    fun setStorageFolder(uri: String?, displayName: String?) {
        val editor = prefs.edit()
        if (uri.isNullOrBlank()) {
            editor.remove(KEY_STORAGE_FOLDER_URI)
            editor.remove(KEY_STORAGE_FOLDER_NAME)
            editor.apply()
            _settings.value = _settings.value.copy(
                customStorageFolderUri = null,
                customStorageFolderName = null
            )
        } else {
            val resolvedName = displayName?.takeIf { it.isNotBlank() } ?: uri
            editor.putString(KEY_STORAGE_FOLDER_URI, uri)
            editor.putString(KEY_STORAGE_FOLDER_NAME, resolvedName)
            editor.apply()
            _settings.value = _settings.value.copy(
                customStorageFolderUri = uri,
                customStorageFolderName = resolvedName
            )
        }
    }

    companion object {
        const val MAIN_GEMINI_PROFILE_ID = "default_gemini"
        private const val DEFAULT_GEMINI_MODEL = "gemini-3.5-flash-lite"

        private fun sanitizeGeminiEndpoint(endpoint: String): String {
            val trimmed = endpoint.trim()
            if (trimmed.isBlank()) return ""
            val lower = trimmed.lowercase(java.util.Locale.ROOT)
            val isLoopback = lower.startsWith("http://127.0.0.1") ||
                lower.startsWith("https://127.0.0.1") ||
                lower.startsWith("http://localhost") ||
                lower.startsWith("https://localhost") ||
                lower.startsWith("http://[::1]")
            val isGoogleApi = lower.contains("googleapis.com")
            return if (isLoopback || isGoogleApi) trimmed else ""
        }

        private fun isDeprecatedGeminiModel(model: String): Boolean {
            val trimmed = model.trim()
            return trimmed.isEmpty() ||
                trimmed.equals("gemini-3.8-flash", ignoreCase = true) ||
                trimmed.equals("gemini-3.7-flash", ignoreCase = true) ||
                trimmed.equals("gemini-3.6-flash", ignoreCase = true) ||
                trimmed.equals("gemini-3.5-flash", ignoreCase = true) ||
                trimmed.equals("gemini-2.5-flash", ignoreCase = true) ||
                trimmed.equals("gemini-2.5-flash-lite", ignoreCase = true) ||
                trimmed.equals("gemini-2.0-flash", ignoreCase = true) ||
                trimmed.equals("gemini-2.0-flash-lite", ignoreCase = true) ||
                trimmed.equals("gemini-1.5-flash", ignoreCase = true) ||
                trimmed.equals("gemini-1.5-pro", ignoreCase = true) ||
                trimmed.equals("whisper-1", ignoreCase = true) ||
                trimmed.startsWith("gpt-", ignoreCase = true)
        }

        private const val PREFS_NAME = "ai_voice_notebook_prefs"
        private const val KEY_TRANSCRIPTION_MODE = "pref_transcription_mode"
        private const val KEY_AUTO_TITLE = "pref_auto_title"
        private const val KEY_AUTO_TRANSCRIBE = "pref_auto_transcribe"
        private const val KEY_AUTO_FALLBACK = "pref_auto_fallback"
        private const val KEY_CLOUD_AI_ENABLED = "pref_cloud_ai_enabled"
        private const val KEY_DEFAULT_FORMAT = "pref_default_format"
        private const val KEY_AUTO_REMINDER_DETECTION = "pref_auto_reminder_detection"
        private const val KEY_AUTO_REMINDER_SCHEDULING = "pref_auto_reminder_scheduling"
        private const val KEY_FULL_AI_MODE = "pref_full_ai_mode"
        private const val KEY_API_PROFILES = "pref_api_profiles_json"
        private const val KEY_MIC_INPUT_MODE = "pref_mic_input_mode"
        private const val KEY_STORAGE_FOLDER_URI = "pref_storage_folder_uri"
        private const val KEY_STORAGE_FOLDER_NAME = "pref_storage_folder_name"
    }
}
