package com.example.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.example.data.AssistantRuntimeHub
import com.example.data.LogLevel
import com.example.data.SecureConfigRepository
import com.example.data.VoiceOutputMode
import com.example.network.GeminiDirectClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Dual-engine voice reply controller for Assistant 89:
 * - Option 2 (DEFAULT on startup): Gemini Natural Audio priority (`VoiceOutputMode.GEMINI_AUDIO_PRIORITY`)
 *   with automatic high-quality Device Voice Pack / Android TTS fallback.
 * - Option 1: Direct Device Voice Pack / Android TTS (`VoiceOutputMode.DEVICE_TTS`).
 * Coordinates `AssistantRuntimeHub.isSpeakingTts` so continuous mic listening pauses cleanly during playback.
 */
class VoiceReplySpeaker private constructor(context: Context) : TextToSpeech.OnInitListener {

    private val appContext = context.applicationContext
    private val configRepo = SecureConfigRepository.getInstance(appContext)
    private val geminiClient = GeminiDirectClient()
    private val speakerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var tts: TextToSpeech? = TextToSpeech(appContext, this)
    private var isTtsReady = false
    private var pendingSpeak: Pair<String, (() -> Unit)?>? = null
    private var onCompleteCallback: (() -> Unit)? = null

    private var activeSpeechJob: Job? = null
    @Volatile
    private var activeAudioTrack: AudioTrack? = null
    @Volatile
    private var activeMediaPlayer: MediaPlayer? = null

    init {
        val startupMode = configRepo.currentConfig.voiceOutputMode
        AssistantRuntimeHub.updateVoiceStatus(
            mode = startupMode,
            detail = formatModeDetail(startupMode, ttsReady = false, hasQualityPack = false),
            devicePackReady = false
        )
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            isTtsReady = true
            configureBestDeviceVoice(Locale.getDefault())
            tts?.setSpeechRate(1.02f)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    AssistantRuntimeHub.setSpeakingTts(true)
                }

                override fun onDone(utteranceId: String?) {
                    AssistantRuntimeHub.setSpeakingTts(false)
                    onCompleteCallback?.invoke()
                    onCompleteCallback = null
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    AssistantRuntimeHub.setSpeakingTts(false)
                    onCompleteCallback?.invoke()
                    onCompleteCallback = null
                }
            })

            val hasQualityPack = hasInstalledVoicePack()
            val mode = configRepo.currentConfig.voiceOutputMode
            AssistantRuntimeHub.updateVoiceStatus(
                mode = mode,
                detail = formatModeDetail(mode, ttsReady = true, hasQualityPack = hasQualityPack),
                devicePackReady = hasQualityPack
            )

            pendingSpeak?.let { (text, cb) ->
                pendingSpeak = null
                speak(text, cb)
            }
        } else {
            val mode = configRepo.currentConfig.voiceOutputMode
            AssistantRuntimeHub.updateVoiceStatus(
                mode = mode,
                detail = if (mode == VoiceOutputMode.GEMINI_AUDIO_PRIORITY) {
                    "Voice 2 Active: Gemini Audio (Install TTS pack in Setup for offline fallback)"
                } else {
                    "Device TTS unavailable • Install voice pack in Setup"
                },
                devicePackReady = false
            )
        }
    }

    fun speak(text: String, onComplete: (() -> Unit)? = null) {
        val clean = text.trim()
        if (clean.isBlank()) {
            onComplete?.invoke()
            return
        }

        stopPlaybackOnly()
        onCompleteCallback = onComplete

        val cfg = configRepo.currentConfig
        val mode = cfg.voiceOutputMode

        if (mode == VoiceOutputMode.GEMINI_AUDIO_PRIORITY && cfg.isReadyForGemini) {
            AssistantRuntimeHub.setSpeakingTts(true)
            AssistantRuntimeHub.updateVoiceStatus(
                mode = mode,
                detail = "Voice 2: Synthesizing Gemini natural audio…",
                devicePackReady = hasInstalledVoicePack()
            )
            activeSpeechJob = speakerScope.launch {
                val audioRes = geminiClient.synthesizeNaturalAudioWithGemini(
                    apiKey = cfg.geminiApiKey,
                    candidateModels = cfg.orderedAudioCandidateModels(),
                    textToSpeak = clean
                )
                val result = audioRes.getOrNull()
                if (result != null && activeSpeechJob?.isCancelled != true) {
                    AssistantRuntimeHub.updateVoiceStatus(
                        mode = mode,
                        detail = "Voice 2: Playing Gemini natural audio (${result.modelUsed})",
                        devicePackReady = hasInstalledVoicePack()
                    )
                    val played = playGeminiAudioBytes(result.audioBytes, result.mimeType)
                    if (played) {
                        AssistantRuntimeHub.setSpeakingTts(false)
                        withContext(Dispatchers.Main) {
                            onCompleteCallback?.invoke()
                            onCompleteCallback = null
                        }
                        return@launch
                    }
                }

                // Instant automatic fallback to highest-quality device voice pack / TTS
                AssistantRuntimeHub.updateVoiceStatus(
                    mode = mode,
                    detail = "Voice 2 Active: Gemini Audio + Device Voice Fallback",
                    devicePackReady = hasInstalledVoicePack()
                )
                withContext(Dispatchers.Main) {
                    speakViaDeviceTts(clean, onCompleteCallback)
                }
            }
            return
        }

        speakViaDeviceTts(clean, onComplete)
    }

    private fun speakViaDeviceTts(clean: String, onComplete: (() -> Unit)?) {
        if (!isTtsReady) {
            pendingSpeak = clean to onComplete
            AssistantRuntimeHub.setSpeakingTts(false)
            return
        }
        val targetLocale = if (containsDevanagari(clean)) Locale("hi", "IN") else Locale.getDefault()
        configureBestDeviceVoice(targetLocale)
        onCompleteCallback = onComplete
        AssistantRuntimeHub.setSpeakingTts(true)
        val utteranceId = "a89_${System.currentTimeMillis()}"
        val res = tts?.speak(clean.take(550), TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (res != TextToSpeech.SUCCESS) {
            AssistantRuntimeHub.setSpeakingTts(false)
            AssistantRuntimeHub.addLog(
                LogLevel.WARNING,
                "Voice Fallback Notice",
                "Device TTS returned error; check Voice Pack Setup in Android TTS Settings."
            )
            onCompleteCallback?.invoke()
            onCompleteCallback = null
        }
    }

    private fun configureBestDeviceVoice(preferredLocale: Locale) {
        val engine = tts ?: return
        runCatching {
            val langResult = engine.setLanguage(preferredLocale)
            if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.setLanguage(Locale("en", "IN"))
            }
            val voices = engine.voices.orEmpty()
            val best: Voice? = voices
                .filter { v ->
                    !v.isNetworkConnectionRequired &&
                        v.locale.language == preferredLocale.language
                }
                .maxByOrNull { v ->
                    var score = v.quality
                    val lower = v.name.lowercase()
                    if (lower.contains("neural") || lower.contains("wavenet") || lower.contains("local")) score += 50
                    if (v.locale.country == preferredLocale.country) score += 20
                    score
                }
                ?: voices.firstOrNull { v -> v.locale.language == preferredLocale.language }
            if (best != null) {
                engine.voice = best
            }
        }
    }

    private fun hasInstalledVoicePack(): Boolean {
        val engine = tts ?: return false
        return runCatching {
            engine.voices.orEmpty().any { !it.isNetworkConnectionRequired }
        }.getOrDefault(isTtsReady)
    }

    private suspend fun playGeminiAudioBytes(bytes: ByteArray, mimeType: String): Boolean {
        return withContext(Dispatchers.IO) {
            val lower = mimeType.lowercase()
            if (lower.contains("l16") || lower.contains("pcm")) {
                playPcmAudioTrack(bytes, extractSampleRate(lower))
            } else {
                playCompressedAudioFile(bytes, lower)
            }
        }
    }

    private fun extractSampleRate(mimeType: String): Int {
        val match = Regex("""rate=(\d{4,6})""").find(mimeType)
        return match?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceIn(8_000, 48_000) ?: 24_000
    }

    private fun playPcmAudioTrack(pcmBytes: ByteArray, sampleRate: Int): Boolean {
        return runCatching {
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf, pcmBytes.size.coerceAtMost(minBuf * 4)))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            activeAudioTrack = track
            track.play()
            var offset = 0
            while (offset < pcmBytes.size && activeSpeechJob?.isCancelled != true) {
                val chunk = minOf(minBuf, pcmBytes.size - offset)
                val written = track.write(pcmBytes, offset, chunk)
                if (written <= 0) break
                offset += written
            }
            track.stop()
            track.release()
            activeAudioTrack = null
            true
        }.getOrElse {
            runCatching { activeAudioTrack?.release() }
            activeAudioTrack = null
            false
        }
    }

    private fun playCompressedAudioFile(bytes: ByteArray, mimeType: String): Boolean {
        val ext = when {
            mimeType.contains("wav") -> "wav"
            mimeType.contains("ogg") -> "ogg"
            else -> "mp3"
        }
        val tmpFile = File(appContext.cacheDir, "a89_gemini_voice_${System.currentTimeMillis()}.$ext")
        return try {
            tmpFile.writeBytes(bytes)
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(tmpFile.absolutePath)
                prepare()
                start()
            }
            activeMediaPlayer = player
            while (player.isPlaying && activeSpeechJob?.isCancelled != true) {
                Thread.sleep(90L)
            }
            runCatching { player.stop() }
            runCatching { player.release() }
            activeMediaPlayer = null
            true
        } catch (_: Throwable) {
            runCatching { activeMediaPlayer?.release() }
            activeMediaPlayer = null
            false
        } finally {
            runCatching { tmpFile.delete() }
        }
    }

    private fun containsDevanagari(text: String): Boolean {
        return text.any { ch -> ch in '\u0900'..'\u097F' }
    }

    private fun formatModeDetail(
        mode: VoiceOutputMode,
        ttsReady: Boolean,
        hasQualityPack: Boolean
    ): String {
        return when (mode) {
            VoiceOutputMode.GEMINI_AUDIO_PRIORITY -> {
                val fb = when {
                    hasQualityPack -> "Device Voice Pack ready"
                    ttsReady -> "System TTS fallback ready"
                    else -> "Setup TTS voice pack if offline"
                }
                "Voice 2 Active: Gemini Natural Audio • $fb"
            }
            VoiceOutputMode.DEVICE_TTS -> {
                if (hasQualityPack) "Voice 1 Active: Device Voice Pack"
                else if (ttsReady) "Voice 1 Active: System TTS"
                else "Voice 1: Check Android TTS Setup"
            }
        }
    }

    fun refreshStatus() {
        val mode = configRepo.currentConfig.voiceOutputMode
        val packReady = hasInstalledVoicePack()
        AssistantRuntimeHub.updateVoiceStatus(
            mode = mode,
            detail = formatModeDetail(mode, isTtsReady, packReady),
            devicePackReady = packReady
        )
    }

    private fun stopPlaybackOnly() {
        activeSpeechJob?.cancel()
        activeSpeechJob = null
        runCatching { activeAudioTrack?.stop() }
        runCatching { activeAudioTrack?.release() }
        activeAudioTrack = null
        runCatching { activeMediaPlayer?.stop() }
        runCatching { activeMediaPlayer?.release() }
        activeMediaPlayer = null
        runCatching { tts?.stop() }
    }

    fun stop() {
        onCompleteCallback = null
        pendingSpeak = null
        stopPlaybackOnly()
        AssistantRuntimeHub.setSpeakingTts(false)
    }

    fun release() {
        stop()
        runCatching { tts?.shutdown() }
        tts = null
    }

    companion object {
        @Volatile
        private var instance: VoiceReplySpeaker? = null

        fun getInstance(context: Context): VoiceReplySpeaker {
            return instance ?: synchronized(this) {
                instance ?: VoiceReplySpeaker(context).also { instance = it }
            }
        }
    }
}
