package com.example.network

import com.example.config.Constants
import com.example.data.AssistantRuntimeHub
import com.example.data.LogLevel
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

@JsonClass(generateAdapter = true)
data class GeminiInlineData(
    val mimeType: String,
    val data: String
)

@JsonClass(generateAdapter = true)
data class GeminiPart(
    val text: String? = null,
    val inlineData: GeminiInlineData? = null
)

@JsonClass(generateAdapter = true)
data class GeminiContent(
    val role: String? = null,
    val parts: List<GeminiPart> = emptyList()
)

@JsonClass(generateAdapter = true)
data class GeminiPrebuiltVoiceConfig(
    val voiceName: String = "Aoede"
)

@JsonClass(generateAdapter = true)
data class GeminiVoiceConfig(
    val prebuiltVoiceConfig: GeminiPrebuiltVoiceConfig? = null
)

@JsonClass(generateAdapter = true)
data class GeminiSpeechConfig(
    val voiceConfig: GeminiVoiceConfig? = null
)

@JsonClass(generateAdapter = true)
data class GeminiGenerationConfig(
    val temperature: Double = 0.6,
    val maxOutputTokens: Int = 512,
    val responseMimeType: String? = null,
    val responseModalities: List<String>? = null,
    val speechConfig: GeminiSpeechConfig? = null
)

@JsonClass(generateAdapter = true)
data class GeminiGenerateRequest(
    val contents: List<GeminiContent>,
    val systemInstruction: GeminiContent? = null,
    val generationConfig: GeminiGenerationConfig? = null
)

@JsonClass(generateAdapter = true)
data class GeminiCandidate(
    val content: GeminiContent? = null,
    val finishReason: String? = null
)

@JsonClass(generateAdapter = true)
data class GeminiErrorDetail(
    val code: Int? = null,
    val message: String? = null,
    val status: String? = null
)

@JsonClass(generateAdapter = true)
data class GeminiGenerateResponse(
    val candidates: List<GeminiCandidate>? = null,
    val error: GeminiErrorDetail? = null
)

@JsonClass(generateAdapter = true)
data class GeminiModelInfo(
    val name: String = "",
    val displayName: String? = null,
    val supportedGenerationMethods: List<String>? = null
)

@JsonClass(generateAdapter = true)
data class GeminiListModelsResponse(
    val models: List<GeminiModelInfo>? = null
)

interface GeminiRestApi {
    @GET("models")
    suspend fun listModels(
        @Header("x-goog-api-key") apiKey: String,
        @Query("pageSize") pageSize: Int = 100
    ): Response<GeminiListModelsResponse>

    @POST("models/{model}:generateContent")
    suspend fun generateContent(
        @Path("model") model: String,
        @Header("x-goog-api-key") apiKey: String,
        @Body body: GeminiGenerateRequest
    ): Response<GeminiGenerateResponse>
}

data class GeminiResult(
    val text: String,
    val modelUsed: String
)

data class GeminiAudioResult(
    val audioBytes: ByteArray,
    val mimeType: String,
    val modelUsed: String
)

class GeminiRateLimitException(
    message: String,
    val retryAfterSeconds: Long
) : IllegalStateException(message)

/**
 * Direct on-device Google Gemini API client with live listModels discovery,
 * rapid 503/429/404 model fallback across 3.x/4.x models, multimodal screen vision,
 * persistent user memory injection, and AI-to-AI chat turn generation.
 */
class GeminiDirectClient {

    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val logging = HttpLoggingInterceptor().apply {
        // BASIC avoids leaking x-goog-api-key headers or payloads
        level = HttpLoggingInterceptor.Level.BASIC
    }

    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .addInterceptor(logging)
        .build()

    private val api: GeminiRestApi = Retrofit.Builder()
        .baseUrl(Constants.GEMINI_API_BASE_URL)
        .client(okHttpClient)
        .addConverterFactory(MoshiConverterFactory.create(moshi))
        .build()
        .create(GeminiRestApi::class.java)

    suspend fun discoverAvailableModels(apiKey: String): Result<List<String>> {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) {
            return Result.failure(IllegalArgumentException("Enter your Gemini API key first."))
        }
        return try {
            val response = api.listModels(apiKey = cleanKey)
            if (!response.isSuccessful) {
                val errBody = response.errorBody()?.string()?.take(200)
                return Result.failure(
                    IllegalStateException("listModels failed (HTTP ${response.code()}): ${errBody ?: "check API key"}")
                )
            }
            val rawModels = response.body()?.models.orEmpty()
            val textModels = rawModels
                .filter { info ->
                    val methods = info.supportedGenerationMethods.orEmpty()
                    val shortName = info.name.removePrefix("models/").lowercase()
                    "generateContent" in methods &&
                        Constants.isTextCapableGeminiModel(shortName)
                }
                .map { it.name.removePrefix("models/") }
                .distinct()

            val sorted = rankDiscoveredModels(textModels)
            if (sorted.isEmpty()) {
                Result.success(Constants.FALLBACK_MODEL_PRIORITY)
            } else {
                Result.success(sorted)
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun generateWithFallback(
        apiKey: String,
        candidateModels: List<String>,
        systemInstruction: String?,
        contents: List<GeminiContent>,
        temperature: Double = 0.65,
        maxOutputTokens: Int = 512,
        responseMimeType: String? = null
    ): Result<GeminiResult> {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) {
            return Result.failure(IllegalArgumentException("Gemini API key is missing."))
        }

        val distinctModels = (candidateModels + Constants.FALLBACK_MODEL_PRIORITY)
            .map { it.trim() }
            .filter { it.isNotBlank() && Constants.isTextCapableGeminiModel(it) }
            .distinct()

        // Prefer models NOT currently cooling down from HTTP 429
        val nonCooling = distinctModels.filter { !isModelInCooldown(it) }
        val modelsToTry = if (nonCooling.isNotEmpty()) nonCooling else distinctModels.take(1)

        var lastError: Throwable = IllegalStateException("No Gemini 3.x/4.x models available.")
        val systemContent = systemInstruction?.takeIf { it.isNotBlank() }?.let {
            GeminiContent(role = "user", parts = listOf(GeminiPart(text = it)))
        }
        val request = GeminiGenerateRequest(
            contents = contents,
            systemInstruction = systemContent,
            generationConfig = GeminiGenerationConfig(
                temperature = temperature,
                maxOutputTokens = maxOutputTokens,
                responseMimeType = responseMimeType
            )
        )

        for (model in modelsToTry) {
            try {
                val response = api.generateContent(
                    model = model,
                    apiKey = cleanKey,
                    body = request
                )
                val code = response.code()
                if (response.isSuccessful) {
                    clearModelCooldown(model)
                    val replyText = response.body()
                        ?.candidates
                        ?.firstOrNull()
                        ?.content
                        ?.parts
                        ?.mapNotNull { it.text }
                        ?.joinToString("")
                        ?.trim()
                        .orEmpty()

                    if (replyText.isNotBlank()) {
                        return Result.success(GeminiResult(text = replyText, modelUsed = model))
                    }
                    lastError = IllegalStateException("Model $model returned an empty response.")
                } else {
                    val errText = response.errorBody()?.string()?.take(180) ?: "HTTP $code"
                    lastError = IllegalStateException("[$model HTTP $code] $errText")
                    if (code == 401 || code == 403) {
                        return Result.failure(IllegalStateException("Invalid or unauthorized Gemini API Key (HTTP $code)."))
                    }
                    if (code == 429) {
                        val retrySec = parseRetryAfterSeconds(response.headers()["Retry-After"])
                        markModelRateLimited(model, retrySec)
                        lastError = GeminiRateLimitException(
                            "[$model HTTP 429] Quota/rate-limited; cooldown ${retrySec}s",
                            retrySec
                        )
                    }
                    val reasonLabel = when (code) {
                        503 -> "overloaded (503)"
                        429 -> "rate-limited (429)"
                        404 -> "unavailable (404)"
                        else -> "HTTP $code"
                    }
                    AssistantRuntimeHub.addLog(
                        LogLevel.WARNING,
                        "Fast Model Fallback",
                        "$model $reasonLabel, switching to next 3.x/4.x model…"
                    )
                }
            } catch (t: Throwable) {
                lastError = t
                AssistantRuntimeHub.addLog(
                    LogLevel.WARNING,
                    "Model Timeout/Retry",
                    "$model failed (${t.message?.take(55) ?: "network"}), switching fast…"
                )
            }
        }
        return Result.failure(lastError)
    }

    /**
     * Requests natural expressive audio output from suitable 3.x/4.x Gemini speech/audio models.
     * Excludes image-preview models, skips models cooling down from HTTP 429, and caches HTTP 400
     * non-audio models so quota is never wasted repeatedly hitting unsuitable endpoints.
     */
    suspend fun synthesizeNaturalAudioWithGemini(
        apiKey: String,
        candidateModels: List<String>,
        textToSpeak: String,
        voiceName: String = Constants.DEFAULT_GEMINI_VOICE_NAME
    ): Result<GeminiAudioResult> {
        val cleanKey = apiKey.trim()
        val cleanText = textToSpeak.trim().take(520)
        if (cleanKey.isBlank() || cleanText.isBlank()) {
            return Result.failure(IllegalArgumentException("API key or text missing for Gemini audio."))
        }

        val modelsToTry = (Constants.FALLBACK_AUDIO_MODEL_PRIORITY + candidateModels)
            .map { it.trim() }
            .filter {
                it.isNotBlank() &&
                    Constants.isAudioCapableGeminiModel(it) &&
                    !nonAudioSupportedModels.contains(it.lowercase())
            }
            .distinct()

        val nowMs = System.currentTimeMillis()
        val availableModels = modelsToTry.filter { !isModelInCooldown(it, nowMs) }
        if (availableModels.isEmpty() && modelsToTry.isNotEmpty()) {
            val waitSec = remainingCooldownSeconds(modelsToTry, nowMs).coerceAtLeast(1L)
            AssistantRuntimeHub.updateAudioRateLimitUntil(nowMs + waitSec * 1_000L)
            return Result.failure(
                GeminiRateLimitException(
                    "Gemini audio rate-limited (HTTP 429). Retry in ~${waitSec}s.",
                    waitSec
                )
            )
        }

        val effectiveVoice = voiceName.trim().ifBlank { Constants.DEFAULT_GEMINI_VOICE_NAME }
        val voiceInstruction = GeminiContent(
            role = "user",
            parts = listOf(
                GeminiPart(
                    text = "You are Assistant 89, a soft, sweet, warm, caring female AI companion. " +
                        "Speak naturally with gentle warmth, expressive feminine tone, caring friendliness, " +
                        "smooth natural pacing, and lifelike conversational intonation—never stiff or mechanical. " +
                        "Deliver the exact message aloud naturally in its language (Hindi, Hinglish, or English) without extra commentary."
                )
            )
        )

        val request = GeminiGenerateRequest(
            contents = listOf(
                GeminiContent(
                    role = "user",
                    parts = listOf(GeminiPart(text = cleanText))
                )
            ),
            systemInstruction = voiceInstruction,
            generationConfig = GeminiGenerationConfig(
                temperature = 0.7,
                maxOutputTokens = 1024,
                responseModalities = listOf("AUDIO"),
                speechConfig = GeminiSpeechConfig(
                    voiceConfig = GeminiVoiceConfig(
                        prebuiltVoiceConfig = GeminiPrebuiltVoiceConfig(voiceName = effectiveVoice)
                    )
                )
            )
        )

        var lastError: Throwable = IllegalStateException("No suitable 3.x/4.x Gemini model returned native audio.")
        var sawRateLimit = false
        var maxRetryAfterSec = 0L

        for (model in availableModels) {
            try {
                val response = api.generateContent(
                    model = model,
                    apiKey = cleanKey,
                    body = request
                )
                if (response.isSuccessful) {
                    clearModelCooldown(model)
                    AssistantRuntimeHub.updateAudioRateLimitUntil(0L)
                    val audioPart = response.body()
                        ?.candidates
                        ?.firstOrNull()
                        ?.content
                        ?.parts
                        ?.firstOrNull { p ->
                            p.inlineData != null &&
                                p.inlineData.mimeType.startsWith("audio/", ignoreCase = true) &&
                                p.inlineData.data.isNotBlank()
                        }?.inlineData
                    if (audioPart != null) {
                        val decoded = android.util.Base64.decode(audioPart.data, android.util.Base64.DEFAULT)
                        if (decoded.isNotEmpty()) {
                            return Result.success(
                                GeminiAudioResult(
                                    audioBytes = decoded,
                                    mimeType = audioPart.mimeType,
                                    modelUsed = model
                                )
                            )
                        }
                    }
                    lastError = IllegalStateException("Model $model did not return audio inlineData.")
                } else {
                    val code = response.code()
                    val errSnippet = response.errorBody()?.string()?.take(220).orEmpty()
                    if (code == 401 || code == 403) {
                        return Result.failure(IllegalStateException("Gemini API key rejected (HTTP $code)."))
                    }
                    if (code == 429) {
                        val retrySec = parseRetryAfterSeconds(response.headers()["Retry-After"])
                        markModelRateLimited(model, retrySec)
                        sawRateLimit = true
                        if (retrySec > maxRetryAfterSec) maxRetryAfterSec = retrySec
                        lastError = GeminiRateLimitException(
                            "[$model HTTP 429] Audio quota limit reached; cooldown ${retrySec}s",
                            retrySec
                        )
                        AssistantRuntimeHub.addLog(
                            LogLevel.WARNING,
                            "Audio Quota Cooldown",
                            "$model returned HTTP 429 — cooling down ${retrySec}s and skipping to next audio model."
                        )
                        continue
                    }
                    if (code == 400 && (
                            errSnippet.contains("modalit", ignoreCase = true) ||
                                errSnippet.contains("audio", ignoreCase = true) ||
                                errSnippet.contains("not supported", ignoreCase = true)
                            )
                    ) {
                        nonAudioSupportedModels.add(model.lowercase())
                    }
                    lastError = IllegalStateException("[$model audio HTTP $code]")
                }
            } catch (t: Throwable) {
                lastError = t
            }
        }

        if (sawRateLimit) {
            val waitSec = maxRetryAfterSec.coerceAtLeast(15L)
            AssistantRuntimeHub.updateAudioRateLimitUntil(System.currentTimeMillis() + waitSec * 1_000L)
            return Result.failure(
                GeminiRateLimitException(
                    "Gemini audio rate-limited (HTTP 429). Retry in ~${waitSec}s.",
                    waitSec
                )
            )
        }
        return Result.failure(lastError)
    }

    suspend fun generateConversationalReply(
        apiKey: String,
        candidateModels: List<String>,
        userQuery: String,
        screenSummary: String,
        memoryContext: String,
        history: List<GeminiContent>,
        screenshotBase64: String? = null
    ): Result<GeminiResult> {
        val systemPrompt = buildString {
            append("You are Assistant 89 by Spontic, a soft, sweet, warm, caring, full-screen-aware Android AI companion. ")
            append("Reply naturally and expressively with gentle warmth and conversational flow—never stiff or mechanical—in the user's language (English, Hindi, or Hinglish) in 1-4 concise sentences unless they asked for code or detailed steps. ")
            if (memoryContext.isNotBlank()) {
                append("\n\n").append(memoryContext)
            }
            if (screenSummary.isNotBlank()) {
                append("\n\nCurrent Full Screen UI Context:\n").append(screenSummary.take(2400))
            }
        }

        val parts = mutableListOf(GeminiPart(text = userQuery))
        if (!screenshotBase64.isNullOrBlank()) {
            parts.add(GeminiPart(inlineData = GeminiInlineData("image/jpeg", screenshotBase64)))
        }

        val contents = history.takeLast(10) + GeminiContent(role = "user", parts = parts)
        return generateWithFallback(
            apiKey = apiKey,
            candidateModels = candidateModels,
            systemInstruction = systemPrompt,
            contents = contents,
            temperature = 0.55,
            maxOutputTokens = 520
        )
    }

    suspend fun locateScreenPointWithVision(
        apiKey: String,
        candidateModels: List<String>,
        goal: String,
        screenshotBase64: String,
        screenSummary: String
    ): Result<GeminiResult> {
        val prompt = """
            Analyze this Android screenshot and UI summary to find the exact element to tap for: "$goal".
            UI Summary: ${screenSummary.take(900)}
            Return ONLY valid JSON: {"xRatio": 0.50, "yRatio": 0.50, "reason": "short label"}
            where xRatio and yRatio are normalized 0.0..1.0 coordinates from top-left.
        """.trimIndent()
        val contents = listOf(
            GeminiContent(
                role = "user",
                parts = listOf(
                    GeminiPart(text = prompt),
                    GeminiPart(inlineData = GeminiInlineData("image/jpeg", screenshotBase64))
                )
            )
        )
        return generateWithFallback(
            apiKey = apiKey,
            candidateModels = candidateModels,
            systemInstruction = "Output ONLY valid JSON with normalized xRatio and yRatio.",
            contents = contents,
            temperature = 0.1,
            maxOutputTokens = 160,
            responseMimeType = "application/json"
        )
    }

    suspend fun generateCodeFileContent(
        apiKey: String,
        candidateModels: List<String>,
        requestDescription: String,
        fileName: String
    ): Result<GeminiResult> {
        val prompt = """
            Generate complete, clean, production-ready code for file "$fileName".
            Requirement: $requestDescription
            Output ONLY the raw file content with no markdown fences.
        """.trimIndent()
        return generateWithFallback(
            apiKey = apiKey,
            candidateModels = candidateModels,
            systemInstruction = "You are a senior software engineer. Output clean runnable code only.",
            contents = listOf(GeminiContent(role = "user", parts = listOf(GeminiPart(text = prompt)))),
            temperature = 0.2,
            maxOutputTokens = 1400
        )
    }

    suspend fun generateWhatsAppReply(
        apiKey: String,
        candidateModels: List<String>,
        sender: String,
        incomingMessage: String,
        history: List<GeminiContent>,
        systemInstruction: String,
        memoryContext: String = ""
    ): Result<GeminiResult> {
        val contents = history.takeLast(16) + GeminiContent(
            role = "user",
            parts = listOf(GeminiPart(text = incomingMessage))
        )
        val fullInstruction = buildString {
            append(systemInstruction.trim())
            if (memoryContext.isNotBlank()) {
                append("\n").append(memoryContext)
            }
            append("\nActive chat partner: ").append(sender)
            append("\nReply naturally and concisely in the partner's language (Hindi, Hinglish, or English). Do not use markdown formatting.")
        }
        return generateWithFallback(
            apiKey = apiKey,
            candidateModels = candidateModels,
            systemInstruction = fullInstruction,
            contents = contents,
            temperature = 0.7,
            maxOutputTokens = 240
        )
    }

    suspend fun generateShortComedyComment(
        apiKey: String,
        candidateModels: List<String>,
        contextHint: String
    ): Result<GeminiResult> {
        val prompt = buildString {
            append("Write one short, clean, witty, natural comedy comment for a YouTube video")
            if (contextHint.isNotBlank()) append(" (channel/topic: $contextHint)")
            append(". Max 12 words, friendly tone, no hashtags or quotes.")
        }
        return generateWithFallback(
            apiKey = apiKey,
            candidateModels = candidateModels,
            systemInstruction = "You write ultra-short, funny, positive YouTube comments.",
            contents = listOf(GeminiContent(role = "user", parts = listOf(GeminiPart(text = prompt)))),
            temperature = 0.9,
            maxOutputTokens = 60
        )
    }

    suspend fun generateSocialPostContent(
        apiKey: String,
        candidateModels: List<String>,
        platform: String,
        topicOrStyle: String,
        memoryContext: String = ""
    ): Result<GeminiResult> {
        val prompt = buildString {
            append("Write one expressive, original, share-ready social media post or comment for $platform. ")
            append("Topic/Style: ${topicOrStyle.ifBlank { "heartfelt Shayari / inspirational post" }}. ")
            append("Match Hindi, Hinglish, or English naturally as requested. Keep under 45 words, no wrapping quotes.")
            if (memoryContext.isNotBlank()) {
                append("\nUser Context:\n").append(memoryContext.take(600))
            }
        }
        return generateWithFallback(
            apiKey = apiKey,
            candidateModels = candidateModels,
            systemInstruction = "You write authentic, emotional, engaging social captions, Shayari, and comments ready to paste.",
            contents = listOf(GeminiContent(role = "user", parts = listOf(GeminiPart(text = prompt)))),
            temperature = 0.85,
            maxOutputTokens = 160
        )
    }

    suspend fun analyzeFollowerInsights(
        apiKey: String,
        candidateModels: List<String>,
        platform: String,
        screenSummary: String,
        screenshotBase64: String? = null
    ): Result<GeminiResult> {
        val prompt = """
            Inspect this $platform profile / insights / dashboard screen data.
            Extract ONLY what is genuinely visible: follower count, following count, post count, views/reach, and any follower growth percentage or trend.
            If follower growth or insights metrics are NOT visible on the current screen, clearly say what is visible and what screen to open next (e.g., Professional dashboard / Insights) instead of guessing numbers.
            Respond in 2-4 clear sentences.

            Screen UI Text:
            ${screenSummary.take(2600)}
        """.trimIndent()
        val parts = mutableListOf(GeminiPart(text = prompt))
        if (!screenshotBase64.isNullOrBlank()) {
            parts.add(GeminiPart(inlineData = GeminiInlineData("image/jpeg", screenshotBase64)))
        }
        return generateWithFallback(
            apiKey = apiKey,
            candidateModels = candidateModels,
            systemInstruction = "Report exact visible social metrics accurately without fabricating numbers.",
            contents = listOf(GeminiContent(role = "user", parts = parts)),
            temperature = 0.2,
            maxOutputTokens = 260
        )
    }

    suspend fun recognizeUserFromCameraFrame(
        apiKey: String,
        candidateModels: List<String>,
        frameBase64: String,
        detectedFaceCount: Int,
        memoryContext: String
    ): Result<GeminiResult> {
        val prompt = buildString {
            append("You are Assistant 89 greeting the user through their device camera. ")
            append("On-device face detector spotted $detectedFaceCount face(s). ")
            append("Look at this frame naturally and greet them warmly in 1-2 short friendly sentences. ")
            append("Mention if you see a person, expression, lighting, or if the camera view appears dark/blocked. ")
            if (memoryContext.isNotBlank()) {
                append("If saved user memory has their name/preferences, address them by name naturally.\n")
                append(memoryContext.take(700))
            }
        }
        return generateWithFallback(
            apiKey = apiKey,
            candidateModels = candidateModels,
            systemInstruction = "Be a warm, respectful, perceptive AI companion greeting the user.",
            contents = listOf(
                GeminiContent(
                    role = "user",
                    parts = listOf(
                        GeminiPart(text = prompt),
                        GeminiPart(inlineData = GeminiInlineData("image/jpeg", frameBase64))
                    )
                )
            ),
            temperature = 0.6,
            maxOutputTokens = 160
        )
    }

    companion object {
        private val rateLimitedUntilMs = ConcurrentHashMap<String, Long>()
        private val nonAudioSupportedModels = ConcurrentHashMap.newKeySet<String>()

        fun parseRetryAfterSeconds(headerValue: String?): Long {
            val parsed = headerValue?.trim()?.toLongOrNull()
            return parsed?.coerceIn(15L, 120L) ?: 45L
        }

        fun markModelRateLimited(
            model: String,
            retryAfterSeconds: Long = 45L,
            nowMs: Long = System.currentTimeMillis()
        ) {
            val key = model.trim().lowercase()
            if (key.isBlank()) return
            val clampedSec = retryAfterSeconds.coerceIn(5L, 180L)
            rateLimitedUntilMs[key] = nowMs + clampedSec * 1_000L
        }

        fun clearModelCooldown(model: String) {
            rateLimitedUntilMs.remove(model.trim().lowercase())
        }

        fun isModelInCooldown(
            model: String,
            nowMs: Long = System.currentTimeMillis()
        ): Boolean {
            val key = model.trim().lowercase()
            val until = rateLimitedUntilMs[key] ?: return false
            if (nowMs >= until) {
                rateLimitedUntilMs.remove(key, until)
                return false
            }
            return true
        }

        fun remainingCooldownSeconds(
            models: List<String>,
            nowMs: Long = System.currentTimeMillis()
        ): Long {
            val minRemainingMs = models
                .mapNotNull { m ->
                    val until = rateLimitedUntilMs[m.trim().lowercase()] ?: return@mapNotNull null
                    (until - nowMs).takeIf { it > 0L }
                }
                .minOrNull() ?: return 0L
            return ((minRemainingMs + 999L) / 1_000L).coerceAtLeast(1L)
        }

        fun clearCooldownsForTesting() {
            rateLimitedUntilMs.clear()
            nonAudioSupportedModels.clear()
        }

        fun rankDiscoveredModels(models: List<String>): List<String> {
            fun score(name: String): Int {
                val lower = name.lowercase()
                var s = 0
                when {
                    lower.contains("3.6") -> s += 140
                    lower.contains("3.5") -> s += 130
                    lower.contains("4") -> s += 125
                    lower.contains("3.1") -> s += 120
                    lower.contains("3.0") || lower.contains("gemini-3") -> s += 110
                }
                if (lower.contains("tts") || lower.contains("audio")) s -= 8
                if (lower.contains("flash")) s += 20
                else if (lower.contains("pro")) s += 10
                if (lower.contains("lite")) s -= 5
                if (lower.contains("preview") || lower.contains("exp")) s -= 2
                if (lower.endsWith("latest")) s -= 1
                return s
            }
            return models
                .filter { Constants.isTextCapableGeminiModel(it) }
                .sortedByDescending { score(it) }
        }
    }
}
