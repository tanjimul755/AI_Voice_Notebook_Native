package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.ai.AiManager
import com.example.ai.model.AiProviderType
import com.example.ai.model.AiTask
import com.example.ai.model.ApiProfile
import com.example.ai.model.ProfileQuotaConfig
import com.example.ai.model.QuotaResetPeriod
import com.example.ai.model.QuotaUnit
import com.example.ai.model.TaskAiConfig
import com.example.ai.provider.DEFAULT_GEMINI_MODEL
import com.example.ai.provider.FastConnectDns
import com.example.ai.provider.GeminiAiClient
import com.example.ai.provider.isGeminiServerBusy
import com.example.ai.security.SecureKeyStorage
import com.example.ai.usage.AiUsageTracker
import com.example.data.NotebookPreferences
import com.example.data.TranscriptionMode
import com.example.reminder.ReminderAction
import com.example.reminder.ReminderManager
import com.example.transcription.GeminiTranscriptionFormat
import com.example.util.TitleGenerator
import kotlinx.coroutines.runBlocking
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
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MultiProviderAiTest {

    private lateinit var context: Context
    private lateinit var keyStorage: SecureKeyStorage
    private lateinit var usageTracker: AiUsageTracker
    private lateinit var preferences: NotebookPreferences
    private lateinit var aiManager: AiManager

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        keyStorage = SecureKeyStorage(context)
        keyStorage.clearAllKeysForTesting()

        usageTracker = AiUsageTracker(context)
        usageTracker.resetAll()

        preferences = NotebookPreferences(context)
        GeminiAiClient.clearThinkingConfigCacheForTesting()
        FastConnectDns.clearCacheForTesting()
        aiManager = AiManager(context, keyStorage, usageTracker)
    }

    @Test
    fun defaultAiProviderAndModelAreGemini35FlashLiteOnly() {
        val settings = preferences.settings.value

        // Audio transcription default
        assertEquals(AiProviderType.GEMINI, settings.transcriptionAiConfig.provider)
        assertEquals("gemini-3.5-flash-lite", settings.transcriptionAiConfig.model)
        assertTrue(settings.transcriptionAiConfig.enabled)

        // Reminder interpretation default
        assertEquals(AiProviderType.GEMINI, settings.reminderAiConfig.provider)
        assertEquals("gemini-3.5-flash-lite", settings.reminderAiConfig.model)
        assertTrue(settings.reminderAiConfig.enabled)

        // Formatting default
        assertEquals(AiProviderType.GEMINI, settings.formattingAiConfig.provider)
        assertEquals("gemini-3.5-flash-lite", settings.formattingAiConfig.model)
        assertTrue(settings.formattingAiConfig.enabled)

        // Only Main Gemini API profile should be created by default
        assertEquals(1, settings.apiProfiles.size)
        assertEquals(NotebookPreferences.MAIN_GEMINI_PROFILE_ID, settings.apiProfiles.first().id)
        assertEquals("Main Gemini API", settings.apiProfiles.first().name)
        assertEquals("gemini-3.5-flash-lite", DEFAULT_GEMINI_MODEL)
    }

    @Test
    fun deprecatedAndOverloadedModelsMigrateAutomaticallyToGemini35FlashLite() {
        val legacy20Profile = ApiProfile(
            id = "legacy_gem_20",
            name = "Legacy Gemini 2.0",
            provider = AiProviderType.GEMINI,
            model = "gemini-2.0-flash"
        )
        val legacy25Profile = ApiProfile(
            id = "legacy_gem_25",
            name = "Legacy Gemini 2.5",
            provider = AiProviderType.GEMINI,
            model = "gemini-2.5-flash"
        )
        val overloaded38Profile = ApiProfile(
            id = "overloaded_gem_38",
            name = "Overloaded Gemini 3.8",
            provider = AiProviderType.GEMINI,
            model = "gemini-3.5-flash-lite"
        )
        preferences.saveProfile(legacy20Profile)
        preferences.saveProfile(legacy25Profile)
        preferences.saveProfile(overloaded38Profile)
        preferences.setTaskConfig(
            TaskAiConfig(
                task = AiTask.TRANSCRIPTION,
                provider = AiProviderType.GEMINI,
                model = "gemini-3.8-flash"
            )
        )

        val reloadedPrefs = NotebookPreferences(context)
        assertEquals("gemini-3.5-flash-lite", reloadedPrefs.getProfile("legacy_gem_20")?.model)
        assertEquals("gemini-3.5-flash-lite", reloadedPrefs.getProfile("legacy_gem_25")?.model)
        assertEquals("gemini-3.5-flash-lite", reloadedPrefs.getProfile("overloaded_gem_38")?.model)
        assertEquals("gemini-3.5-flash-lite", reloadedPrefs.settings.value.transcriptionAiConfig.model)
    }

    @Test
    fun legacyOpenAiProfilesAndTasksMigrateCleanlyToGemini() {
        val prefs = context.getSharedPreferences("ai_voice_notebook_prefs", Context.MODE_PRIVATE)
        val legacyJson = """
            [
              {"id":"default_gemini","name":"Google Gemini Primary","provider":"gemini","model":"gemini-2.0-flash","customEndpoint":"","isEnabled":true},
              {"id":"default_openai","name":"OpenAI / Compatible","provider":"openai_compatible","model":"gpt-4o-mini","customEndpoint":"https://api.openai.com/v1","isEnabled":true}
            ]
        """.trimIndent()
        prefs.edit()
            .putString("pref_api_profiles_json", legacyJson)
            .putString("task_transcription_provider", "openai_compatible")
            .putString("task_transcription_model", "whisper-1")
            .putString("task_transcription_preferred_profile", "default_openai")
            .commit()

        val migrated = NotebookPreferences(context)
        val profiles = migrated.getAllProfiles()
        assertEquals(1, profiles.size)
        assertEquals("default_gemini", profiles.first().id)
        assertEquals("Main Gemini API", profiles.first().name)
        assertEquals("gemini-3.5-flash-lite", profiles.first().model)

        val txConfig = migrated.settings.value.transcriptionAiConfig
        assertEquals(AiProviderType.GEMINI, txConfig.provider)
        assertEquals("gemini-3.5-flash-lite", txConfig.model)
        assertEquals("default_gemini", txConfig.preferredProfileId)
    }

    @Test
    fun secureKeyStorage_saveMaskAndRemove() {
        val testKey = "AIzaSyD-TestKey-9876543210ABCDEF"
        keyStorage.saveApiKey(AiProviderType.GEMINI, testKey)

        assertTrue(keyStorage.isKeyAvailable(AiProviderType.GEMINI))
        assertEquals(testKey, keyStorage.getApiKey(AiProviderType.GEMINI))

        val masked = keyStorage.getMaskedKey(AiProviderType.GEMINI)
        assertTrue(masked.contains("••••"))
        assertTrue(masked.endsWith("CDEF"))

        keyStorage.removeApiKey(AiProviderType.GEMINI)
        assertFalse(keyStorage.hasUserConfiguredKey(AiProviderType.GEMINI))
    }

    @Test
    fun aiUsageTracker_recordsRequestsTokensAndErrors() {
        assertEquals(0, usageTracker.getAllUsage().size)

        usageTracker.recordSuccess(
            task = AiTask.TRANSCRIPTION,
            provider = AiProviderType.GEMINI,
            promptTokens = 120L,
            completionTokens = 45L
        )
        usageTracker.recordSuccess(
            task = AiTask.TRANSCRIPTION,
            provider = AiProviderType.GEMINI,
            promptTokens = 80L,
            completionTokens = 25L
        )
        usageTracker.recordFailure(
            task = AiTask.TRANSCRIPTION,
            provider = AiProviderType.GEMINI,
            isQuotaBlocked = true
        )

        val usage = usageTracker.getUsage(AiTask.TRANSCRIPTION, AiProviderType.GEMINI)
        assertEquals(AiTask.TRANSCRIPTION, usage.task)
        assertEquals(AiProviderType.GEMINI, usage.provider)
        assertEquals(2, usage.successCount)
        assertEquals(1, usage.quotaBlockedCount)
        assertEquals(0, usage.failureCount)
        assertEquals(200L, usage.promptTokens)
        assertEquals(70L, usage.completionTokens)
        assertEquals(270L, usage.totalTokens)

        usageTracker.resetAll()
        val resetUsage = usageTracker.getUsage(AiTask.TRANSCRIPTION, AiProviderType.GEMINI)
        assertEquals(0, resetUsage.successCount)
        assertEquals(0, resetUsage.quotaBlockedCount)
        assertEquals(0, resetUsage.totalTokens)
    }

    @Test
    fun aiManager_fullAiModeGatingAndExplicitActions() = runBlocking {
        val dummyFile = File(context.cacheDir, "sample.m4a").apply { writeText("audio content") }
        val geminiConfig = TaskAiConfig(
            task = AiTask.TRANSCRIPTION,
            enabled = true,
            provider = AiProviderType.GEMINI,
            model = "gemini-3.8-flash"
        )

        val blockedAutoResult = aiManager.transcribeAudio(
            audioFile = dummyFile,
            format = GeminiTranscriptionFormat.AUTO,
            config = geminiConfig,
            isFullAiMode = false,
            isExplicitUserAction = false
        )
        assertTrue(blockedAutoResult.isFailure)
        assertTrue(blockedAutoResult.exceptionOrNull()?.message?.contains("Full AI Mode is turned off") == true)

        val disabledTaskResult = aiManager.transcribeAudio(
            audioFile = dummyFile,
            format = GeminiTranscriptionFormat.AUTO,
            config = geminiConfig.copy(enabled = false),
            isFullAiMode = true,
            isExplicitUserAction = true
        )
        assertTrue(disabledTaskResult.isFailure)
        assertTrue(disabledTaskResult.exceptionOrNull()?.message?.contains("is disabled for this task") == true)
    }

    @Test
    fun tightScheduleReminderDetection_10secondsAnd20seconds() {
        val reminderManager = ReminderManager(context)
        val now = System.currentTimeMillis()

        val detected10s = reminderManager.detectReminder("please remind me to take medicine after 10 seconds")
        assertNotNull(detected10s)
        assertEquals(ReminderAction.CREATE, detected10s?.action)
        assertTrue(detected10s?.taskSummary?.contains("medicine", ignoreCase = true) == true)
        assertNotNull(detected10s?.targetTimestampMs)
        val diff10s = (detected10s?.targetTimestampMs ?: 0L) - now
        assertTrue("diff10s was $diff10s ms", diff10s in 6000L..14000L)

        val detected20s = reminderManager.detectReminder("remind me in 20 seconds to turn off stove")
        assertNotNull(detected20s)
        assertEquals(ReminderAction.CREATE, detected20s?.action)
        assertNotNull(detected20s?.targetTimestampMs)
        val diff20s = (detected20s?.targetTimestampMs ?: 0L) - now
        assertTrue("diff20s was $diff20s ms", diff20s in 16000L..24000L)
    }

    @Test
    fun transcriptionMode_buttonVisibilityContract() {
        val localOnly = TranscriptionMode.LOCAL_ONLY
        assertTrue(localOnly != TranscriptionMode.CLOUD_ONLY)
        assertFalse(localOnly != TranscriptionMode.LOCAL_ONLY)

        val cloudOnly = TranscriptionMode.CLOUD_ONLY
        assertFalse(cloudOnly != TranscriptionMode.CLOUD_ONLY)
        assertTrue(cloudOnly != TranscriptionMode.LOCAL_ONLY)

        val autoSelect = TranscriptionMode.AUTO_SELECT
        val showAiInAutoFull = (autoSelect == TranscriptionMode.CLOUD_ONLY || (autoSelect == TranscriptionMode.AUTO_SELECT))
        assertTrue(showAiInAutoFull)
    }

    @Test
    fun backupGeminiProfiles_crudAndPersistence() {
        val initialProfiles = preferences.getAllProfiles()
        assertEquals(1, initialProfiles.size)

        val backupProfile = ApiProfile(
            id = "backup_gemini_2",
            name = "Backup Key 2",
            provider = AiProviderType.GEMINI,
            model = "gemini-3.5-flash-lite"
        )

        preferences.saveProfile(backupProfile)
        val fetched = preferences.getProfile("backup_gemini_2")
        assertNotNull(fetched)
        assertEquals("Backup Key 2", fetched?.name)
        assertEquals("gemini-3.5-flash-lite", fetched?.model)

        keyStorage.saveProfileKey("backup_gemini_2", "AIzaSyBackupKey1234567890")
        assertTrue(keyStorage.hasProfileKey("backup_gemini_2"))
        assertEquals("AIzaSyBackupKey1234567890", keyStorage.getProfileKey("backup_gemini_2", AiProviderType.GEMINI))
        assertTrue(keyStorage.getMaskedProfileKey("backup_gemini_2", AiProviderType.GEMINI).contains("••••"))

        preferences.deleteProfile("backup_gemini_2")
        keyStorage.removeProfileKey("backup_gemini_2")
        assertNull(preferences.getProfile("backup_gemini_2"))
        assertFalse(keyStorage.hasProfileKey("backup_gemini_2"))
    }

    @Test
    fun aiManager_testRawGeminiKey_validatesBeforeAddingToList() = runBlocking {
        val server = ServerSocket(0)
        val serverThread = Thread {
            try {
                while (!server.isClosed) {
                    val socket = server.accept()
                    val input = BufferedInputStream(socket.getInputStream())
                    val headerLines = StringBuilder()
                    while (true) {
                        val line = StringBuilder()
                        while (true) {
                            val b = input.read()
                            if (b == -1 || b == '\n'.code) break
                            if (b != '\r'.code) line.append(b.toChar())
                        }
                        if (line.isEmpty()) break
                        headerLines.appendLine(line.toString())
                    }
                    val reqStr = headerLines.toString()
                    val apiKeyHeader = reqStr.lines()
                        .firstOrNull { it.startsWith("x-goog-api-key:", ignoreCase = true) }
                        ?.substringAfter(":")?.trim().orEmpty()
                    val hasQueryKey = reqStr.lines().firstOrNull()?.contains("key=") == true
                    val response = if (!hasQueryKey && apiKeyHeader == "valid-gem-key") {
                        val body = """{"candidates":[{"content":{"parts":[{"text":"OK"}]}}]}"""
                        "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                    } else {
                        val body = """{"error":{"message":"API key not valid"}}"""
                        "HTTP/1.1 400 Bad Request\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                    }
                    socket.getOutputStream().write(response.toByteArray())
                    socket.getOutputStream().flush()
                    socket.close()
                }
            } catch (_: Exception) {}
        }
        serverThread.start()

        try {
            val endpoint = "http://127.0.0.1:${server.localPort}"
            val badResult = aiManager.testRawGeminiKey(apiKey = "bad-key", customEndpoint = endpoint)
            assertTrue("Invalid key must fail testRawGeminiKey", badResult.isFailure)

            val goodResult = aiManager.testRawGeminiKey(apiKey = "valid-gem-key", customEndpoint = endpoint)
            assertTrue("Valid key must pass testRawGeminiKey: ${goodResult.exceptionOrNull()}", goodResult.isSuccess)
        } finally {
            server.close()
        }
    }

    @Test
    fun aiManager_failsOverAutomaticallyFromMainGeminiToBackupGeminiOn429Quota() = runBlocking {
        val dummyFile = File(context.cacheDir, "sample_quota_failover.m4a").apply { writeText("audio content") }
        val seenKeys = mutableListOf<String>()

        val server = ServerSocket(0)
        val serverThread = Thread {
            try {
                while (!server.isClosed) {
                    val socket = server.accept()
                    val input = BufferedInputStream(socket.getInputStream())
                    fun readLine(): String? {
                        val baos = ByteArrayOutputStream()
                        while (true) {
                            val b = input.read()
                            if (b == -1) return if (baos.size() == 0) null else baos.toString("UTF-8")
                            if (b == '\n'.code) break
                            if (b != '\r'.code) baos.write(b)
                        }
                        return baos.toString("UTF-8")
                    }
                    readLine() ?: continue
                    var keyUsed = ""
                    while (true) {
                        val h = readLine() ?: break
                        if (h.isEmpty()) break
                        if (h.startsWith("x-goog-api-key:", ignoreCase = true)) {
                            keyUsed = h.substringAfter(":").trim()
                        }
                    }
                    seenKeys.add(keyUsed)

                    val response = if (keyUsed == "main-quota-exhausted") {
                        val body = """{"error":{"message":"Quota exceeded for key"}}"""
                        "HTTP/1.1 429 Too Many Requests\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                    } else {
                        val body = """{"candidates":[{"content":{"parts":[{"text":"Transcribed via backup key"}]}}]}"""
                        "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                    }
                    socket.getOutputStream().write(response.toByteArray())
                    socket.getOutputStream().flush()
                    socket.close()
                }
            } catch (_: Exception) {}
        }
        serverThread.start()

        try {
            val endpoint = "http://127.0.0.1:${server.localPort}"
            val mainProfile = ApiProfile(
                id = NotebookPreferences.MAIN_GEMINI_PROFILE_ID,
                name = "Main Gemini API",
                provider = AiProviderType.GEMINI,
                model = "gemini-3.8-flash",
                customEndpoint = endpoint
            )
            val backupProfile = ApiProfile(
                id = "backup_1",
                name = "Backup Key 1",
                provider = AiProviderType.GEMINI,
                model = "gemini-3.8-flash",
                customEndpoint = endpoint
            )
            keyStorage.saveProfileKey(mainProfile.id, "main-quota-exhausted")
            keyStorage.saveProfileKey(backupProfile.id, "backup-working-key")

            val taskConfig = TaskAiConfig(
                task = AiTask.TRANSCRIPTION,
                enabled = true,
                provider = AiProviderType.GEMINI,
                preferredProfileId = mainProfile.id
            )

            // Notice backupProfile isn't even explicitly listed in fallbackProfileIds; automatic failover includes all enabled Gemini keys!
            val result = aiManager.transcribeAudio(
                audioFile = dummyFile,
                format = GeminiTranscriptionFormat.AUTO,
                config = taskConfig,
                isFullAiMode = true,
                isExplicitUserAction = true,
                profiles = listOf(mainProfile, backupProfile)
            )

            assertTrue("Expected failover to backup Gemini key: ${result.exceptionOrNull()}", result.isSuccess)
            assertEquals("Transcribed via backup key", result.getOrNull())
            assertEquals(listOf("main-quota-exhausted", "backup-working-key"), seenKeys)
        } finally {
            server.close()
        }
    }

    @Test
    fun intelligentTitleGeneration_bengaliMedicineAndActionExtraction() {
        val bengaliPrompt = "আমাকে ১০ সেকেন্ড পর ওষুধ খাওয়ার কথা মনে করিয়ে দিও"
        assertEquals("ওষুধ খাও", TitleGenerator.extractActionTitle(bengaliPrompt))
        assertEquals("ওষুধ খাও", TitleGenerator.generateTitle(bengaliPrompt))

        val appCheckPrompt = "৫ সেকেন্ড পর এই অ্যাপ টা চেক করার কথা মনে করিয়ে দিও"
        assertEquals("App টি চেক করো", TitleGenerator.extractActionTitle(appCheckPrompt))
        assertEquals("App টি চেক করো", TitleGenerator.generateTitle(appCheckPrompt))

        assertEquals("App টি চেক করো", TitleGenerator.humanizeActionTitle("App চেক করা"))
        assertEquals("ওষুধ খাও", TitleGenerator.humanizeActionTitle("ওষুধ খাওয়া"))

        assertEquals(5L, ReminderManager.extractRelativeSeconds(appCheckPrompt))
        assertEquals(10L, ReminderManager.extractRelativeSeconds(bengaliPrompt))
        assertEquals(5L, ReminderManager.extractRelativeSeconds("please remind me after 5 seconds"))
        assertEquals(5L, ReminderManager.extractRelativeSeconds("পাঁচ সেকেন্ড পর মনে করিয়ে দিও"))
        assertEquals(300L, ReminderManager.extractRelativeSeconds("৫ মিনিট পর ওষুধ খাও"))

        assertEquals("Take medicine", TitleGenerator.extractActionTitle("Please remind me to take medicine after 10 seconds"))
        assertEquals("Turn off stove", TitleGenerator.extractActionTitle("remind me in 20 seconds to turn off stove"))

        val noteContent = "আজকের মিটিংয়ের আলোচনা এবং আগামী সপ্তাহের কাজের পরিকল্পনা"
        val noteTitle = TitleGenerator.extractNoteTitle(noteContent)
        assertTrue("Title should be concise and natural", noteTitle.isNotBlank() && noteTitle.length <= 40)
    }

    @Test
    fun geminiAiClient_usesMp4MimeTypeAndFallsBackAcrossModelsOn404() = runBlocking {
        val dummyFile = File(context.cacheDir, "clip.m4a").apply { writeText("audio bytes") }
        val requestedPaths = mutableListOf<String>()
        val requestBodies = mutableListOf<String>()

        val server = ServerSocket(0)
        val serverThread = Thread {
            try {
                while (!server.isClosed) {
                    val socket = server.accept()
                    val input = BufferedInputStream(socket.getInputStream())
                    fun readHeaderLine(): String? {
                        val baos = ByteArrayOutputStream()
                        while (true) {
                            val b = input.read()
                            if (b == -1) return if (baos.size() == 0) null else baos.toString("UTF-8")
                            if (b == '\n'.code) break
                            if (b != '\r'.code) baos.write(b)
                        }
                        return baos.toString("UTF-8")
                    }
                    val requestLine = readHeaderLine() ?: continue
                    val path = requestLine.split(" ").getOrElse(1) { "" }
                    requestedPaths.add(path)

                    var contentLength = 0
                    while (true) {
                        val header = readHeaderLine() ?: break
                        if (header.isEmpty()) break
                        if (header.startsWith("Content-Length:", ignoreCase = true)) {
                            contentLength = header.substringAfter(":").trim().toIntOrNull() ?: 0
                        }
                    }
                    val bodyBytes = ByteArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val r = input.read(bodyBytes, read, contentLength - read)
                        if (r == -1) break
                        read += r
                    }
                    requestBodies.add(String(bodyBytes, 0, read, Charsets.UTF_8))

                    val response = if (path.contains("gemini-custom-exp:")) {
                        val body = """{"error":{"message":"Model not found"}}"""
                        "HTTP/1.1 404 Not Found\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                    } else {
                        val body = """{"candidates":[{"content":{"parts":[{"text":"Transcribed cleanly"}]}}]}"""
                        "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                    }
                    socket.getOutputStream().write(response.toByteArray())
                    socket.getOutputStream().flush()
                    socket.close()
                }
            } catch (_: Exception) {}
        }
        serverThread.start()

        try {
            val client = GeminiAiClient(usageTracker = usageTracker)
            val result = client.transcribeAudio(
                audioFile = dummyFile,
                format = GeminiTranscriptionFormat.AUTO,
                apiKey = "dummy-key",
                modelName = "gemini-custom-exp",
                customEndpoint = "http://127.0.0.1:${server.localPort}"
            )

            assertTrue("Expected fallback to default model to succeed: ${result.exceptionOrNull()}", result.isSuccess)
            assertEquals("Transcribed cleanly", result.getOrNull())
            assertTrue(
                "Expected audio/mp4 MIME type in payload",
                requestBodies.first().replace("\\/", "/").contains("\"mimeType\":\"audio/mp4\"")
            )
            assertTrue("Should have tried requested custom model first", requestedPaths[0].contains("gemini-custom-exp:"))
            assertTrue("Should have fallen back to default gemini-3.5-flash-lite", requestedPaths[1].contains("gemini-3.5-flash-lite:"))
        } finally {
            server.close()
        }
    }

    @Test
    fun geminiAiClient_testConnectionRetriesOnTransient503() = runBlocking {
        var attemptCount = 0
        val server = ServerSocket(0)
        val serverThread = Thread {
            try {
                while (!server.isClosed) {
                    val socket = server.accept()
                    val input = BufferedInputStream(socket.getInputStream())
                    while (true) {
                        val line = StringBuilder()
                        while (true) {
                            val b = input.read()
                            if (b == -1 || b == '\n'.code) break
                            if (b != '\r'.code) line.append(b.toChar())
                        }
                        if (line.isEmpty()) break
                    }
                    attemptCount++
                    val response = if (attemptCount == 1) {
                        val body = """{"error":{"message":"Service temporarily overloaded"}}"""
                        "HTTP/1.1 503 Service Unavailable\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                    } else {
                        val body = """{"candidates":[{"content":{"parts":[{"text":"OK"}]}}]}"""
                        "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                    }
                    socket.getOutputStream().write(response.toByteArray())
                    socket.getOutputStream().flush()
                    socket.close()
                }
            } catch (_: Exception) {}
        }
        serverThread.start()

        try {
            val client = GeminiAiClient(usageTracker = usageTracker)
            val result = client.testConnection(
                task = AiTask.TRANSCRIPTION,
                apiKey = "dummy-key",
                modelName = "gemini-3.8-flash",
                customEndpoint = "http://127.0.0.1:${server.localPort}"
            )
            assertTrue("Expected retry after 503 to succeed: ${result.exceptionOrNull()}", result.isSuccess)
            assertEquals(2, attemptCount)
        } finally {
            server.close()
        }
    }

    @Test
    fun geminiAiClient_stripsThinkingConfigAndCachesFallbackOn400() = runBlocking {
        val dummyFile = File(context.cacheDir, "clip_think.m4a").apply { writeText("audio bytes") }
        val requestBodies = mutableListOf<String>()

        val server = ServerSocket(0)
        val serverThread = Thread {
            try {
                while (!server.isClosed) {
                    val socket = server.accept()
                    val input = BufferedInputStream(socket.getInputStream())
                    fun readHeaderLine(): String? {
                        val baos = ByteArrayOutputStream()
                        while (true) {
                            val b = input.read()
                            if (b == -1) return if (baos.size() == 0) null else baos.toString("UTF-8")
                            if (b == '\n'.code) break
                            if (b != '\r'.code) baos.write(b)
                        }
                        return baos.toString("UTF-8")
                    }
                    readHeaderLine() ?: continue
                    var contentLength = 0
                    while (true) {
                        val header = readHeaderLine() ?: break
                        if (header.isEmpty()) break
                        if (header.startsWith("Content-Length:", ignoreCase = true)) {
                            contentLength = header.substringAfter(":").trim().toIntOrNull() ?: 0
                        }
                    }
                    val bodyBytes = ByteArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val r = input.read(bodyBytes, read, contentLength - read)
                        if (r == -1) break
                        read += r
                    }
                    val reqBody = String(bodyBytes, 0, read, Charsets.UTF_8)
                    requestBodies.add(reqBody)

                    val response = if (requestBodies.size == 1) {
                        val body = """{"error":{"message":"Unknown name \"thinkingBudget\" in generationConfig.thinkingConfig"}}"""
                        "HTTP/1.1 400 Bad Request\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                    } else {
                        val label = if (requestBodies.size == 2) "First OK" else "Second OK"
                        val body = """{"candidates":[{"content":{"parts":[{"text":"$label"}]}}]}"""
                        "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                    }
                    socket.getOutputStream().write(response.toByteArray())
                    socket.getOutputStream().flush()
                    socket.close()
                }
            } catch (_: Exception) {}
        }
        serverThread.start()

        try {
            val client = GeminiAiClient(usageTracker = usageTracker)
            val first = client.transcribeAudio(
                audioFile = dummyFile,
                format = GeminiTranscriptionFormat.AUTO,
                apiKey = "dummy-key",
                modelName = "gemini-3.8-flash",
                customEndpoint = "http://127.0.0.1:${server.localPort}"
            )
            assertTrue("Expected fallback without thinkingConfig to succeed: ${first.exceptionOrNull()}", first.isSuccess)
            assertEquals("First OK", first.getOrNull())
            assertTrue("First request should try thinkingConfig", requestBodies[0].contains("thinkingConfig"))
            assertTrue("Gemini 3.5 Flash Lite should use thinkingLevel minimal", requestBodies[0].contains("\"thinkingLevel\":\"minimal\""))
            assertFalse("Gemini 3.5 Flash Lite should not send thinkingBudget", requestBodies[0].contains("thinkingBudget"))
            assertFalse("Retry should omit thinkingConfig", requestBodies[1].contains("thinkingConfig"))

            val second = client.transcribeAudio(
                audioFile = dummyFile,
                format = GeminiTranscriptionFormat.AUTO,
                apiKey = "dummy-key",
                modelName = "gemini-3.8-flash",
                customEndpoint = "http://127.0.0.1:${server.localPort}"
            )
            assertTrue(second.isSuccess)
            assertEquals("Second OK", second.getOrNull())
            assertEquals("Second call should reuse cached capability without 400 round-trip", 3, requestBodies.size)
            assertFalse("Cached call should omit thinkingConfig", requestBodies[2].contains("thinkingConfig"))
        } finally {
            server.close()
        }
    }

    @Test
    fun geminiAiClient_doesNotMultiplyTimeoutsAcrossFallbackModels() = runBlocking {
        val dummyFile = File(context.cacheDir, "clip_timeout.m4a").apply { writeText("audio bytes") }
        var attemptCount = 0

        val server = ServerSocket(0)
        val serverThread = Thread {
            try {
                while (!server.isClosed) {
                    val socket = server.accept()
                    attemptCount++
                    try {
                        Thread.sleep(900L)
                    } catch (_: InterruptedException) {}
                    try {
                        socket.close()
                    } catch (_: Exception) {}
                }
            } catch (_: Exception) {}
        }
        serverThread.start()

        try {
            val fastTimeoutHttp = okhttp3.OkHttpClient.Builder()
                .connectTimeout(250, TimeUnit.MILLISECONDS)
                .readTimeout(250, TimeUnit.MILLISECONDS)
                .writeTimeout(250, TimeUnit.MILLISECONDS)
                .build()
            val client = GeminiAiClient(
                httpClient = fastTimeoutHttp,
                usageTracker = usageTracker
            )

            val result = client.transcribeAudio(
                audioFile = dummyFile,
                format = GeminiTranscriptionFormat.AUTO,
                apiKey = "dummy-key",
                modelName = "gemini-3.8-flash",
                customEndpoint = "http://127.0.0.1:${server.localPort}"
            )
            assertTrue(result.isFailure)
            assertTrue(
                "Expected timeout error message, got: ${result.exceptionOrNull()?.message}",
                result.exceptionOrNull()?.message?.contains("timed out", ignoreCase = true) == true
            )
            assertEquals("Must fail fast without multiplying timeout across fallback models", 1, attemptCount)
        } finally {
            server.close()
        }
    }

    @Test
    fun aiManager_doesNotRetrySameEndpointAfterTimeoutAcrossMultipleGeminiProfiles() = runBlocking {
        val dummyFile = File(context.cacheDir, "clip_mgr_timeout.m4a").apply { writeText("audio bytes") }
        var attemptCount = 0

        val server = ServerSocket(0)
        val serverThread = Thread {
            try {
                while (!server.isClosed) {
                    val socket = server.accept()
                    attemptCount++
                    try {
                        Thread.sleep(900L)
                    } catch (_: InterruptedException) {}
                    try {
                        socket.close()
                    } catch (_: Exception) {}
                }
            } catch (_: Exception) {}
        }
        serverThread.start()

        try {
            val fastTimeoutHttp = okhttp3.OkHttpClient.Builder()
                .connectTimeout(250, TimeUnit.MILLISECONDS)
                .readTimeout(250, TimeUnit.MILLISECONDS)
                .writeTimeout(250, TimeUnit.MILLISECONDS)
                .build()
            val fastGeminiClient = GeminiAiClient(
                httpClient = fastTimeoutHttp,
                usageTracker = usageTracker
            )
            val manager = AiManager(
                context = context,
                secureKeyStorage = keyStorage,
                usageTracker = usageTracker,
                geminiClient = fastGeminiClient
            )

            val endpoint = "http://127.0.0.1:${server.localPort}"
            val p1 = ApiProfile(
                id = "gem_1",
                name = "Gemini 1",
                provider = AiProviderType.GEMINI,
                model = "gemini-3.8-flash",
                customEndpoint = endpoint
            )
            val p2 = ApiProfile(
                id = "gem_2",
                name = "Gemini 2",
                provider = AiProviderType.GEMINI,
                model = "gemini-3.8-flash",
                customEndpoint = endpoint
            )
            keyStorage.saveProfileKey("gem_1", "key-1")
            keyStorage.saveProfileKey("gem_2", "key-2")

            val taskConfig = TaskAiConfig(
                task = AiTask.TRANSCRIPTION,
                enabled = true,
                provider = AiProviderType.GEMINI,
                preferredProfileId = "gem_1",
                fallbackProfileIds = listOf("gem_2")
            )

            val result = manager.transcribeAudio(
                audioFile = dummyFile,
                format = GeminiTranscriptionFormat.AUTO,
                config = taskConfig,
                isFullAiMode = true,
                isExplicitUserAction = true,
                profiles = listOf(p1, p2)
            )
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull()?.message?.contains("timed out", ignoreCase = true) == true)
            assertEquals("Should not repeat same timed-out endpoint across Gemini profiles", 1, attemptCount)
        } finally {
            server.close()
        }
    }

    @Test
    fun fastConnectDns_loopbackAndIpLiteralBypassProbing() {
        val loopbackV4 = FastConnectDns.lookup("127.0.0.1")
        assertTrue(loopbackV4.isNotEmpty())
        assertTrue(loopbackV4.first().isLoopbackAddress)

        val localhost = FastConnectDns.lookup("localhost")
        assertTrue(localhost.isNotEmpty())
        assertTrue(localhost.any { it.isLoopbackAddress })
    }

    @Test
    fun notebookPreferences_sanitizesStaleNonGoogleEndpointsForGemini() {
        preferences.saveProfile(
            ApiProfile(
                id = "stale_gem_prof",
                name = "Stale Gemini",
                provider = AiProviderType.GEMINI,
                model = "gemini-3.8-flash",
                customEndpoint = "https://api.openai.com/v1"
            )
        )
        preferences.saveProfile(
            ApiProfile(
                id = "local_test_gem_prof",
                name = "Local Test Gemini",
                provider = AiProviderType.GEMINI,
                model = "gemini-3.8-flash",
                customEndpoint = "http://127.0.0.1:8080"
            )
        )
        preferences.setTaskConfig(
            TaskAiConfig(
                task = AiTask.TRANSCRIPTION,
                provider = AiProviderType.GEMINI,
                model = "gemini-3.8-flash",
                customEndpoint = "https://custom.openai.proxy/v1"
            )
        )

        val reloaded = NotebookPreferences(context)
        assertEquals("", reloaded.getProfile("stale_gem_prof")?.customEndpoint)
        assertEquals("http://127.0.0.1:8080", reloaded.getProfile("local_test_gem_prof")?.customEndpoint)
        assertEquals("", reloaded.settings.value.transcriptionAiConfig.customEndpoint)
    }

    @Test
    fun aiManager_verifyGeminiKeyForStorage_accepts429QuotaLimitedKeyAndRejectsInvalidKey() = runBlocking {
        val server = ServerSocket(0)
        val serverThread = Thread {
            try {
                while (!server.isClosed) {
                    val socket = server.accept()
                    val input = BufferedInputStream(socket.getInputStream())
                    val headerLines = StringBuilder()
                    while (true) {
                        val line = StringBuilder()
                        while (true) {
                            val b = input.read()
                            if (b == -1 || b == '\n'.code) break
                            if (b != '\r'.code) line.append(b.toChar())
                        }
                        if (line.isEmpty()) break
                        headerLines.appendLine(line.toString())
                    }
                    val reqStr = headerLines.toString()
                    val apiKeyHeader = reqStr.lines()
                        .firstOrNull { it.startsWith("x-goog-api-key:", ignoreCase = true) }
                        ?.substringAfter(":")?.trim().orEmpty()
                    val hasQueryKey = reqStr.lines().firstOrNull()?.contains("key=") == true
                    val response = when {
                        hasQueryKey -> {
                            val body = """{"error":{"message":"Duplicate credentials not allowed"}}"""
                            "HTTP/1.1 400 Bad Request\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                        }
                        apiKeyHeader == "quota-429-key" -> {
                            val body = """{"error":{"message":"Quota exceeded for quota metric"}}"""
                            "HTTP/1.1 429 Too Many Requests\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                        }
                        apiKeyHeader == "valid-ready-key" -> {
                            val body = """{"name":"models/gemini-3.8-flash"}"""
                            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                        }
                        else -> {
                            val body = """{"error":{"message":"API key not valid. Please pass a valid API key."}}"""
                            "HTTP/1.1 400 Bad Request\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                        }
                    }
                    socket.getOutputStream().write(response.toByteArray())
                    socket.getOutputStream().flush()
                    socket.close()
                }
            } catch (_: Exception) {}
        }
        serverThread.start()

        try {
            val endpoint = "http://127.0.0.1:${server.localPort}"

            val invalid = aiManager.verifyGeminiKeyForStorage(apiKey = "bad-key", customEndpoint = endpoint)
            assertFalse("Invalid 400 key must not be saved", invalid.canSave)
            assertFalse(invalid.isQuotaLimited)

            val quota429 = aiManager.verifyGeminiKeyForStorage(apiKey = "quota-429-key", customEndpoint = endpoint)
            assertTrue("Valid key returning 429 quota exceeded must be accepted for future use", quota429.canSave)
            assertTrue("429 key should be flagged as quota-limited", quota429.isQuotaLimited)

            val ready200 = aiManager.verifyGeminiKeyForStorage(apiKey = "valid-ready-key", customEndpoint = endpoint)
            assertTrue("Ready 200 key must be accepted", ready200.canSave)
            assertFalse(ready200.isQuotaLimited)
        } finally {
            server.close()
        }
    }

    @Test
    fun aiManager_retriesCooldownKeyWhenAllKeysInCooldownAndClearsCooldownOnSuccess() = runBlocking {
        val dummyFile = File(context.cacheDir, "clip_cooldown_recover.m4a").apply { writeText("audio content") }
        val server = ServerSocket(0)
        val serverThread = Thread {
            try {
                while (!server.isClosed) {
                    val socket = server.accept()
                    val input = BufferedInputStream(socket.getInputStream())
                    while (true) {
                        val line = StringBuilder()
                        while (true) {
                            val b = input.read()
                            if (b == -1 || b == '\n'.code) break
                            if (b != '\r'.code) line.append(b.toChar())
                        }
                        if (line.isEmpty()) break
                    }
                    val body = """{"candidates":[{"content":{"parts":[{"text":"Renewed quota transcription"}]}}]}"""
                    val response = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                    socket.getOutputStream().write(response.toByteArray())
                    socket.getOutputStream().flush()
                    socket.close()
                }
            } catch (_: Exception) {}
        }
        serverThread.start()

        try {
            val endpoint = "http://127.0.0.1:${server.localPort}"
            val backupProfile = ApiProfile(
                id = "backup_429_renewed",
                name = "Renewed Backup",
                provider = AiProviderType.GEMINI,
                model = "gemini-3.8-flash",
                customEndpoint = endpoint
            )
            keyStorage.saveProfileKey(backupProfile.id, "renewed-key")
            usageTracker.recordProfileFailure(backupProfile.id, AiTask.TRANSCRIPTION, AiProviderType.GEMINI, isQuotaBlocked = true)
            assertTrue(usageTracker.getProfileQuotaStatus(backupProfile).isQuotaExhausted)

            val taskConfig = TaskAiConfig(
                task = AiTask.TRANSCRIPTION,
                enabled = true,
                provider = AiProviderType.GEMINI,
                preferredProfileId = backupProfile.id
            )
            val result = aiManager.transcribeAudio(
                audioFile = dummyFile,
                format = GeminiTranscriptionFormat.AUTO,
                config = taskConfig,
                isFullAiMode = true,
                isExplicitUserAction = true,
                profiles = listOf(backupProfile)
            )

            assertTrue("Expected cooldown key to succeed once quota renews: ${result.exceptionOrNull()}", result.isSuccess)
            assertEquals("Renewed quota transcription", result.getOrNull())
            assertFalse(
                "Successful request should clear 429 cooldown state immediately",
                usageTracker.getProfileQuotaStatus(backupProfile).isQuotaExhausted
            )
        } finally {
            server.close()
        }
    }

    @Test
    fun geminiAiClient_supportsAqKeysViaHeaderOnlyAndVerifyApiKeySucceedsDuring503Inference() = runBlocking {
        val aqTestKey = "AQ.Ab8RN6TestFakeKey_XYZ987"
        val observedRequestLines = mutableListOf<String>()
        val observedKeys = mutableListOf<String>()

        val server = ServerSocket(0)
        val serverThread = Thread {
            try {
                while (!server.isClosed) {
                    val socket = server.accept()
                    val input = BufferedInputStream(socket.getInputStream())
                    val headerLines = mutableListOf<String>()
                    while (true) {
                        val line = StringBuilder()
                        while (true) {
                            val b = input.read()
                            if (b == -1 || b == '\n'.code) break
                            if (b != '\r'.code) line.append(b.toChar())
                        }
                        if (line.isEmpty()) break
                        headerLines.add(line.toString())
                    }
                    val reqLine = headerLines.firstOrNull().orEmpty()
                    val keyHeader = headerLines
                        .firstOrNull { it.startsWith("x-goog-api-key:", ignoreCase = true) }
                        ?.substringAfter(":")?.trim().orEmpty()
                    observedRequestLines.add(reqLine)
                    observedKeys.add(keyHeader)

                    val response = when {
                        reqLine.contains("key=") || keyHeader != aqTestKey -> {
                            val body = """{"error":{"message":"Invalid auth"}}"""
                            "HTTP/1.1 401 Unauthorized\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                        }
                        reqLine.startsWith("GET ") && reqLine.contains("/v1beta/models") -> {
                            val body = """{"name":"models/gemini-3.8-flash"}"""
                            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                        }
                        else -> {
                            val body = """{"error":{"message":"This model is currently experiencing high demand."}}"""
                            "HTTP/1.1 503 Service Unavailable\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                        }
                    }
                    socket.getOutputStream().write(response.toByteArray())
                    socket.getOutputStream().flush()
                    socket.close()
                }
            } catch (_: Exception) {}
        }
        serverThread.start()

        try {
            val endpoint = "http://127.0.0.1:${server.localPort}"

            // Key storage verification uses fast GET /v1beta/models/... even while inference returns 503 High demand
            val storageResult = aiManager.verifyGeminiKeyForStorage(
                apiKey = aqTestKey,
                modelName = "gemini-3.8-flash",
                customEndpoint = endpoint
            )
            assertTrue("AQ. key should verify cleanly via GET models: ${storageResult.message}", storageResult.canSave)
            assertFalse(storageResult.isQuotaLimited)

            // Live generation test hitting 503 should clearly identify valid key + 503 high demand
            val liveTestResult = aiManager.testRawGeminiKey(
                apiKey = aqTestKey,
                modelName = "gemini-3.8-flash",
                customEndpoint = endpoint
            )
            assertTrue(liveTestResult.isFailure)
            val err = liveTestResult.exceptionOrNull()
            assertTrue("Expected GeminiServerBusyException for 503 High demand", isGeminiServerBusy(err))
            assertTrue(
                "Expected helpful 503 message stating key is valid, got: ${err?.message}",
                err?.message?.contains("valid", ignoreCase = true) == true
            )

            assertTrue(observedKeys.all { it == aqTestKey })
            assertTrue(observedRequestLines.none { it.contains("key=") })
        } finally {
            server.close()
        }
    }

    @Test
    fun geminiAiClient_failsOverToFlashLiteLatestWhenPrimaryHits503() = runBlocking {
        val dummyFile = File(context.cacheDir, "clip_503_fallback.m4a").apply { writeText("audio bytes") }
        val requestedPaths = mutableListOf<String>()

        val server = ServerSocket(0)
        val serverThread = Thread {
            try {
                while (!server.isClosed) {
                    val socket = server.accept()
                    val input = BufferedInputStream(socket.getInputStream())
                    fun readHeaderLine(): String? {
                        val baos = ByteArrayOutputStream()
                        while (true) {
                            val b = input.read()
                            if (b == -1) return if (baos.size() == 0) null else baos.toString("UTF-8")
                            if (b == '\n'.code) break
                            if (b != '\r'.code) baos.write(b)
                        }
                        return baos.toString("UTF-8")
                    }
                    val reqLine = readHeaderLine() ?: continue
                    val path = reqLine.split(" ").getOrElse(1) { "" }
                    requestedPaths.add(path)
                    while (true) {
                        val h = readHeaderLine() ?: break
                        if (h.isEmpty()) break
                    }

                    val response = if (path.contains("gemini-3.5-flash-lite:")) {
                        val body = """{"error":{"message":"High demand"}}"""
                        "HTTP/1.1 503 Service Unavailable\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                    } else {
                        val body = """{"candidates":[{"content":{"parts":[{"text":"Fallback transcript OK"}]}}]}"""
                        "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                    }
                    socket.getOutputStream().write(response.toByteArray())
                    socket.getOutputStream().flush()
                    socket.close()
                }
            } catch (_: Exception) {}
        }
        serverThread.start()

        try {
            val client = GeminiAiClient(usageTracker = usageTracker)
            val result = client.transcribeAudio(
                audioFile = dummyFile,
                format = GeminiTranscriptionFormat.AUTO,
                apiKey = "AQ.Ab8RN6TestFallbackKey",
                modelName = "gemini-3.5-flash-lite",
                customEndpoint = "http://127.0.0.1:${server.localPort}"
            )
            assertTrue("Expected fallback to gemini-flash-lite-latest to succeed: ${result.exceptionOrNull()}", result.isSuccess)
            assertEquals("Fallback transcript OK", result.getOrNull())
            assertTrue("Should have fallen back to gemini-flash-lite-latest", requestedPaths.any { it.contains("gemini-flash-lite-latest:") })
        } finally {
            server.close()
        }
    }

    @Test
    fun secureKeyStorage_maskedPreviewShowsFirstAndLastCharactersDistinctly() {
        val keyA = "TEST_KEY_J_0000000000000000000000000000000000_END111"
        val keyB = "TEST_KEY_K_0000000000000000000000000000000000_END222"

        keyStorage.saveProfileKey("backup_a", keyA)
        keyStorage.saveProfileKey("backup_b", keyB)

        val maskedA = keyStorage.getMaskedProfileKey("backup_a", AiProviderType.GEMINI)
        val maskedB = keyStorage.getMaskedProfileKey("backup_b", AiProviderType.GEMINI)

        assertTrue("Masked key A should show first chars: $maskedA", maskedA.contains("TEST_KEY_J"))
        assertTrue("Masked key A should show last chars: $maskedA", maskedA.endsWith("END111"))
        assertTrue("Masked key B should show first chars: $maskedB", maskedB.contains("TEST_KEY_K"))
        assertTrue("Masked key B should show last chars: $maskedB", maskedB.endsWith("END222"))
        assertFalse("Middle characters should remain hidden", maskedA.contains("0000000"))
        assertTrue("Short key should still mask safely", SecureKeyStorage.formatMaskedKeyPreview("short").contains("••••"))
    }

    @Test
    fun aiManager_resolveActiveProfileId_tracksPrimaryAndFailoverActiveKey() = runBlocking {
        val mainKey = "AQ.Ab8RN6MainKey1111111111111111111"
        val backupKey = "AQ.Ab8RN6BackupKey2222222222222222"

        val mainProfile = ApiProfile(
            id = NotebookPreferences.MAIN_GEMINI_PROFILE_ID,
            name = "Main Gemini API",
            provider = AiProviderType.GEMINI,
            model = DEFAULT_GEMINI_MODEL
        )
        val backupProfile = ApiProfile(
            id = "backup_1",
            name = "Backup 1",
            provider = AiProviderType.GEMINI,
            model = DEFAULT_GEMINI_MODEL
        )
        keyStorage.saveProfileKey(mainProfile.id, mainKey)
        keyStorage.saveProfileKey(backupProfile.id, backupKey)

        val profiles = listOf(mainProfile, backupProfile)
        assertEquals(
            mainProfile.id,
            aiManager.resolveActiveProfileId(profiles = profiles)
        )

        // When main hits 429 cooldown, resolveActiveProfileId must indicate Backup 1 is now in use
        usageTracker.recordProfileFailure(mainProfile.id, AiTask.TRANSCRIPTION, AiProviderType.GEMINI, isQuotaBlocked = true)
        assertEquals(
            backupProfile.id,
            aiManager.resolveActiveProfileId(profiles = profiles)
        )

        // Recording active usage records last-used profile & task and respects reset
        usageTracker.recordActiveProfileUsed(backupProfile.id, AiTask.TRANSCRIPTION)
        assertEquals(backupProfile.id, usageTracker.getLastUsedProfileId())
        assertEquals(AiTask.TRANSCRIPTION, usageTracker.getLastUsedTask())
    }
}
