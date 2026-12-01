package com.example.ai

import android.content.Context
import android.util.Log
import com.example.ai.model.AiProviderType
import com.example.ai.model.AiTask
import com.example.ai.model.ApiProfile
import com.example.ai.model.TaskAiConfig
import com.example.ai.provider.DEFAULT_GEMINI_MODEL
import com.example.ai.provider.GeminiAiClient
import com.example.ai.provider.isGeminiQuotaExceeded
import com.example.ai.provider.isGeminiServerBusy
import com.example.ai.security.SecureKeyStorage
import com.example.ai.usage.AiUsageTracker
import com.example.reminder.DetectedReminder
import com.example.transcription.GeminiTranscriptionFormat
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val TAG = "AiManager"

data class GeminiKeyVerificationResult(
    val canSave: Boolean,
    val isQuotaLimited: Boolean,
    val message: String,
    val error: Throwable? = null
)

/**
 * Central coordinator for task-specific Google Gemini AI operations,
 * verified Gemini API key management, automatic quota/error failover, and Full AI Mode policies.
 */
class AiManager(
    private val context: Context,
    val secureKeyStorage: SecureKeyStorage = SecureKeyStorage(context),
    val usageTracker: AiUsageTracker = AiUsageTracker(context),
    private val geminiClient: GeminiAiClient = GeminiAiClient(usageTracker = usageTracker)
) {

    private val _inFlightProfileId = MutableStateFlow<String?>(null)
    val inFlightProfileId: StateFlow<String?> = _inFlightProfileId.asStateFlow()

    /**
     * Resolves the ordered candidate Gemini profiles for a given task:
     * 1. Preferred profile (if enabled), or Main Gemini API ("default_gemini"), or first enabled profile
     * 2. Explicit fallback profiles in priority order (if enabled)
     * 3. All remaining enabled Gemini profiles automatically so backups take over on quota/error
     */
    fun resolveCandidateProfiles(
        task: AiTask,
        config: TaskAiConfig,
        allProfiles: List<ApiProfile> = emptyList()
    ): List<ApiProfile> {
        val enabled = allProfiles.filter { it.isEnabled }
        if (enabled.isEmpty()) {
            return listOf(
                ApiProfile(
                    id = "default_gemini",
                    name = "Main Gemini API",
                    provider = AiProviderType.GEMINI,
                    model = config.model.ifBlank { DEFAULT_GEMINI_MODEL },
                    customEndpoint = config.customEndpoint
                )
            )
        }

        val candidates = mutableListOf<ApiProfile>()

        // 1. Preferred profile (or Main Gemini API as default)
        val preferred = config.preferredProfileId?.let { id -> enabled.find { it.id == id } }
            ?: enabled.find { it.id == "default_gemini" }
            ?: enabled.first()
        candidates.add(preferred)

        // 2. Explicit fallback profiles in priority order
        for (fallbackId in config.fallbackProfileIds) {
            val p = enabled.find { it.id == fallbackId }
            if (p != null && candidates.none { it.id == p.id }) {
                candidates.add(p)
            }
        }

        // 3. All other enabled Gemini profiles automatically participate in failover
        for (p in enabled) {
            if (candidates.none { it.id == p.id }) {
                candidates.add(p)
            }
        }

        return candidates
    }

    /**
     * Returns true if at least one enabled Gemini profile for the task has an API key configured
     * (either profile-specific, primary Gemini key, or BuildConfig default).
     */
    fun hasEligibleApiKey(
        task: AiTask,
        config: TaskAiConfig,
        profiles: List<ApiProfile> = emptyList()
    ): Boolean {
        if (!config.enabled) return false
        val candidates = resolveCandidateProfiles(task, config, profiles)
        return candidates.any { profile ->
            !secureKeyStorage.getProfileKey(profile.id, AiProviderType.GEMINI).isNullOrBlank()
        }
    }

    /**
     * Returns the ID of the Gemini profile currently in use for AI requests:
     * - If a request is actively in flight, returns that profile ID.
     * - Otherwise selects the first enabled candidate with a configured key and no active cooldown.
     * - If all configured keys are in rate-limit cooldown, returns the oldest-blocked candidate.
     */
    fun resolveActiveProfileId(
        task: AiTask = AiTask.TRANSCRIPTION,
        config: TaskAiConfig = TaskAiConfig(task = task),
        profiles: List<ApiProfile> = emptyList()
    ): String? {
        val candidates = resolveCandidateProfiles(task, config, profiles)
        val inFlight = _inFlightProfileId.value
        if (inFlight != null && candidates.any { it.id == inFlight && !secureKeyStorage.getProfileKey(it.id, AiProviderType.GEMINI).isNullOrBlank() }) {
            return inFlight
        }
        val configured = candidates.filter {
            !secureKeyStorage.getProfileKey(it.id, AiProviderType.GEMINI).isNullOrBlank()
        }
        if (configured.isEmpty()) return null

        val ready = configured.firstOrNull { !usageTracker.getProfileQuotaStatus(it).isQuotaExhausted }
        if (ready != null) return ready.id

        return configured
            .filter { usageTracker.isRateLimitCooldownOnly(it) }
            .minByOrNull { usageTracker.getLastQuotaBlockedAt(it.id) }
            ?.id
            ?: configured.first().id
    }

    private suspend fun <T> executeWithFailover(
        task: AiTask,
        config: TaskAiConfig,
        profiles: List<ApiProfile>,
        allFailedFallbackMessage: String,
        invokeCall: suspend (profile: ApiProfile, apiKey: String) -> Result<T>
    ): Result<T> {
        val candidates = resolveCandidateProfiles(task, config, profiles)
        var lastApiError: Throwable? = null
        var lastQuotaError: Throwable? = null
        var firstMissingKeyError: Throwable? = null
        var haltedByNetworkTimeout = false
        val timedOutEndpoints = mutableSetOf<String>()
        val cooldownCandidates = mutableListOf<ApiProfile>()

        suspend fun attemptProfile(profile: ApiProfile): Result<T>? {
            val apiKey = secureKeyStorage.getProfileKey(profile.id, AiProviderType.GEMINI)
            if (apiKey.isNullOrBlank()) {
                Log.w(TAG, "Gemini profile '${profile.name}' has no API key configured. Skipping...")
                if (firstMissingKeyError == null) {
                    firstMissingKeyError = IllegalStateException("Missing API key for ${profile.name}.")
                }
                return null
            }

            if (timedOutEndpoints.contains(profile.customEndpoint.trim())) {
                return null
            }

            Log.d(TAG, "Executing ${task.id} with '${profile.name}' (${profile.model})...")
            _inFlightProfileId.value = profile.id
            val callResult = invokeCall(profile, apiKey)
            if (callResult.isSuccess) {
                return callResult
            }

            val ex = callResult.exceptionOrNull()
            val msg = ex?.message ?: ""
            val isQuota = isQuotaOrRateLimitMessage(msg) || isGeminiQuotaExceeded(ex)
            usageTracker.recordProfileFailure(profile.id, task, AiProviderType.GEMINI, isQuotaBlocked = isQuota)
            if (ex != null) {
                lastApiError = ex
            }
            if (isNetworkOrTimeoutFailure(ex, msg)) {
                timedOutEndpoints.add(profile.customEndpoint.trim())
                val hasDistinctEndpointAhead = candidates.any { next ->
                    next.id != profile.id &&
                        !timedOutEndpoints.contains(next.customEndpoint.trim()) &&
                        !secureKeyStorage.getProfileKey(next.id, AiProviderType.GEMINI).isNullOrBlank()
                }
                if (!hasDistinctEndpointAhead) {
                    Log.w(TAG, "Profile '${profile.name}' hit network timeout ($msg); failing fast without repeating same endpoint.")
                    haltedByNetworkTimeout = true
                }
            }
            Log.w(TAG, "Profile '${profile.name}' failed ($msg). Switching to next Gemini API...")
            return null
        }

        try {
            // Pass 1: Try all non-exhausted candidates first
            for (profile in candidates) {
                val apiKey = secureKeyStorage.getProfileKey(profile.id, AiProviderType.GEMINI)
                if (apiKey.isNullOrBlank()) {
                    if (firstMissingKeyError == null) {
                        firstMissingKeyError = IllegalStateException("Missing API key for ${profile.name}.")
                    }
                    continue
                }

                val quotaStatus = usageTracker.getProfileQuotaStatus(profile)
                if (quotaStatus.isQuotaExhausted) {
                    Log.w(TAG, "Gemini profile '${profile.name}' quota is in cooldown. Deferring...")
                    lastQuotaError = IllegalStateException("Profile '${profile.name}' quota exhausted.")
                    if (usageTracker.isRateLimitCooldownOnly(profile)) {
                        cooldownCandidates.add(profile)
                    }
                    continue
                }

                val success = attemptProfile(profile)
                if (success != null) {
                    return success
                }
                if (haltedByNetworkTimeout) break
            }

            // Pass 2: If all fresh keys failed/skipped (and not halted by network timeout),
            // retry cooldown keys oldest-blocked first in case quota already renewed.
            if (!haltedByNetworkTimeout && cooldownCandidates.isNotEmpty()) {
                val sortedCooldown = cooldownCandidates.sortedBy { usageTracker.getLastQuotaBlockedAt(it.id) }
                for (profile in sortedCooldown) {
                    val success = attemptProfile(profile)
                    if (success != null) {
                        return success
                    }
                    if (haltedByNetworkTimeout) break
                }
            }

            val finalError = lastApiError
                ?: lastQuotaError
                ?: firstMissingKeyError
                ?: IllegalStateException(allFailedFallbackMessage)
            return Result.failure(finalError)
        } finally {
            _inFlightProfileId.value = null
        }
    }

    /**
     * Transcribes audio using the main and backup Gemini APIs with automatic failover on quota/error.
     */
    suspend fun transcribeAudio(
        audioFile: File,
        format: GeminiTranscriptionFormat,
        config: TaskAiConfig,
        isFullAiMode: Boolean,
        isExplicitUserAction: Boolean,
        profiles: List<ApiProfile> = emptyList()
    ): Result<String> {
        if (!config.enabled) {
            return Result.failure(
                IllegalStateException("Cloud audio transcription is disabled for this task.")
            )
        }

        // Full AI Mode policy: automatic requests are disallowed if Full AI Mode is disabled
        if (!isFullAiMode && !isExplicitUserAction) {
            return Result.failure(
                IllegalStateException("Automatic cloud AI transcription is paused because Full AI Mode is turned off.")
            )
        }

        return executeWithFailover(
            task = AiTask.TRANSCRIPTION,
            config = config,
            profiles = profiles,
            allFailedFallbackMessage = "All configured Gemini APIs failed to transcribe audio."
        ) { profile, apiKey ->
            val res = geminiClient.transcribeAudio(
                audioFile = audioFile,
                format = format,
                apiKey = apiKey,
                modelName = profile.model.ifBlank { config.model },
                customEndpoint = profile.customEndpoint
            )
            if (res.isSuccess) {
                usageTracker.recordProfileSuccess(
                    profileId = profile.id,
                    task = AiTask.TRANSCRIPTION,
                    provider = AiProviderType.GEMINI,
                    audioDurationMs = audioFile.length()
                )
                usageTracker.recordActiveProfileUsed(profile.id, AiTask.TRANSCRIPTION)
            }
            res
        }
    }

    /**
     * Interprets transcript to extract reminder action and schedule with Gemini API failover.
     */
    suspend fun interpretReminder(
        transcript: String,
        config: TaskAiConfig,
        isFullAiMode: Boolean,
        isExplicitUserAction: Boolean,
        profiles: List<ApiProfile> = emptyList()
    ): Result<DetectedReminder> {
        if (!config.enabled) {
            return Result.failure(
                IllegalStateException("Cloud reminder interpretation is disabled for this task.")
            )
        }

        if (!isFullAiMode && !isExplicitUserAction) {
            return Result.failure(
                IllegalStateException("Automatic cloud reminder interpretation is paused because Full AI Mode is turned off.")
            )
        }

        return executeWithFailover(
            task = AiTask.REMINDER_INTERPRETATION,
            config = config,
            profiles = profiles,
            allFailedFallbackMessage = "All configured Gemini APIs failed to interpret reminder."
        ) { profile, apiKey ->
            val res = geminiClient.interpretReminder(
                transcript = transcript,
                apiKey = apiKey,
                modelName = profile.model.ifBlank { config.model },
                customEndpoint = profile.customEndpoint
            )
            if (res.isSuccess) {
                usageTracker.recordProfileSuccess(
                    profileId = profile.id,
                    task = AiTask.REMINDER_INTERPRETATION,
                    provider = AiProviderType.GEMINI
                )
                usageTracker.recordActiveProfileUsed(profile.id, AiTask.REMINDER_INTERPRETATION)
            }
            res
        }
    }

    /**
     * Converts or formats an existing transcript with Gemini API failover.
     */
    suspend fun formatTranscript(
        text: String,
        targetFormat: GeminiTranscriptionFormat,
        config: TaskAiConfig,
        isFullAiMode: Boolean,
        isExplicitUserAction: Boolean,
        profiles: List<ApiProfile> = emptyList()
    ): Result<String> {
        if (!config.enabled) {
            return Result.failure(
                IllegalStateException("Cloud transcript formatting is disabled for this task.")
            )
        }

        if (!isFullAiMode && !isExplicitUserAction) {
            return Result.failure(
                IllegalStateException("Automatic cloud formatting is paused because Full AI Mode is turned off.")
            )
        }

        return executeWithFailover(
            task = AiTask.TRANSCRIPT_FORMATTING,
            config = config,
            profiles = profiles,
            allFailedFallbackMessage = "All configured Gemini APIs failed to format transcript."
        ) { profile, apiKey ->
            val res = geminiClient.formatTranscript(
                text = text,
                targetFormat = targetFormat,
                apiKey = apiKey,
                modelName = profile.model.ifBlank { config.model },
                customEndpoint = profile.customEndpoint
            )
            if (res.isSuccess) {
                usageTracker.recordProfileSuccess(
                    profileId = profile.id,
                    task = AiTask.TRANSCRIPT_FORMATTING,
                    provider = AiProviderType.GEMINI
                )
                usageTracker.recordActiveProfileUsed(profile.id, AiTask.TRANSCRIPT_FORMATTING)
            }
            res
        }
    }

    /**
     * Tests a raw Gemini API key directly before saving it to the user's API list.
     */
    suspend fun testRawGeminiKey(
        apiKey: String,
        modelName: String = DEFAULT_GEMINI_MODEL,
        customEndpoint: String = "",
        task: AiTask = AiTask.TRANSCRIPTION
    ): Result<String> {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) {
            return Result.failure(IllegalArgumentException("Please enter a Gemini API key."))
        }
        return geminiClient.testConnection(
            task = task,
            apiKey = cleanKey,
            modelName = modelName.ifBlank { DEFAULT_GEMINI_MODEL },
            customEndpoint = customEndpoint
        )
    }

    /**
     * Verifies a Gemini API key for saving to Main or Backup API list using the fast models lookup
     * (immune to 503 High demand inference overload and 429 generation quota exhaustion).
     * Rejects invalid/unauthorized keys (400/401/403) immediately while saving valid keys
     * (including 429 quota-limited keys for automatic use once quota renews).
     */
    suspend fun verifyGeminiKeyForStorage(
        apiKey: String,
        modelName: String = DEFAULT_GEMINI_MODEL,
        customEndpoint: String = "",
        task: AiTask = AiTask.TRANSCRIPTION
    ): GeminiKeyVerificationResult {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) {
            val err = IllegalArgumentException("Please enter a Gemini API key.")
            return GeminiKeyVerificationResult(
                canSave = false,
                isQuotaLimited = false,
                message = err.message ?: "Please enter a Gemini API key.",
                error = err
            )
        }
        val verifyResult = geminiClient.verifyApiKey(
            apiKey = cleanKey,
            modelName = modelName.ifBlank { DEFAULT_GEMINI_MODEL },
            customEndpoint = customEndpoint
        )
        return verifyResult.fold(
            onSuccess = { msg ->
                GeminiKeyVerificationResult(
                    canSave = true,
                    isQuotaLimited = false,
                    message = msg
                )
            },
            onFailure = { err ->
                val msg = err.message.orEmpty()
                when {
                    isGeminiQuotaExceeded(err) || isQuotaOrRateLimitMessage(msg) -> {
                        GeminiKeyVerificationResult(
                            canSave = true,
                            isQuotaLimited = true,
                            message = "Key is valid, currently at quota limit (429). Kept ready for automatic use once quota renews.",
                            error = err
                        )
                    }
                    isGeminiServerBusy(err) -> {
                        GeminiKeyVerificationResult(
                            canSave = true,
                            isQuotaLimited = false,
                            message = "Gemini servers are temporarily experiencing high demand (503). Key has been saved and will work once load clears.",
                            error = err
                        )
                    }
                    else -> {
                        GeminiKeyVerificationResult(
                            canSave = false,
                            isQuotaLimited = false,
                            message = msg.ifBlank { "Connection test failed. Key was not added." },
                            error = err
                        )
                    }
                }
            }
        )
    }

    /**
     * Tests connectivity for a specific saved Gemini API profile.
     */
    suspend fun testProfile(profile: ApiProfile, task: AiTask = AiTask.TRANSCRIPTION): Result<String> {
        val apiKey = secureKeyStorage.getProfileKey(profile.id, AiProviderType.GEMINI)
        if (apiKey.isNullOrBlank()) {
            return Result.failure(
                IllegalStateException("No API key configured for '${profile.name}'.")
            )
        }

        val res = geminiClient.testConnection(
            task = task,
            apiKey = apiKey,
            modelName = profile.model.ifBlank { DEFAULT_GEMINI_MODEL },
            customEndpoint = profile.customEndpoint
        )
        if (res.isSuccess) {
            usageTracker.recordProfileSuccess(profile.id, task, AiProviderType.GEMINI)
        } else {
            val err = res.exceptionOrNull()
            if (isGeminiQuotaExceeded(err)) {
                usageTracker.recordProfileFailure(profile.id, task, AiProviderType.GEMINI, isQuotaBlocked = true)
            }
        }
        return res
    }

    /**
     * Tests connectivity for a given task configuration (using its selected primary Gemini key).
     */
    suspend fun testTaskConfig(config: TaskAiConfig): Result<String> {
        val profileId = config.preferredProfileId?.takeIf { it.isNotBlank() } ?: "default_gemini"
        val apiKey = secureKeyStorage.getProfileKey(profileId, AiProviderType.GEMINI)
            ?: secureKeyStorage.getApiKey(AiProviderType.GEMINI)
        if (apiKey.isNullOrBlank()) {
            return Result.failure(
                IllegalStateException("No Gemini API key configured.")
            )
        }

        return geminiClient.testConnection(
            task = config.task,
            apiKey = apiKey,
            modelName = config.model.ifBlank { DEFAULT_GEMINI_MODEL },
            customEndpoint = config.customEndpoint
        )
    }

    private fun isQuotaOrRateLimitMessage(message: String): Boolean {
        return message.contains("429") ||
            message.contains("quota", ignoreCase = true) ||
            message.contains("rate limit", ignoreCase = true) ||
            message.contains("exhausted", ignoreCase = true)
    }

    private fun isNetworkOrTimeoutFailure(error: Throwable?, message: String): Boolean {
        return error is java.net.SocketTimeoutException ||
            error is java.net.UnknownHostException ||
            error is java.net.ConnectException ||
            message.contains("timed out", ignoreCase = true) ||
            message.contains("unable to resolve host", ignoreCase = true)
    }
}
