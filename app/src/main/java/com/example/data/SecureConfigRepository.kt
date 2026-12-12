package com.example.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.config.Constants
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class AssistantConfig(
    val geminiApiKey: String = Constants.DEFAULT_EMPTY_VALUE,
    val renderServerUrl: String = Constants.DEFAULT_EMPTY_VALUE,
    val selectedModel: String = Constants.DEFAULT_MODEL,
    val autoReplyEnabled: Boolean = false,
    val customSystemPrompt: String = Constants.DEFAULT_SYSTEM_PROMPT
) {
    val isReadyForAutoReply: Boolean
        get() = geminiApiKey.isNotBlank() && isValidServerUrl(renderServerUrl)

    companion object {
        fun normalizeUrl(raw: String): String {
            return raw.trim().trimEnd('/')
        }

        fun isValidServerUrl(raw: String): Boolean {
            val cleaned = normalizeUrl(raw)
            if (cleaned.isBlank()) return false
            return cleaned.startsWith("https://", ignoreCase = true) ||
                cleaned.startsWith("http://localhost", ignoreCase = true) ||
                cleaned.startsWith("http://10.0.2.2", ignoreCase = true)
        }
    }
}

/**
 * Persists user-supplied Gemini API key, Render Server URL, selected Gemini 3.x model,
 * and auto-reply state in SharedPreferences with Android Keystore AES-256-GCM encryption
 * for the API key.
 */
class SecureConfigRepository private constructor(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)

    private val _configFlow = MutableStateFlow(loadConfigInternal())
    val configFlow: StateFlow<AssistantConfig> = _configFlow.asStateFlow()

    val currentConfig: AssistantConfig
        get() = _configFlow.value

    fun saveUserConfiguration(
        apiKey: String,
        renderUrl: String,
        model: String,
        systemPrompt: String
    ): AssistantConfig {
        val cleanKey = apiKey.trim()
        val cleanUrl = AssistantConfig.normalizeUrl(renderUrl)
        val safeModel = if (model in Constants.AVAILABLE_MODELS) model else Constants.DEFAULT_MODEL
        val cleanPrompt = systemPrompt.trim().ifBlank { Constants.DEFAULT_SYSTEM_PROMPT }

        prefs.edit()
            .putString(Constants.KEY_GEMINI_API_KEY, encryptSecret(cleanKey))
            .putString(Constants.KEY_RENDER_SERVER_URL, cleanUrl)
            .putString(Constants.KEY_SELECTED_MODEL, safeModel)
            .putString(Constants.KEY_CUSTOM_SYSTEM_PROMPT, cleanPrompt)
            .apply()

        val updated = loadConfigInternal()
        _configFlow.value = updated
        return updated
    }

    fun setAutoReplyEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(Constants.KEY_AUTO_REPLY_ENABLED, enabled).apply()
        _configFlow.value = _configFlow.value.copy(autoReplyEnabled = enabled)
    }

    fun refreshFromPrefs() {
        _configFlow.value = loadConfigInternal()
    }

    private fun loadConfigInternal(): AssistantConfig {
        val rawEncryptedKey = prefs.getString(Constants.KEY_GEMINI_API_KEY, Constants.DEFAULT_EMPTY_VALUE).orEmpty()
        val decryptedKey = decryptSecret(rawEncryptedKey)
        val url = prefs.getString(Constants.KEY_RENDER_SERVER_URL, Constants.DEFAULT_EMPTY_VALUE).orEmpty()
        val savedModel = prefs.getString(Constants.KEY_SELECTED_MODEL, Constants.DEFAULT_MODEL).orEmpty()
        val model = if (savedModel in Constants.AVAILABLE_MODELS) savedModel else Constants.DEFAULT_MODEL
        val enabled = prefs.getBoolean(Constants.KEY_AUTO_REPLY_ENABLED, false)
        val prompt = prefs.getString(Constants.KEY_CUSTOM_SYSTEM_PROMPT, Constants.DEFAULT_SYSTEM_PROMPT)
            .orEmpty()
            .ifBlank { Constants.DEFAULT_SYSTEM_PROMPT }

        return AssistantConfig(
            geminiApiKey = decryptedKey,
            renderServerUrl = url,
            selectedModel = model,
            autoReplyEnabled = enabled,
            customSystemPrompt = prompt
        )
    }

    private fun encryptSecret(plainText: String): String {
        if (plainText.isEmpty()) return ""
        return try {
            val secretKey = getOrCreateAesKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val iv = cipher.iv
            val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            val combined = ByteBuffer.allocate(4 + iv.size + cipherBytes.size)
                .putInt(iv.size)
                .put(iv)
                .put(cipherBytes)
                .array()
            ENCRYPTED_PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (_: Throwable) {
            PLAIN_FALLBACK_PREFIX + Base64.encodeToString(plainText.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        }
    }

    private fun decryptSecret(stored: String): String {
        if (stored.isBlank()) return ""
        return try {
            when {
                stored.startsWith(ENCRYPTED_PREFIX) -> {
                    val payload = Base64.decode(stored.removePrefix(ENCRYPTED_PREFIX), Base64.NO_WRAP)
                    val buffer = ByteBuffer.wrap(payload)
                    val ivLength = buffer.int
                    val iv = ByteArray(ivLength)
                    buffer.get(iv)
                    val cipherBytes = ByteArray(buffer.remaining())
                    buffer.get(cipherBytes)

                    val cipher = Cipher.getInstance(TRANSFORMATION)
                    cipher.init(Cipher.DECRYPT_MODE, getOrCreateAesKey(), GCMParameterSpec(128, iv))
                    String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
                }
                stored.startsWith(PLAIN_FALLBACK_PREFIX) -> {
                    String(Base64.decode(stored.removePrefix(PLAIN_FALLBACK_PREFIX), Base64.NO_WRAP), Charsets.UTF_8)
                }
                else -> stored
            }
        } catch (_: Throwable) {
            ""
        }
    }

    private fun getOrCreateAesKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEYSTORE_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEYSTORE_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEYSTORE_ALIAS = "assistant89_gemini_key_aes"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val ENCRYPTED_PREFIX = "enc_v1:"
        private const val PLAIN_FALLBACK_PREFIX = "b64_v1:"

        @Volatile
        private var instance: SecureConfigRepository? = null

        fun getInstance(context: Context): SecureConfigRepository {
            return instance ?: synchronized(this) {
                instance ?: SecureConfigRepository(context).also { instance = it }
            }
        }
    }
}
