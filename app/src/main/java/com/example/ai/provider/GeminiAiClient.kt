package com.example.ai.provider

import android.util.Base64
import android.util.Log
import com.example.ai.model.AiProviderType
import com.example.ai.model.AiTask
import com.example.ai.usage.AiUsageTracker
import com.example.reminder.DetectedReminder
import com.example.reminder.ReminderAction
import com.example.transcription.GeminiTranscriptionFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

private const val TAG = "GeminiAiClient"
const val DEFAULT_GEMINI_MODEL = "gemini-3.5-flash-lite"

/**
 * Thrown when Google Gemini authenticates the API key (key is valid) but rejects the call
 * due to rate limit or quota exhaustion (HTTP 429).
 */
class GeminiQuotaExceededException(message: String) : IOException(message)

/**
 * Thrown when Google Gemini servers are temporarily overloaded (HTTP 500/502/503 High demand).
 */
class GeminiServerBusyException(message: String) : IOException(message)

fun isGeminiQuotaExceeded(error: Throwable?): Boolean {
    if (error == null) return false
    if (error is GeminiQuotaExceededException) return true
    val msg = error.message ?: return false
    return msg.contains("429") ||
        msg.contains("quota", ignoreCase = true) ||
        msg.contains("rate limit", ignoreCase = true) ||
        msg.contains("exhausted", ignoreCase = true)
}

fun isGeminiServerBusy(error: Throwable?): Boolean {
    if (error == null) return false
    if (error is GeminiServerBusyException) return true
    val msg = error.message ?: return false
    return msg.contains("503") ||
        msg.contains("502") ||
        msg.contains("500") ||
        msg.contains("high demand", ignoreCase = true) ||
        msg.contains("temporarily unavailable", ignoreCase = true) ||
        msg.contains("overloaded", ignoreCase = true)
}

private fun createResilientGeminiHttpClient(): OkHttpClient {
    return OkHttpClient.Builder()
        .dns(FastConnectDns)
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectionPool(ConnectionPool(2, 5, TimeUnit.SECONDS))
        .retryOnConnectionFailure(true)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()
}

private val defaultGeminiHttpClient: OkHttpClient by lazy { createResilientGeminiHttpClient() }

/**
 * Direct client for Google Gemini API supporting multimodal audio transcription,
 * structured reminder interpretation, and transcript formatting.
 */
class GeminiAiClient(
    private val httpClient: OkHttpClient = defaultGeminiHttpClient,
    private val usageTracker: AiUsageTracker? = null
) {
    private val allowTransportFallback: Boolean = (httpClient === defaultGeminiHttpClient)

    /**
     * Transcribes an audio file (.m4a / .wav) with the chosen language formatting.
     */
    suspend fun transcribeAudio(
        audioFile: File,
        format: GeminiTranscriptionFormat,
        apiKey: String,
        modelName: String = DEFAULT_GEMINI_MODEL,
        customEndpoint: String = ""
    ): Result<String> = withContext(Dispatchers.IO) {
        val candidateModels = buildModelCandidates(modelName)

        if (apiKey.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("Gemini API key is not configured.")
            )
        }

        if (!audioFile.exists() || audioFile.length() == 0L) {
            return@withContext Result.failure(
                IllegalArgumentException("Audio file is missing or empty.")
            )
        }

        if (audioFile.length() > 20 * 1024 * 1024L) {
            return@withContext Result.failure(
                IllegalArgumentException("Audio file is too large for inline AI transcription (>20 MB).")
            )
        }

        try {
            val audioBytes = audioFile.readBytes()
            val base64Audio = Base64.encodeToString(audioBytes, Base64.NO_WRAP)
            val mimeType = when {
                audioFile.name.endsWith(".wav", ignoreCase = true) -> "audio/wav"
                audioFile.name.endsWith(".mp3", ignoreCase = true) -> "audio/mp3"
                audioFile.name.endsWith(".aac", ignoreCase = true) -> "audio/aac"
                audioFile.name.endsWith(".ogg", ignoreCase = true) -> "audio/ogg"
                audioFile.name.endsWith(".flac", ignoreCase = true) -> "audio/flac"
                else -> "audio/mp4"
            }

            val promptText = """
                You are an expert multilingual speech-to-text transcriber specializing in English, Bengali (Bangla), and conversational speech.

                Task:
                Listen to the attached audio recording and transcribe every spoken word accurately.

                Requested Output Format:
                ${format.instruction}

                Strict Output Rules:
                1. Capture words clearly in English or Bengali as spoken.
                2. Punctuate appropriately based on natural pauses and speech cadence.
                3. Do NOT summarize or omit anything.
                4. Do NOT add conversational filler, markdown formatting or quotes.
                5. Output ONLY the raw transcribed text.
            """.trimIndent()

            val requestJson = JSONObject().apply {
                val contentsArray = JSONArray().apply {
                    val contentObj = JSONObject().apply {
                        val partsArray = JSONArray().apply {
                            put(JSONObject().apply { put("text", promptText) })
                            put(JSONObject().apply {
                                put("inlineData", JSONObject().apply {
                                    put("mimeType", mimeType)
                                    put("data", base64Audio)
                                })
                            })
                        }
                        put("parts", partsArray)
                    }
                    put(contentObj)
                }
                put("contents", contentsArray)

                put("generationConfig", JSONObject().apply {
                    put("temperature", 0.0)
                    applyZeroThinkingIfSupported(this, candidateModels.first())
                })

                val safetyArray = JSONArray().apply {
                    listOf(
                        "HARM_CATEGORY_HARASSMENT",
                        "HARM_CATEGORY_HATE_SPEECH",
                        "HARM_CATEGORY_SEXUALLY_EXPLICIT",
                        "HARM_CATEGORY_DANGEROUS_CONTENT"
                    ).forEach { cat ->
                        put(JSONObject().apply {
                            put("category", cat)
                            put("threshold", "BLOCK_NONE")
                        })
                    }
                }
                put("safetySettings", safetyArray)
            }

            val responseResult = executeWithModelFallback(
                candidateModels = candidateModels,
                apiKey = apiKey,
                customEndpoint = customEndpoint,
                bodyJson = requestJson,
                task = AiTask.TRANSCRIPTION
            )

            responseResult.fold(
                onSuccess = { (_, responseJson) ->
                    val transcript = extractTextFromCandidates(responseJson)
                    val result = if (transcript.isEmpty()) "[No speech detected in audio]" else transcript
                    Result.success(result)
                },
                onFailure = { error ->
                    Result.failure(error)
                }
            )
        } catch (e: Exception) {
            Log.e(TAG, "Gemini transcription failed", e)
            usageTracker?.recordFailure(AiTask.TRANSCRIPTION, AiProviderType.GEMINI)
            Result.failure(e)
        }
    }

    /**
     * Interprets a transcript to extract reminder action, task summary, and schedule.
     */
    suspend fun interpretReminder(
        transcript: String,
        apiKey: String,
        modelName: String = DEFAULT_GEMINI_MODEL,
        customEndpoint: String = ""
    ): Result<DetectedReminder> = withContext(Dispatchers.IO) {
        val model = modelName.ifBlank { DEFAULT_GEMINI_MODEL }

        if (apiKey.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("Gemini API key is not configured.")
            )
        }

        if (transcript.isBlank()) {
            return@withContext Result.success(
                DetectedReminder(action = ReminderAction.IGNORE, taskSummary = "")
            )
        }

        try {
            val now = System.currentTimeMillis()
            val nowFormatted = SimpleDateFormat("yyyy-MM-dd HH:mm:ss (EEEE)", Locale.US).format(Date(now))

            val promptText = """
                You are a smart reminder and task scheduling assistant for a voice notebook.
                Current Reference Time: $nowFormatted (Epoch ms: $now).

                Analyze this transcript and extract any reminder, alert, alarm, or task schedule instructions.
                Transcript: "$transcript"

                TASK SUMMARY RULES (CRITICAL):
                - The "taskSummary" MUST be a short, natural, humanized action title in familiar 2nd-person imperative (আদেশ/অনুরোধসূচক ক্রিয়াপদ).
                - In Bengali: NEVER use verbal nouns like 'চেক করা', 'খাওয়া', 'দেখা' (e.g. NEVER 'App চেক করা' or 'এই অ্যাপ টা চেক করা').
                  ALWAYS use natural imperative forms like 'App টি চেক করো', 'ওষুধ খাও', 'ডাক্তারকে ফোন করো'.
                - In English: Use standard imperative verb + object (e.g. 'Check this app', 'Take medicine', 'Call doctor').
                - NEVER include reminder filler words ('please', 'remind me', 'মনে করিয়ে দিও'), pronouns ('আমাকে'), or time phrases ('৫ সেকেন্ড পর', 'in 10 seconds').

                Supported Actions:
                - "CREATE": user wants to set a new reminder or alarm.
                - "UPDATE": user wants to change time or reschedule an existing reminder.
                - "CANCEL": user wants to cancel, delete, or dismiss a reminder.
                - "IGNORE": transcript is a general note or thought, with no reminder/alarm intention.

                Respond with ONLY a valid, raw JSON object in this exact schema (no markdown, no backticks):
                {
                  "action": "CREATE" | "UPDATE" | "CANCEL" | "IGNORE",
                  "taskSummary": "natural imperative action title (e.g. 'App টি চেক করো', 'ওষুধ খাও', 'Buy milk')",
                  "relativeSeconds": <integer seconds from now if a relative duration is mentioned, e.g. 5 for '৫ সেকেন্ড পর', 10 for 'after 10 seconds', 60 for '1 minute', or null>,
                  "targetTimestampMs": <calculated epoch timestamp in milliseconds for when the reminder should fire, or null if no explicit time is given>,
                  "isExplicitDateTime": <true if explicit time/date or relative seconds is specified, false if none>,
                  "targetQuery": <search keyword to find existing note for UPDATE or CANCEL, or null>
                }
            """.trimIndent()

            val candidateModels = buildModelCandidates(model)
            val requestJson = JSONObject().apply {
                val contentsArray = JSONArray().apply {
                    val contentObj = JSONObject().apply {
                        val partsArray = JSONArray().apply {
                            put(JSONObject().apply { put("text", promptText) })
                        }
                        put("parts", partsArray)
                    }
                    put(contentObj)
                }
                put("contents", contentsArray)

                put("generationConfig", JSONObject().apply {
                    put("temperature", 0.0)
                    put("responseMimeType", "application/json")
                    applyZeroThinkingIfSupported(this, candidateModels.first())
                })
            }

            val responseResult = executeWithModelFallback(
                candidateModels = candidateModels,
                apiKey = apiKey,
                customEndpoint = customEndpoint,
                bodyJson = requestJson,
                task = AiTask.REMINDER_INTERPRETATION
            )

            responseResult.fold(
                onSuccess = { (_, responseJson) ->
                    val rawText = extractTextFromCandidates(responseJson)
                    val reminder = parseReminderJson(rawText, transcript)
                    Result.success(reminder)
                },
                onFailure = { error ->
                    Result.failure(error)
                }
            )
        } catch (e: Exception) {
            Log.e(TAG, "Gemini reminder interpretation failed", e)
            usageTracker?.recordFailure(AiTask.REMINDER_INTERPRETATION, AiProviderType.GEMINI)
            Result.failure(e)
        }
    }

    /**
     * Formats an existing transcript into English, Pure Bangla, Banglish, or Auto.
     */
    suspend fun formatTranscript(
        text: String,
        targetFormat: GeminiTranscriptionFormat,
        apiKey: String,
        modelName: String = DEFAULT_GEMINI_MODEL,
        customEndpoint: String = ""
    ): Result<String> = withContext(Dispatchers.IO) {
        val model = modelName.ifBlank { DEFAULT_GEMINI_MODEL }

        if (apiKey.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("Gemini API key is not configured.")
            )
        }

        if (text.isBlank()) {
            return@withContext Result.success(text)
        }

        try {
            val promptText = """
                You are an expert multilingual language and transliteration assistant.
                
                Task:
                Convert and format the following voice transcript according to these instructions:
                ${targetFormat.instruction}

                Strict Rules:
                1. Retain the exact meaning and nuances of the original text.
                2. Do not omit or add new facts.
                3. Do not include markdown codeblocks or quotes.
                4. Output ONLY the converted text.

                Input Text:
                $text
            """.trimIndent()

            val candidateModels = buildModelCandidates(model)
            val requestJson = JSONObject().apply {
                val contentsArray = JSONArray().apply {
                    val contentObj = JSONObject().apply {
                        val partsArray = JSONArray().apply {
                            put(JSONObject().apply { put("text", promptText) })
                        }
                        put("parts", partsArray)
                    }
                    put(contentObj)
                }
                put("contents", contentsArray)

                put("generationConfig", JSONObject().apply {
                    put("temperature", 0.2)
                    applyZeroThinkingIfSupported(this, candidateModels.first())
                })
            }

            val responseResult = executeWithModelFallback(
                candidateModels = candidateModels,
                apiKey = apiKey,
                customEndpoint = customEndpoint,
                bodyJson = requestJson,
                task = AiTask.TRANSCRIPT_FORMATTING
            )

            responseResult.fold(
                onSuccess = { (_, responseJson) ->
                    val result = extractTextFromCandidates(responseJson)
                    Result.success(result.ifBlank { text })
                },
                onFailure = { error ->
                    Result.failure(error)
                }
            )
        } catch (e: Exception) {
            Log.e(TAG, "Gemini transcript formatting failed", e)
            usageTracker?.recordFailure(AiTask.TRANSCRIPT_FORMATTING, AiProviderType.GEMINI)
            Result.failure(e)
        }
    }

    /**
     * Fast API key verification via GET /v1beta/models/{model} (fallback to GET /v1beta/models on 404).
     * Validates both AQ. and AIza... keys via x-goog-api-key without triggering generation quota (429)
     * or LLM inference overload (503 High demand).
     */
    suspend fun verifyApiKey(
        apiKey: String,
        modelName: String = DEFAULT_GEMINI_MODEL,
        customEndpoint: String = ""
    ): Result<String> = withContext(Dispatchers.IO) {
        val cleanKey = sanitizeApiKey(apiKey)
        if (cleanKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Gemini API key is empty."))
        }
        val primary = normalizeModelName(modelName)
        val verifyClient = if (allowTransportFallback) {
            httpClient.newBuilder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .writeTimeout(8, TimeUnit.SECONDS)
                .build()
        } else {
            httpClient
        }

        val modelCheckUrl = buildModelCheckUrl(primary, customEndpoint)
        var result = executeRequest(
            url = modelCheckUrl,
            bodyJson = null,
            apiKey = cleanKey,
            task = AiTask.TRANSCRIPTION,
            client = verifyClient,
            isTestCall = true,
            recordUsage = false
        )

        if (result.isFailure) {
            val msg = result.exceptionOrNull()?.message.orEmpty()
            if (msg.contains("404")) {
                result = executeRequest(
                    url = buildModelsListUrl(customEndpoint),
                    bodyJson = null,
                    apiKey = cleanKey,
                    task = AiTask.TRANSCRIPTION,
                    client = verifyClient,
                    isTestCall = true,
                    recordUsage = false
                )
            }
        }

        result.fold(
            onSuccess = { Result.success("Connected & verified Gemini API key ($primary).") },
            onFailure = { Result.failure(it) }
        )
    }

    /**
     * Performs a lightweight test call to verify API key and live model generation availability.
     */
    suspend fun testConnection(
        task: AiTask,
        apiKey: String,
        modelName: String = DEFAULT_GEMINI_MODEL,
        customEndpoint: String = ""
    ): Result<String> = withContext(Dispatchers.IO) {
        val cleanKey = sanitizeApiKey(apiKey)
        val candidateModels = buildModelCandidates(modelName)
        val primary = candidateModels.first()

        if (cleanKey.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("Gemini API key is empty.")
            )
        }

        try {
            val requestJson = JSONObject().apply {
                val contentsArray = JSONArray().apply {
                    val contentObj = JSONObject().apply {
                        val partsArray = JSONArray().apply {
                            put(JSONObject().apply { put("text", "Ping test. Respond with 'OK'.") })
                        }
                        put("parts", partsArray)
                    }
                    put(contentObj)
                }
                put("contents", contentsArray)
                put("generationConfig", JSONObject().apply {
                    put("temperature", 0.0)
                    put("maxOutputTokens", 64)
                    applyZeroThinkingIfSupported(this, primary)
                })
            }

            val testHttpClient = if (allowTransportFallback) {
                httpClient.newBuilder()
                    .connectTimeout(12, TimeUnit.SECONDS)
                    .readTimeout(20, TimeUnit.SECONDS)
                    .writeTimeout(15, TimeUnit.SECONDS)
                    .build()
            } else {
                httpClient
            }

            val result = executeWithModelFallback(
                candidateModels = candidateModels,
                apiKey = cleanKey,
                customEndpoint = customEndpoint,
                bodyJson = requestJson,
                task = task,
                client = testHttpClient,
                isTestCall = true
            )

            result.fold(
                onSuccess = { (resolvedModel, _) ->
                    val msg = if (resolvedModel == primary) {
                        "Connected successfully to Gemini ($resolvedModel)!"
                    } else {
                        "Connected to Gemini ($resolvedModel fallback; $primary temporarily unavailable)."
                    }
                    Result.success(msg)
                },
                onFailure = { error ->
                    // If live generation hit 503 High demand, confirm key auth against models endpoint
                    // so we clearly tell the user the key is valid and servers are just busy.
                    if (isGeminiServerBusy(error)) {
                        val authCheck = verifyApiKey(cleanKey, primary, customEndpoint)
                        if (authCheck.isSuccess) {
                            return@withContext Result.failure(
                                GeminiServerBusyException(
                                    "Key is valid, but Gemini servers are temporarily experiencing high demand (503). Please retry shortly."
                                )
                            )
                        }
                    }
                    Result.failure(error)
                }
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun sanitizeApiKey(apiKey: String): String {
        return apiKey.trim().trim('"', '\'')
    }

    private fun normalizeModelName(requestedModel: String): String {
        val trimmed = requestedModel.trim()
        return when {
            trimmed.isBlank() -> DEFAULT_GEMINI_MODEL
            trimmed.equals("gemini-3.8-flash", ignoreCase = true) ||
                trimmed.equals("gemini-3.7-flash", ignoreCase = true) ||
                trimmed.equals("gemini-3.6-flash", ignoreCase = true) ||
                trimmed.equals("gemini-3.5-flash", ignoreCase = true) ||
                trimmed.equals("gemini-3.5-flash-lite", ignoreCase = true) ||
                trimmed.equals("gemini-2.5-flash", ignoreCase = true) ||
                trimmed.equals("gemini-2.5-flash-lite", ignoreCase = true) ||
                trimmed.equals("gemini-2.0-flash", ignoreCase = true) ||
                trimmed.equals("gemini-2.0-flash-lite", ignoreCase = true) ||
                trimmed.equals("gemini-1.5-flash", ignoreCase = true) ||
                trimmed.equals("gemini-1.5-pro", ignoreCase = true) ||
                trimmed.equals("whisper-1", ignoreCase = true) ||
                trimmed.equals("gpt-4o-mini", ignoreCase = true) -> DEFAULT_GEMINI_MODEL
            else -> trimmed
        }
    }

    private fun buildModelCandidates(requestedModel: String): List<String> {
        val primary = normalizeModelName(requestedModel)
        return listOf(
            primary,
            "gemini-3.5-flash-lite",
            "gemini-flash-lite-latest",
            "gemini-3.5-flash"
        ).distinct()
    }

    private fun resolveBaseUrl(customEndpoint: String): String {
        return if (customEndpoint.isNotBlank()) {
            customEndpoint.trim().trimEnd('/')
        } else {
            "https://generativelanguage.googleapis.com"
        }
    }

    private fun buildGenerateUrl(model: String, customEndpoint: String): String {
        return "${resolveBaseUrl(customEndpoint)}/v1beta/models/$model:generateContent"
    }

    private fun buildModelCheckUrl(model: String, customEndpoint: String): String {
        return "${resolveBaseUrl(customEndpoint)}/v1beta/models/$model"
    }

    private fun buildModelsListUrl(customEndpoint: String): String {
        return "${resolveBaseUrl(customEndpoint)}/v1beta/models"
    }

    private suspend fun executeWithModelFallback(
        candidateModels: List<String>,
        apiKey: String,
        customEndpoint: String,
        bodyJson: JSONObject,
        task: AiTask,
        client: OkHttpClient = httpClient,
        isTestCall: Boolean = false
    ): Result<Pair<String, JSONObject>> {
        val cleanKey = sanitizeApiKey(apiKey)
        var primaryError: Throwable? = null
        var lastError: Throwable? = null
        for ((index, model) in candidateModels.withIndex()) {
            val url = buildGenerateUrl(model, customEndpoint)
            var payload = if (modelsRejectingThinkingConfig.contains(model)) {
                cloneWithoutThinkingConfig(bodyJson)
            } else {
                bodyJson
            }

            var attempt = executeRequest(url, payload, cleanKey, task, client, isTestCall)
            if (attempt.isSuccess) {
                return Result.success(model to attempt.getOrThrow())
            }

            var err = attempt.exceptionOrNull()
            var msg = err?.message ?: ""

            // If the model rejects thinkingConfig with HTTP 400, remember and retry immediately without it
            if (msg.contains("400") && isThinkingConfigUnsupportedMessage(msg)) {
                Log.w(TAG, "Model '$model' rejected thinkingConfig ($msg), retrying without thinkingConfig...")
                modelsRejectingThinkingConfig.add(model)
                payload = cloneWithoutThinkingConfig(bodyJson)
                attempt = executeRequest(url, payload, cleanKey, task, client, isTestCall)
                if (attempt.isSuccess) {
                    return Result.success(model to attempt.getOrThrow())
                }
                err = attempt.exceptionOrNull()
                msg = err?.message ?: ""
            }

            // Retry once briefly on transient 500/502/503 server spikes on the primary model before failing over
            val maxServerRetries = 1
            var retryAttempt = 0
            while (index == 0 && retryAttempt < maxServerRetries && (isGeminiServerBusy(err) || isTransientBusyMessage(msg))) {
                retryAttempt++
                Log.w(TAG, "Model '$model' hit transient server error ($msg), retrying briefly before fallback...")
                delay(350L)
                attempt = executeRequest(url, payload, cleanKey, task, client, isTestCall)
                if (attempt.isSuccess) {
                    return Result.success(model to attempt.getOrThrow())
                }
                err = attempt.exceptionOrNull()
                msg = err?.message ?: ""
            }

            if (index == 0) {
                primaryError = err
            }
            lastError = err

            val isModelMissing = msg.contains("404") ||
                msg.contains("not found", ignoreCase = true) ||
                msg.contains("is not supported", ignoreCase = true)
            val stillServerBusy = isGeminiServerBusy(err) || isTransientBusyMessage(msg)

            // Only try fallback models when the model was unavailable (404) or overloaded (503/502/500).
            // Never multiply network timeouts, auth failures (401/403), or quota blocks (429).
            if (!isModelMissing && !stillServerBusy) {
                return Result.failure(
                    if (index > 0 && primaryError != null) primaryError else (err ?: IOException("Gemini API request failed."))
                )
            }

            // On 503 overload, try up to 2 fast fallback models
            if (stillServerBusy && index >= 2) {
                return Result.failure(primaryError ?: err ?: IOException("Gemini API request failed."))
            }

            if (index < candidateModels.lastIndex) {
                Log.w(TAG, "Model '$model' unavailable ($msg), trying next Gemini model...")
            }
        }
        return Result.failure(primaryError ?: lastError ?: IOException("Gemini API request failed."))
    }

    private fun isTransientBusyMessage(msg: String): Boolean {
        return msg.contains("503") ||
            msg.contains("502") ||
            msg.contains("500") ||
            msg.contains("temporarily unavailable", ignoreCase = true) ||
            msg.contains("high demand", ignoreCase = true) ||
            msg.contains("overloaded", ignoreCase = true)
    }

    private fun executeRequest(
        url: String,
        bodyJson: JSONObject?,
        apiKey: String,
        task: AiTask,
        client: OkHttpClient = httpClient,
        isTestCall: Boolean = false,
        recordUsage: Boolean = true
    ): Result<JSONObject> {
        val cleanKey = sanitizeApiKey(apiKey)
        val payloadString = bodyJson?.toString()
        val requestBuilder = Request.Builder()
            .url(url)
            .header("x-goog-api-key", cleanKey)
            .header("Accept", "application/json")

        if (payloadString != null) {
            val mediaType = "application/json; charset=utf-8".toMediaType()
            requestBuilder.post(payloadString.toRequestBody(mediaType))
        } else {
            requestBuilder.get()
        }

        val request = requestBuilder.build()

        return try {
            client.newCall(request).execute().use { response ->
                val code = response.code
                val responseBody = response.body?.string() ?: ""

                if (!response.isSuccessful) {
                    val errorMessage = parseErrorMessage(code, responseBody)
                    val isQuota = code == 429
                    if (recordUsage) {
                        usageTracker?.recordFailure(task, AiProviderType.GEMINI, isQuotaBlocked = isQuota)
                    }
                    val ex = when {
                        isQuota -> GeminiQuotaExceededException(errorMessage)
                        code == 500 || code == 502 || code == 503 -> GeminiServerBusyException(errorMessage)
                        else -> IOException(errorMessage)
                    }
                    return Result.failure(ex)
                }

                val json = if (responseBody.isNotBlank()) JSONObject(responseBody) else JSONObject()
                if (recordUsage) {
                    recordUsageTokens(task, json)
                }
                Result.success(json)
            }
        } catch (e: SocketTimeoutException) {
            val isConnectTimeout = e.message?.contains("connect", ignoreCase = true) == true
            if (isConnectTimeout) {
                FastConnectDns.markFailed(request.url.host)
            }
            client.connectionPool.evictAll()
            if (allowTransportFallback && !isLoopbackHost(request.url.host)) {
                if (isConnectTimeout) {
                    Log.w(TAG, "OkHttp connect timed out (${e.message}); retrying with rotated IP...")
                    try {
                        client.newCall(request).execute().use { retryResponse ->
                            if (retryResponse.isSuccessful) {
                                val retryBody = retryResponse.body?.string() ?: ""
                                val json = if (retryBody.isNotBlank()) JSONObject(retryBody) else JSONObject()
                                if (recordUsage) recordUsageTokens(task, json)
                                return Result.success(json)
                            }
                        }
                    } catch (_: Exception) {}
                }
                Log.w(TAG, "OkHttp timed out (${e.message}); trying native HttpsURLConnection fallback...")
                val nativeResult = executeViaUrlConnection(url, payloadString, cleanKey, task, isTestCall, recordUsage)
                if (nativeResult.isSuccess || nativeResult.exceptionOrNull()?.message?.contains("timed out", ignoreCase = true) == false) {
                    return nativeResult
                }
            }
            if (recordUsage) usageTracker?.recordFailure(task, AiProviderType.GEMINI)
            val detail = e.message?.takeIf { it.isNotBlank() } ?: "socket timeout"
            Result.failure(IOException("Gemini API connection timed out ($detail). Please check your network connection."))
        } catch (e: InterruptedIOException) {
            val isTimeout = e.message?.contains("timeout", ignoreCase = true) == true
            if (isTimeout) {
                client.connectionPool.evictAll()
                if (allowTransportFallback && !isLoopbackHost(request.url.host)) {
                    Log.w(TAG, "OkHttp interrupted timeout (${e.message}); trying native HttpsURLConnection fallback...")
                    val nativeResult = executeViaUrlConnection(url, payloadString, cleanKey, task, isTestCall, recordUsage)
                    if (nativeResult.isSuccess || nativeResult.exceptionOrNull()?.message?.contains("timed out", ignoreCase = true) == false) {
                        return nativeResult
                    }
                }
            }
            if (recordUsage) usageTracker?.recordFailure(task, AiProviderType.GEMINI)
            val msg = if (isTimeout) {
                val detail = e.message?.takeIf { it.isNotBlank() } ?: "timeout"
                "Gemini API connection timed out ($detail). Please check your network connection."
            } else {
                e.message ?: "Gemini API request was interrupted."
            }
            Result.failure(IOException(msg))
        } catch (e: ConnectException) {
            FastConnectDns.markFailed(request.url.host)
            client.connectionPool.evictAll()
            if (allowTransportFallback && !isLoopbackHost(request.url.host)) {
                Log.w(TAG, "OkHttp connect error (${e.message}); retrying with rotated IP / HttpsURLConnection...")
                return executeViaUrlConnection(url, payloadString, cleanKey, task, isTestCall, recordUsage)
            }
            if (recordUsage) usageTracker?.recordFailure(task, AiProviderType.GEMINI)
            Result.failure(e)
        } catch (e: Exception) {
            if (recordUsage) usageTracker?.recordFailure(task, AiProviderType.GEMINI)
            Result.failure(e)
        }
    }

    private fun isLoopbackHost(host: String): Boolean {
        val lower = host.lowercase(Locale.ROOT)
        return lower == "localhost" || lower == "127.0.0.1" || lower == "::1" || lower == "[::1]"
    }

    private fun executeViaUrlConnection(
        urlString: String,
        payloadString: String?,
        apiKey: String,
        task: AiTask,
        isTestCall: Boolean,
        recordUsage: Boolean = true
    ): Result<JSONObject> {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = if (payloadString != null) "POST" else "GET"
                doOutput = payloadString != null
                useCaches = false
                connectTimeout = 12_000
                readTimeout = if (isTestCall) 15_000 else 45_000
                setRequestProperty("x-goog-api-key", sanitizeApiKey(apiKey))
                setRequestProperty("Accept", "application/json")
                if (payloadString != null) {
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
            }
            if (payloadString != null) {
                val bodyBytes = payloadString.toByteArray(Charsets.UTF_8)
                connection.outputStream.use { out ->
                    out.write(bodyBytes)
                    out.flush()
                }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val responseBody = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""

            if (code !in 200..299) {
                val errorMessage = parseErrorMessage(code, responseBody)
                val isQuota = code == 429
                if (recordUsage) {
                    usageTracker?.recordFailure(task, AiProviderType.GEMINI, isQuotaBlocked = isQuota)
                }
                val ex = when {
                    isQuota -> GeminiQuotaExceededException(errorMessage)
                    code == 500 || code == 502 || code == 503 -> GeminiServerBusyException(errorMessage)
                    else -> IOException(errorMessage)
                }
                return Result.failure(ex)
            }

            val json = if (responseBody.isNotBlank()) JSONObject(responseBody) else JSONObject()
            if (recordUsage) {
                recordUsageTokens(task, json)
            }
            Result.success(json)
        } catch (e: SocketTimeoutException) {
            if (recordUsage) usageTracker?.recordFailure(task, AiProviderType.GEMINI)
            val detail = e.message?.takeIf { it.isNotBlank() } ?: "socket timeout"
            Result.failure(IOException("Gemini API connection timed out ($detail). Please check your network connection."))
        } catch (e: Exception) {
            if (recordUsage) usageTracker?.recordFailure(task, AiProviderType.GEMINI)
            Result.failure(e)
        } finally {
            connection?.disconnect()
        }
    }

    private fun applyZeroThinkingIfSupported(genConfig: JSONObject, modelName: String) {
        val normalized = normalizeModelName(modelName)
        if (!modelsRejectingThinkingConfig.contains(normalized)) {
            genConfig.put("thinkingConfig", JSONObject().apply {
                when {
                    normalized.startsWith("gemini-3.5", ignoreCase = true) ||
                        normalized.startsWith("gemini-3.1", ignoreCase = true) ||
                        normalized.contains("flash-lite", ignoreCase = true) -> {
                        put("thinkingLevel", "minimal")
                    }
                    normalized.startsWith("gemini-3", ignoreCase = true) ||
                        normalized.startsWith("gemini-4", ignoreCase = true) -> {
                        put("thinkingLevel", "low")
                    }
                    else -> {
                        put("thinkingBudget", 0)
                    }
                }
            })
        }
    }

    private fun cloneWithoutThinkingConfig(bodyJson: JSONObject): JSONObject {
        val cloned = JSONObject(bodyJson.toString())
        cloned.optJSONObject("generationConfig")?.remove("thinkingConfig")
        return cloned
    }

    private fun isThinkingConfigUnsupportedMessage(message: String): Boolean {
        return message.contains("thinking", ignoreCase = true) ||
            message.contains("invalid argument", ignoreCase = true)
    }

    companion object {
        private val modelsRejectingThinkingConfig = ConcurrentHashMap.newKeySet<String>()

        fun clearThinkingConfigCacheForTesting() {
            modelsRejectingThinkingConfig.clear()
        }
    }

    private fun recordUsageTokens(task: AiTask, responseJson: JSONObject) {
        val usage = responseJson.optJSONObject("usageMetadata") ?: return
        val promptTokens = usage.optLong("promptTokenCount", 0L)
        val candidateTokens = usage.optLong("candidatesTokenCount", 0L)
        val totalTokens = usage.optLong("totalTokenCount", promptTokens + candidateTokens)

        usageTracker?.recordSuccess(
            task = task,
            provider = AiProviderType.GEMINI,
            promptTokens = promptTokens,
            completionTokens = candidateTokens,
            totalTokens = totalTokens
        )
    }

    private fun extractTextFromCandidates(responseJson: JSONObject): String {
        val candidates = responseJson.optJSONArray("candidates") ?: return ""
        if (candidates.length() == 0) return ""
        val first = candidates.getJSONObject(0)
        val content = first.optJSONObject("content") ?: return ""
        val parts = content.optJSONArray("parts") ?: return ""

        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val part = parts.getJSONObject(i)
            sb.append(part.optString("text", ""))
        }
        return sb.toString().trim()
    }

    private fun parseReminderJson(rawJson: String, originalTranscript: String): DetectedReminder {
        return try {
            val clean = rawJson.replace("```json", "").replace("```", "").trim()
            val json = JSONObject(clean)
            val actionStr = json.optString("action", "CREATE").uppercase(Locale.ROOT)
            val action = try {
                ReminderAction.valueOf(actionStr)
            } catch (_: Exception) {
                ReminderAction.CREATE
            }
            val rawSummary = json.optString("taskSummary").ifBlank { originalTranscript.take(50) }
            val taskSummary = com.example.util.TitleGenerator.humanizeActionTitle(rawSummary)
            val jsonRelativeSec = if (json.has("relativeSeconds") && !json.isNull("relativeSeconds")) {
                json.optLong("relativeSeconds", -1L).takeIf { it > 0 }
            } else {
                null
            }
            val relativeSec = jsonRelativeSec ?: com.example.reminder.ReminderManager.extractRelativeSeconds(originalTranscript)
            val timestamp = when {
                relativeSec != null -> System.currentTimeMillis() + (relativeSec * 1000L)
                json.has("targetTimestampMs") && !json.isNull("targetTimestampMs") -> {
                    val raw = json.getLong("targetTimestampMs")
                    if (raw in 1_000_000_000L..9_999_999_999L) raw * 1000L else raw
                }
                else -> null
            }
            val isExplicit = json.optBoolean("isExplicitDateTime", false) || relativeSec != null
            val targetQuery = json.optString("targetQuery").takeIf { it.isNotBlank() }

            DetectedReminder(
                action = action,
                taskSummary = taskSummary,
                targetTimestampMs = timestamp,
                isExplicitDateTime = isExplicit,
                targetQuery = targetQuery,
                relativeSeconds = relativeSec
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse structured reminder JSON: $rawJson", e)
            DetectedReminder(
                action = ReminderAction.CREATE,
                taskSummary = originalTranscript.take(50),
                targetTimestampMs = null
            )
        }
    }

    private fun parseErrorMessage(code: Int, responseBody: String): String {
        val baseMsg = try {
            val json = JSONObject(responseBody)
            json.optJSONObject("error")?.optString("message") ?: ""
        } catch (_: Exception) {
            ""
        }

        return when (code) {
            400 -> "Bad request (400): ${baseMsg.ifBlank { "Invalid request parameters" }}"
            401, 403 -> {
                val hint = if (baseMsg.contains("blocked", ignoreCase = true) ||
                    baseMsg.contains("disabled", ignoreCase = true) ||
                    baseMsg.contains("Generative Language", ignoreCase = true)
                ) {
                    " Ensure 'Generative Language API' is enabled in Google Cloud Console."
                } else {
                    ""
                }
                "Authentication failed ($code): ${baseMsg.ifBlank { "Invalid or unauthorized Gemini API key. Please verify your API key in Settings." }}$hint"
            }
            404 -> "Gemini model not found (404): ${baseMsg.ifBlank { "The requested model is not available. Please verify the model name (default: gemini-3.5-flash-lite)." }}"
            429 -> if (baseMsg.isNotBlank()) {
                "Gemini quota exceeded (429): $baseMsg"
            } else {
                "Gemini quota exceeded (429): Rate limit reached or quota exhausted. Quota will renew automatically."
            }
            500, 502, 503 -> "Gemini server error ($code): ${baseMsg.ifBlank { "Google AI servers temporarily experiencing high demand. Please retry shortly." }}"
            else -> "Gemini API error ($code): ${baseMsg.ifBlank { responseBody.take(120) }}"
        }
    }
}
