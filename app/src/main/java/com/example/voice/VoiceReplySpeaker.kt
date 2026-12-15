package com.example.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.example.config.Constants
import com.example.data.AssistantRuntimeHub
import com.example.data.LogLevel
import com.example.data.SecureConfigRepository
import com.example.data.VoiceEngineOption
import com.example.data.VoiceOutputMode
import com.example.data.VoicePackageOption
import com.example.network.GeminiDirectClient
import com.example.network.GeminiRateLimitException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Strict Gemini-first voice companion speaker for Assistant 89:
 * - Primary engine on startup and during all replies: Gemini Natural Audio (`VoiceOutputMode.GEMINI_AUDIO_PRIORITY`)
 *   using user-selectable warm feminine conversational voices (default: "Aoede").
 * - Gracefully handles HTTP 429 quota/rate-limit cooldowns without hammering rate-limited models repeatedly.
 * - NO automatic robotic Android TextToSpeech (TTS) fallback when Gemini audio fails or hits HTTP 429.
 * - Android TextToSpeech (with dedicated Voice Engine & Voice Pack selection) is ONLY initialized and used
 *   if the user explicitly turns ON "Android Device TTS (Manual Fallback)" in Setup -> Voice Setup.
 */
class VoiceReplySpeaker private constructor(context: Context) : TextToSpeech.OnInitListener {

    private val appContext = context.applicationContext
    private val configRepo = SecureConfigRepository.getInstance(appContext)
    private val geminiClient = GeminiDirectClient()
    private val speakerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var tts: TextToSpeech? = null
    private var boundTtsEnginePackage: String? = null
    private var isTtsReady = false
    private var pendingTtsSpeak: Pair<String, (() -> Unit)?>? = null
    private var onCompleteCallback: (() -> Unit)? = null

    private var activeSpeechJob: Job? = null
    @Volatile
    private var activeAudioTrack: AudioTrack? = null
    @Volatile
    private var activeMediaPlayer: MediaPlayer? = null
    @Volatile
    private var lastSpokenText: String = ""

    init {
        refreshStatus()
        if (configRepo.currentConfig.manualTtsEnabled) {
            ensureTtsInitialized()
        }
    }

    private fun ensureTtsInitialized() {
        val cfg = configRepo.currentConfig
        if (!cfg.manualTtsEnabled) return
        val desiredEngine = cfg.selectedTtsEnginePackage.trim()
        if (tts != null && boundTtsEnginePackage == desiredEngine) return
        if (tts != null && boundTtsEnginePackage != desiredEngine) {
            releaseTtsEngineOnly()
        }
        runCatching {
            boundTtsEnginePackage = desiredEngine
            tts = if (desiredEngine.isNotBlank()) {
                TextToSpeech(appContext, this, desiredEngine)
            } else {
                TextToSpeech(appContext, this)
            }
        }
    }

    private fun releaseTtsEngineOnly() {
        pendingTtsSpeak = null
        isTtsReady = false
        boundTtsEnginePackage = null
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
    }

    override fun onInit(status: Int) {
        if (!configRepo.currentConfig.manualTtsEnabled) {
            releaseTtsEngineOnly()
            refreshStatus()
            return
        }

        if (status == TextToSpeech.SUCCESS) {
            isTtsReady = true
            configureBestDeviceVoice(Locale.getDefault())
            publishInstalledVoiceCatalog()
            tts?.setSpeechRate(0.98f)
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

            refreshStatus()
            pendingTtsSpeak?.let { (text, cb) ->
                pendingTtsSpeak = null
                if (configRepo.currentConfig.manualTtsEnabled) {
                    speakViaDeviceTts(text, cb)
                } else {
                    cb?.invoke()
                }
            }
        } else {
            refreshStatus()
        }
    }

    fun speak(text: String, onComplete: (() -> Unit)? = null) {
        val clean = text.trim()
        if (clean.isBlank()) {
            onComplete?.invoke()
            return
        }

        lastSpokenText = clean
        stopPlaybackOnly()
        onCompleteCallback = onComplete

        val cfg = configRepo.currentConfig
        val manualTtsOn = cfg.manualTtsEnabled
        val mode = if (!manualTtsOn && cfg.voiceOutputMode == VoiceOutputMode.DEVICE_TTS) {
            VoiceOutputMode.GEMINI_AUDIO_PRIORITY
        } else {
            cfg.voiceOutputMode
        }

        // Explicit user-selected Device TTS (only possible when user enabled TTS in Voice Setup)
        if (manualTtsOn && mode == VoiceOutputMode.DEVICE_TTS) {
            speakViaDeviceTts(clean, onComplete)
            return
        }

        // Strict Gemini Natural Voice path
        if (!cfg.isReadyForGemini) {
            if (manualTtsOn) {
                AssistantRuntimeHub.updateVoiceStatus(
                    mode = mode,
                    manualTtsEnabled = true,
                    detail = "Using Manual Device TTS (Gemini key not saved)",
                    devicePackReady = hasInstalledVoicePack()
                )
                speakViaDeviceTts(clean, onComplete)
            } else {
                AssistantRuntimeHub.updateVoiceStatus(
                    mode = mode,
                    manualTtsEnabled = false,
                    detail = "Gemini Voice needs API Key • Android TTS OFF",
                    devicePackReady = false
                )
                AssistantRuntimeHub.setOverlayStatus("Gemini voice needs API key (TTS OFF)")
                AssistantRuntimeHub.addLog(
                    LogLevel.WARNING,
                    "Gemini Voice Unavailable",
                    "Save your Gemini API Key for warm Gemini voice output. Manual Android TTS is OFF."
                )
                AssistantRuntimeHub.setSpeakingTts(false)
                val cb = onCompleteCallback
                onCompleteCallback = null
                cb?.invoke()
            }
            return
        }

        val voicePreset = cfg.geminiVoiceName.ifBlank { Constants.DEFAULT_GEMINI_VOICE_NAME }
        AssistantRuntimeHub.setSpeakingTts(true)
        AssistantRuntimeHub.updateVoiceStatus(
            mode = mode,
            manualTtsEnabled = manualTtsOn,
            detail = "Gemini Voice ($voicePreset) • Speaking softly & naturally…",
            devicePackReady = hasInstalledVoicePack()
        )

        activeSpeechJob = speakerScope.launch {
            var lastErrorMsg = "Gemini audio unavailable"
            var rateLimitCooldownSec = 0L
            val audioCandidates = cfg.orderedAudioCandidateModels()

            // Attempt 1 + 1 retry ONLY for transient non-429 / non-auth failures
            for (attempt in 1..2) {
                if (activeSpeechJob?.isCancelled == true) return@launch
                if (attempt == 2) {
                    val ttsTag = if (configRepo.currentConfig.manualTtsEnabled) "retry" else "TTS OFF"
                    AssistantRuntimeHub.updateVoiceStatus(
                        mode = mode,
                        manualTtsEnabled = configRepo.currentConfig.manualTtsEnabled,
                        detail = "Gemini voice retrying cleanly ($ttsTag)…",
                        devicePackReady = hasInstalledVoicePack()
                    )
                    AssistantRuntimeHub.addLog(
                        LogLevel.WARNING,
                        "Gemini Voice Retry",
                        "Retrying Gemini natural voice cleanly ($lastErrorMsg) — no robotic TTS fallback."
                    )
                    delay(500L)
                }

                val audioRes = geminiClient.synthesizeNaturalAudioWithGemini(
                    apiKey = cfg.geminiApiKey,
                    candidateModels = audioCandidates,
                    textToSpeak = clean,
                    voiceName = voicePreset
                )
                val result = audioRes.getOrNull()
                if (result != null && activeSpeechJob?.isCancelled != true) {
                    AssistantRuntimeHub.updateVoiceStatus(
                        mode = mode,
                        manualTtsEnabled = configRepo.currentConfig.manualTtsEnabled,
                        detail = "Gemini Natural Voice (${result.modelUsed} • $voicePreset)",
                        devicePackReady = hasInstalledVoicePack()
                    )
                    val played = playGeminiAudioBytes(result.audioBytes, result.mimeType)
                    if (played) {
                        AssistantRuntimeHub.setSpeakingTts(false)
                        withContext(Dispatchers.Main) {
                            val cb = onCompleteCallback
                            onCompleteCallback = null
                            cb?.invoke()
                        }
                        return@launch
                    } else {
                        lastErrorMsg = "Audio playback buffer error"
                    }
                } else {
                    val err = audioRes.exceptionOrNull()
                    if (err is GeminiRateLimitException) {
                        rateLimitCooldownSec = err.retryAfterSeconds
                        lastErrorMsg = "HTTP 429 quota cooldown (~${rateLimitCooldownSec}s)"
                        // Do NOT hammer rate-limited endpoints on Attempt 2
                        break
                    }
                    val rawMsg = err?.message ?: "Model did not return audio stream"
                    lastErrorMsg = rawMsg.take(75)
                    if (rawMsg.contains("401") || rawMsg.contains("403")) {
                        break
                    }
                }
            }

            // Gemini audio unavailable or rate-limited
            val latestManualTts = configRepo.currentConfig.manualTtsEnabled
            if (latestManualTts) {
                AssistantRuntimeHub.updateVoiceStatus(
                    mode = mode,
                    manualTtsEnabled = true,
                    detail = "Gemini audio paused ($lastErrorMsg) • Using Manual TTS",
                    devicePackReady = hasInstalledVoicePack()
                )
                AssistantRuntimeHub.addLog(
                    LogLevel.WARNING,
                    "Manual TTS Fallback Used",
                    "Gemini audio unavailable ($lastErrorMsg); using user-enabled Device TTS."
                )
                withContext(Dispatchers.Main) {
                    speakViaDeviceTts(clean, onCompleteCallback)
                }
            } else {
                // Strict rule: DO NOT fall back to Android TTS when manual TTS is OFF!
                val detailMsg = if (rateLimitCooldownSec > 0L) {
                    "Gemini audio quota cooldown (429, ~${rateLimitCooldownSec}s) • Android TTS OFF"
                } else {
                    "Gemini voice unavailable • Android TTS OFF (tap Retry)"
                }
                AssistantRuntimeHub.updateVoiceStatus(
                    mode = VoiceOutputMode.GEMINI_AUDIO_PRIORITY,
                    manualTtsEnabled = false,
                    detail = detailMsg,
                    devicePackReady = false
                )
                AssistantRuntimeHub.setOverlayStatus(
                    if (rateLimitCooldownSec > 0L) {
                        "Audio cooldown ~${rateLimitCooldownSec}s (TTS OFF)"
                    } else {
                        "Gemini voice unavailable • Android TTS OFF"
                    }
                )
                AssistantRuntimeHub.addLog(
                    LogLevel.WARNING,
                    if (rateLimitCooldownSec > 0L) "Gemini Audio Rate-Limited (429)" else "Gemini Voice Unavailable",
                    if (rateLimitCooldownSec > 0L) {
                        "Gemini audio hit HTTP 429 quota limit; cooling down ~${rateLimitCooldownSec}s without retrying repeatedly. Manual Android TTS remains OFF."
                    } else {
                        "Gemini natural voice unavailable ($lastErrorMsg). Automatic Android TTS fallback is OFF (enable manually in Setup → Voice Setup if desired)."
                    }
                )
                AssistantRuntimeHub.setSpeakingTts(false)
                withContext(Dispatchers.Main) {
                    val cb = onCompleteCallback
                    onCompleteCallback = null
                    cb?.invoke()
                }
            }
        }
    }

    fun retryOrTestWarmVoice() {
        val sample = lastSpokenText.ifBlank {
            "Hi! I'm Assistant 89, speaking softly and naturally with Gemini voice."
        }
        speak(sample)
    }

    private fun speakViaDeviceTts(clean: String, onComplete: (() -> Unit)?) {
        if (!configRepo.currentConfig.manualTtsEnabled) {
            AssistantRuntimeHub.setSpeakingTts(false)
            onComplete?.invoke()
            return
        }
        ensureTtsInitialized()
        if (!isTtsReady) {
            pendingTtsSpeak = clean to onComplete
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
                "Manual TTS Notice",
                "Device TTS returned error; check Voice Pack Setup in Android TTS Settings."
            )
            val cb = onCompleteCallback
            onCompleteCallback = null
            cb?.invoke()
        }
    }

    private fun configureBestDeviceVoice(preferredLocale: Locale) {
        val engine = tts ?: return
        runCatching {
            val voices = engine.voices.orEmpty()
            val chosenName = configRepo.currentConfig.selectedTtsVoiceName.trim()
            val explicitVoice = if (chosenName.isNotBlank()) {
                voices.firstOrNull { it.name == chosenName }
            } else {
                null
            }
            if (explicitVoice != null) {
                engine.language = explicitVoice.locale
                engine.voice = explicitVoice
                return
            }

            val langResult = engine.setLanguage(preferredLocale)
            if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.setLanguage(Locale("en", "IN"))
            }
            val best: Voice? = voices
                .filter { v ->
                    !v.isNetworkConnectionRequired &&
                        v.locale.language == preferredLocale.language
                }
                .maxByOrNull { v ->
                    var score = v.quality
                    val lower = v.name.lowercase()
                    if (lower.contains("neural") || lower.contains("wavenet") || lower.contains("local")) score += 50
                    if (lower.contains("female") || lower.contains("woman") || lower.contains("-sfg") || lower.contains("-f-")) score += 35
                    if (v.locale.country == preferredLocale.country) score += 20
                    score
                }
                ?: voices.firstOrNull { v -> v.locale.language == preferredLocale.language }
            if (best != null) {
                engine.voice = best
            }
        }
    }

    private fun publishInstalledVoiceCatalog() {
        val engine = tts ?: run {
            AssistantRuntimeHub.updateAvailableVoiceCatalog(emptyList(), emptyList())
            return
        }
        runCatching {
            val engines = engine.engines.orEmpty()
                .map { info ->
                    VoiceEngineOption(
                        packageName = info.name,
                        label = info.label?.takeIf { it.isNotBlank() } ?: info.name
                    )
                }
                .distinctBy { it.packageName }

            val defaultLang = Locale.getDefault().language
            val packages = engine.voices.orEmpty()
                .asSequence()
                .filter { v ->
                    v.locale.language == defaultLang ||
                        v.locale.language == "en" ||
                        v.locale.language == "hi"
                }
                .map { v ->
                    val lower = v.name.lowercase()
                    val isFemaleHint = lower.contains("female") ||
                        lower.contains("woman") ||
                        lower.contains("-f-") ||
                        lower.contains("_f_") ||
                        lower.contains("-sfg") ||
                        lower.contains("-in-") ||
                        lower.contains("neural") ||
                        lower.contains("wavenet")
                    val qualityLabel = when {
                        v.quality >= Voice.QUALITY_VERY_HIGH -> "HD"
                        v.quality >= Voice.QUALITY_HIGH -> "High"
                        v.quality >= Voice.QUALITY_NORMAL -> "Normal"
                        else -> "Basic"
                    }
                    val localeTag = v.locale.toLanguageTag()
                    val shortName = v.name
                        .substringAfterLast("#")
                        .removeSuffix("-local")
                        .take(24)
                    val label = "$localeTag • $shortName ($qualityLabel${if (!v.isNetworkConnectionRequired) "" else ", Net"})"
                    VoicePackageOption(
                        name = v.name,
                        displayLabel = label,
                        localeTag = localeTag,
                        qualityLabel = qualityLabel,
                        isNaturalOrFemale = isFemaleHint,
                        requiresNetwork = v.isNetworkConnectionRequired
                    )
                }
                .sortedWith(
                    compareByDescending<VoicePackageOption> { !it.requiresNetwork }
                        .thenByDescending { it.isNaturalOrFemale }
                        .thenByDescending { it.qualityLabel == "HD" || it.qualityLabel == "High" }
                        .thenBy { it.localeTag }
                )
                .take(18)
                .toList()

            AssistantRuntimeHub.updateAvailableVoiceCatalog(engines, packages)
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
        manualTtsEnabled: Boolean,
        voicePreset: String,
        ttsReady: Boolean,
        hasQualityPack: Boolean
    ): String {
        if (!manualTtsEnabled) {
            return "Gemini Natural Voice ($voicePreset) • Warm Companion (Android TTS OFF)"
        }
        return when (mode) {
            VoiceOutputMode.GEMINI_AUDIO_PRIORITY -> {
                val fb = when {
                    hasQualityPack -> "Manual TTS Pack Ready"
                    ttsReady -> "System TTS Ready"
                    else -> "Manual TTS Initializing"
                }
                "Gemini Voice ($voicePreset) + $fb"
            }
            VoiceOutputMode.DEVICE_TTS -> {
                if (hasQualityPack) "Manual Device Voice Pack Active"
                else if (ttsReady) "Manual System TTS Active"
                else "Manual Device TTS • Check Setup"
            }
        }
    }

    fun refreshStatus() {
        val cfg = configRepo.currentConfig
        val manualOn = cfg.manualTtsEnabled
        if (manualOn) {
            ensureTtsInitialized()
            if (isTtsReady) {
                publishInstalledVoiceCatalog()
            }
        } else {
            releaseTtsEngineOnly()
            AssistantRuntimeHub.updateAvailableVoiceCatalog(emptyList(), emptyList())
        }
        val packReady = if (manualOn) hasInstalledVoicePack() else false
        AssistantRuntimeHub.updateVoiceStatus(
            mode = cfg.voiceOutputMode,
            manualTtsEnabled = manualOn,
            detail = formatModeDetail(
                cfg.voiceOutputMode,
                manualOn,
                cfg.geminiVoiceName,
                isTtsReady,
                packReady
            ),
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
        pendingTtsSpeak = null
        stopPlaybackOnly()
        AssistantRuntimeHub.setSpeakingTts(false)
    }

    fun release() {
        stop()
        releaseTtsEngineOnly()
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
