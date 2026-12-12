package com.example.network

import com.example.data.AssistantConfig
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
import retrofit2.http.POST
import retrofit2.http.Url
import java.util.concurrent.TimeUnit

@JsonClass(generateAdapter = true)
data class ChatHistoryItem(
    val role: String,
    val content: String
)

@JsonClass(generateAdapter = true)
data class ChatRequest(
    val api_key: String,
    val model: String,
    val message: String,
    val sender: String,
    val history: List<ChatHistoryItem>,
    val system_instruction: String
)

@JsonClass(generateAdapter = true)
data class ChatResponse(
    val reply: String? = null,
    val status: String? = null,
    val model_used: String? = null,
    val error: String? = null
)

@JsonClass(generateAdapter = true)
data class HealthResponse(
    val status: String? = null,
    val service: String? = null,
    val version: String? = null
)

interface RenderServerService {
    @GET
    suspend fun health(@Url url: String): Response<HealthResponse>

    @POST
    suspend fun chat(@Url url: String, @Body request: ChatRequest): Response<ChatResponse>
}

class RenderApiClient {

    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val logging = HttpLoggingInterceptor().apply {
        // BASIC level avoids logging the user's Gemini API key inside request bodies
        level = HttpLoggingInterceptor.Level.BASIC
    }

    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(35, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .addInterceptor(logging)
        .build()

    private val api: RenderServerService = Retrofit.Builder()
        .baseUrl("https://localhost/")
        .client(okHttpClient)
        .addConverterFactory(MoshiConverterFactory.create(moshi))
        .build()
        .create(RenderServerService::class.java)

    suspend fun checkHealth(rawServerUrl: String): Result<HealthResponse> {
        val baseUrl = AssistantConfig.normalizeUrl(rawServerUrl)
        if (!AssistantConfig.isValidServerUrl(baseUrl)) {
            return Result.failure(IllegalArgumentException("Enter a valid HTTPS Render server URL."))
        }
        return try {
            val response = api.health("$baseUrl/health")
            if (response.isSuccessful && response.body() != null) {
                Result.success(response.body()!!)
            } else {
                Result.failure(IllegalStateException("Server responded with HTTP ${response.code()}"))
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun generateReply(
        rawServerUrl: String,
        apiKey: String,
        model: String,
        sender: String,
        message: String,
        history: List<ChatHistoryItem>,
        systemInstruction: String
    ): Result<String> {
        val baseUrl = AssistantConfig.normalizeUrl(rawServerUrl)
        if (!AssistantConfig.isValidServerUrl(baseUrl)) {
            return Result.failure(IllegalArgumentException("Render Server URL is missing or invalid."))
        }
        if (apiKey.isBlank()) {
            return Result.failure(IllegalArgumentException("Gemini API Key is missing."))
        }
        return try {
            val payload = ChatRequest(
                api_key = apiKey.trim(),
                model = model,
                message = message,
                sender = sender,
                history = history,
                system_instruction = systemInstruction
            )
            val response = api.chat("$baseUrl/chat", payload)
            val body = response.body()
            if (response.isSuccessful && body != null && !body.reply.isNullOrBlank()) {
                Result.success(body.reply.trim())
            } else {
                val errText = body?.error
                    ?: response.errorBody()?.string()?.take(200)
                    ?: "HTTP ${response.code()}"
                Result.failure(IllegalStateException(errText))
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }
}
