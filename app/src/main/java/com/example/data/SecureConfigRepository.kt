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
    val activeModel: String = Constants.DEFAULT_MODEL,
    val discoveredModels: List<String> = emptyList(),
    val autoReplyEnabled: Boolean = false,
    val whatsappTargetContact: String = Constants.DEFAULT_EMPTY_VALUE,
    val customSystemPrompt: String = Constants.DEFAULT_SYSTEM_PROMPT,
    val continuousVoiceMode: Boolean = false,
    val voiceTtsEnabled: Boolean = true,
    val manualTtsEnabled: Boolean = false,
    val voiceOutputMode: VoiceOutputMode = VoiceOutputMode.GEMINI_AUDIO_PRIORITY,
    val geminiVoiceName: String = Constants.DEFAULT_GEMINI_VOICE_NAME,
    val selectedTtsEnginePackage: String = "",
    val selectedTtsVoiceName: String = "",
    val actionPacingDelayMs: Long = Constants.DEFAULT_ACTION_PACING_MS,
    val wakePhraseGuardEnabled: Boolean = false,
    val customAvatarUri: String = "",
    val safFolderUri: String = ""
) {
    val isReadyForGemini: Boolean
        get() = geminiApiKey.isNotBlank()

    fun orderedCandidateModels(): List<String> {
        val combined = LinkedHashSet<String>()
        if (activeModel.isNotBlank() && Constants.isTextCapableGeminiModel(activeModel)) {
            combined.add(activeModel)
        }
        discoveredModels
            .filter { it.isNotBlank() && Constants.isTextCapableGeminiModel(it) }
            .forEach { combined.add(it) }
        Constants.FALLBACK_MODEL_PRIORITY.forEach { combined.add(it) }
        return combined.toList()
    }

    fun orderedAudioCandidateModels(): List<String> {
        val combined = LinkedHashSet<String>()
        discoveredModels
            .filter {
                it.isNotBlank() &&
                    Constants.isAudioCapableGeminiModel(it) &&
                    (it.contains("tts", true) || it.contains("audio", true))
            }
            .forEach { combined.add(it) }
        Constants.FALLBACK_AUDIO_MODEL_PRIORITY
            .filter { Constants.isAudioCapableGeminiModel(it) }
            .forEach { combined.add(it) }
        if (activeModel.isNotBlank() && Constants.isAudioCapableGeminiModel(activeModel)) {
            combined.add(activeModel)
        }
        discoveredModels
            .filter { it.isNotBlank() && Constants.isAudioCapableGeminiModel(it) }
            .forEach { combined.add(it) }
        return combined.toList()
    }
}

/**
 * Persists user-supplied Gemini API key (AES-256-GCM Keystore encrypted),
 * discovered 3.x/4.x models, active fallback model, voice/TTS preferences, and WhatsApp loop settings.
 */
class SecureConfigRepository private constructor(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)

    private val _configFlow = MutableStateFlow(loadConfigInternal())
    val configFlow: StateFlow<AssistantConfig> = _configFlow.asStateFlow()

    val currentConfig: AssistantConfig
        get() = _configFlow.value

    fun saveApiKey(apiKey: String): AssistantConfig {
        val cleanKey = apiKey.trim()
        prefs.edit()
            .putString(Constants.KEY_GEMINI_API_KEY, encryptSecret(cleanKey))
            .apply()
        val updated = loadConfigInternal()
        _configFlow.value = updated
        return updated
    }

    fun saveDiscoveredModels(models: List<String>, activeModel: String? = null): AssistantConfig {
        val cleanList = models
            .map { it.trim() }
            .filter { it.isNotBlank() && Constants.isTextCapableGeminiModel(it) }
            .distinct()
        val resolvedActive = activeModel
            ?.takeIf { it.isNotBlank() && Constants.isTextCapableGeminiModel(it) }
            ?: cleanList.firstOrNull()
            ?: Constants.DEFAULT_MODEL

        prefs.edit()
            .putString(Constants.KEY_DISCOVERED_MODELS, cleanList.joinToString(","))
            .putString(Constants.KEY_ACTIVE_MODEL, resolvedActive)
            .apply()

        val updated = loadConfigInternal()
        _configFlow.value = updated
        return updated
    }

    fun saveActiveModel(model: String): AssistantConfig {
        val clean = model.trim().takeIf { Constants.isTextCapableGeminiModel(it) } ?: Constants.DEFAULT_MODEL
        prefs.edit().putString(Constants.KEY_ACTIVE_MODEL, clean).apply()
        val updated = loadConfigInternal()
        _configFlow.value = updated
        return updated
    }

    fun saveWhatsAppSettings(targetContact: String, systemPrompt: String): AssistantConfig {
        val cleanContact = targetContact.trim()
        val cleanPrompt = systemPrompt.trim().ifBlank { Constants.DEFAULT_SYSTEM_PROMPT }
        prefs.edit()
            .putString(Constants.KEY_WHATSAPP_TARGET_CONTACT, cleanContact)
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

    fun setContinuousVoiceMode(enabled: Boolean) {
        prefs.edit().putBoolean(Constants.KEY_CONTINUOUS_VOICE, enabled).apply()
        _configFlow.value = _configFlow.value.copy(continuousVoiceMode = enabled)
    }

    fun setVoiceTtsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(Constants.KEY_VOICE_TTS_ENABLED, enabled).apply()
        _configFlow.value = _configFlow.value.copy(voiceTtsEnabled = enabled)
    }

    fun setManualTtsEnabled(enabled: Boolean): AssistantConfig {
        val editor = prefs.edit().putBoolean(Constants.KEY_MANUAL_TTS_ENABLED, enabled)
        var nextMode = _configFlow.value.voiceOutputMode
        if (!enabled && nextMode == VoiceOutputMode.DEVICE_TTS) {
            nextMode = VoiceOutputMode.GEMINI_AUDIO_PRIORITY
            editor.putString(Constants.KEY_VOICE_OUTPUT_MODE, nextMode.name)
        }
        editor.apply()
        val updated = _configFlow.value.copy(
            manualTtsEnabled = enabled,
            voiceOutputMode = nextMode
        )
        _configFlow.value = updated
        return updated
    }

    fun setVoiceOutputMode(mode: VoiceOutputMode): AssistantConfig {
        prefs.edit().putString(Constants.KEY_VOICE_OUTPUT_MODE, mode.name).apply()
        val updated = _configFlow.value.copy(voiceOutputMode = mode)
        _configFlow.value = updated
        return updated
    }

    fun setGeminiVoiceName(voiceName: String): AssistantConfig {
        val clean = voiceName.trim().ifBlank { Constants.DEFAULT_GEMINI_VOICE_NAME }
        prefs.edit().putString(Constants.KEY_GEMINI_VOICE_NAME, clean).apply()
        val updated = _configFlow.value.copy(geminiVoiceName = clean)
        _configFlow.value = updated
        return updated
    }

    fun setSelectedTtsEnginePackage(packageName: String): AssistantConfig {
        val clean = packageName.trim()
        prefs.edit()
            .putString(Constants.KEY_SELECTED_TTS_ENGINE, clean)
            .putString(Constants.KEY_SELECTED_TTS_VOICE, "")
            .apply()
        val updated = _configFlow.value.copy(
            selectedTtsEnginePackage = clean,
            selectedTtsVoiceName = ""
        )
        _configFlow.value = updated
        return updated
    }

    fun setSelectedTtsVoiceName(voiceName: String): AssistantConfig {
        val clean = voiceName.trim()
        prefs.edit().putString(Constants.KEY_SELECTED_TTS_VOICE, clean).apply()
        val updated = _configFlow.value.copy(selectedTtsVoiceName = clean)
        _configFlow.value = updated
        return updated
    }

    fun setActionPacingDelayMs(delayMs: Long): AssistantConfig {
        val clamped = delayMs.coerceIn(250L, 2_500L)
        prefs.edit().putLong(Constants.KEY_ACTION_PACING_MS, clamped).apply()
        val updated = _configFlow.value.copy(actionPacingDelayMs = clamped)
        _configFlow.value = updated
        return updated
    }

    fun setWakePhraseGuardEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(Constants.KEY_WAKE_PHRASE_GUARD, enabled).apply()
        _configFlow.value = _configFlow.value.copy(wakePhraseGuardEnabled = enabled)
    }

    fun setCustomAvatarUri(uri: String) {
        prefs.edit().putString(Constants.KEY_CUSTOM_AVATAR_URI, uri.trim()).apply()
        _configFlow.value = _configFlow.value.copy(customAvatarUri = uri.trim())
    }

    fun setSafFolderUri(uri: String): AssistantConfig {
        prefs.edit().putString(Constants.KEY_SAF_FOLDER_URI, uri.trim()).apply()
        val updated = _configFlow.value.copy(safFolderUri = uri.trim())
        _configFlow.value = updated
        return updated
    }

    fun refreshFromPrefs() {
        _configFlow.value = loadConfigInternal()
    }

    private fun loadConfigInternal(): AssistantConfig {
        val rawEncryptedKey =
            prefs.getString(Constants.KEY_GEMINI_API_KEY, Constants.DEFAULT_EMPTY_VALUE).orEmpty()
        val decryptedKey = decryptSecret(rawEncryptedKey)
        val rawActiveModel = prefs.getString(Constants.KEY_ACTIVE_MODEL, Constants.DEFAULT_MODEL)
            .orEmpty()
            .trim()
        val activeModel = if (Constants.isTextCapableGeminiModel(rawActiveModel)) {
            rawActiveModel
        } else {
            Constants.DEFAULT_MODEL
        }
        val discoveredRaw = prefs.getString(Constants.KEY_DISCOVERED_MODELS, "").orEmpty()
        val discovered = if (discoveredRaw.isBlank()) {
            emptyList()
        } else {
            discoveredRaw.split(",")
                .map { it.trim() }
                .filter { it.isNotBlank() && Constants.isTextCapableGeminiModel(it) }
        }
        val enabled = prefs.getBoolean(Constants.KEY_AUTO_REPLY_ENABLED, false)
        val targetContact =
            prefs.getString(Constants.KEY_WHATSAPP_TARGET_CONTACT, Constants.DEFAULT_EMPTY_VALUE)
                .orEmpty()
        val prompt =
            prefs.getString(Constants.KEY_CUSTOM_SYSTEM_PROMPT, Constants.DEFAULT_SYSTEM_PROMPT)
                .orEmpty()
                .ifBlank { Constants.DEFAULT_SYSTEM_PROMPT }
        val continuousVoice = prefs.getBoolean(Constants.KEY_CONTINUOUS_VOICE, false)
        val voiceTts = prefs.getBoolean(Constants.KEY_VOICE_TTS_ENABLED, true)
        val manualTts = prefs.getBoolean(Constants.KEY_MANUAL_TTS_ENABLED, false)
        val rawVoiceMode = prefs.getString(Constants.KEY_VOICE_OUTPUT_MODE, Constants.DEFAULT_VOICE_OUTPUT_MODE)
            .orEmpty()
            .trim()
        val parsedVoiceMode = runCatching { VoiceOutputMode.valueOf(rawVoiceMode) }
            .getOrDefault(VoiceOutputMode.GEMINI_AUDIO_PRIORITY)
        val voiceOutputMode = if (!manualTts && parsedVoiceMode == VoiceOutputMode.DEVICE_TTS) {
            VoiceOutputMode.GEMINI_AUDIO_PRIORITY
        } else {
            parsedVoiceMode
        }
        val geminiVoiceName = prefs.getString(Constants.KEY_GEMINI_VOICE_NAME, Constants.DEFAULT_GEMINI_VOICE_NAME)
            .orEmpty()
            .trim()
            .ifBlank { Constants.DEFAULT_GEMINI_VOICE_NAME }
        val selectedEngine = prefs.getString(Constants.KEY_SELECTED_TTS_ENGINE, "").orEmpty().trim()
        val selectedVoice = prefs.getString(Constants.KEY_SELECTED_TTS_VOICE, "").orEmpty().trim()
        val pacingMs = prefs.getLong(Constants.KEY_ACTION_PACING_MS, Constants.DEFAULT_ACTION_PACING_MS)
            .coerceIn(250L, 2_500L)
        val wakeGuard = prefs.getBoolean(Constants.KEY_WAKE_PHRASE_GUARD, false)
        val customAvatar = prefs.getString(Constants.KEY_CUSTOM_AVATAR_URI, "").orEmpty()
        val safUri = prefs.getString(Constants.KEY_SAF_FOLDER_URI, "").orEmpty()

        return AssistantConfig(
            geminiApiKey = decryptedKey,
            activeModel = activeModel,
            discoveredModels = discovered,
            autoReplyEnabled = enabled,
            whatsappTargetContact = targetContact,
            customSystemPrompt = prompt,
            continuousVoiceMode = continuousVoice,
            voiceTtsEnabled = voiceTts,
            manualTtsEnabled = manualTts,
            voiceOutputMode = voiceOutputMode,
            geminiVoiceName = geminiVoiceName,
            selectedTtsEnginePackage = selectedEngine,
            selectedTtsVoiceName = selectedVoice,
            actionPacingDelayMs = pacingMs,
            wakePhraseGuardEnabled = wakeGuard,
            customAvatarUri = customAvatar,
            safFolderUri = safUri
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
            PLAIN_FALLBACK_PREFIX +
                Base64.encodeToString(plainText.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        }
    }

    private fun decryptSecret(stored: String): String {
        if (stored.isBlank()) return ""
        return try {
            when {
                stored.startsWith(ENCRYPTED_PREFIX) -> {
                    val payload =
                        Base64.decode(stored.removePrefix(ENCRYPTED_PREFIX), Base64.NO_WRAP)
                    val buffer = ByteBuffer.wrap(payload)
                    val ivLength = buffer.int
                    val iv = ByteArray(ivLength)
                    buffer.get(iv)
                    val cipherBytes = ByteArray(buffer.remaining())
                    buffer.get(cipherBytes)

                    val cipher = Cipher.getInstance(TRANSFORMATION)
                    cipher.init(
                        Cipher.DECRYPT_MODE,
                        getOrCreateAesKey(),
                        GCMParameterSpec(128, iv)
                    )
                    String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
                }
                stored.startsWith(PLAIN_FALLBACK_PREFIX) -> {
                    String(
                        Base64.decode(
                            stored.removePrefix(PLAIN_FALLBACK_PREFIX),
                            Base64.NO_WRAP
                        ),
                        Charsets.UTF_8
                    )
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

        val keyGenerator =
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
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
