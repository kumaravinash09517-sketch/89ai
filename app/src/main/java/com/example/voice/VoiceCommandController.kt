package com.example.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.example.data.AssistantRuntimeHub
import com.example.data.LogLevel
import java.util.Locale

/**
 * Resilient voice command & continuous conversation capture controller.
 * - Executes all SpeechRecognizer calls strictly on Main Looper
 * - Coordinates single-owner mic access via AssistantRuntimeHub to avoid Overlay/Activity conflicts
 * - Automatically recovers from SpeechRecognizer error code 11 (ERROR_SERVER_DISCONNECTED),
 *   error code 8 (ERROR_RECOGNIZER_BUSY), and error code 5 (ERROR_CLIENT) with backoff
 * - Supports generous silence windows + partial transcript salvage so long commands don't cut off
 */
class VoiceCommandController(
    private val context: Context,
    private val ownerId: String = "main_console",
    private val onListeningChanged: (Boolean) -> Unit,
    private val onPartialResult: (String) -> Unit = {},
    private val onFinalResult: (String) -> Unit,
    private val onError: (String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var lastPartialText: String = ""
    private var deliveredFinal: Boolean = false
    private var retryCount: Int = 0
    private var shouldBeListening: Boolean = false
    private var pendingRestartRunnable: Runnable? = null

    fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

    fun startListening(resetRetries: Boolean = true) {
        mainHandler.post {
            if (!isAvailable()) {
                onError("Speech recognition service is not available on this device.")
                return@post
            }
            if (resetRetries) retryCount = 0
            shouldBeListening = true

            // Claim exclusive mic ownership so Overlay and MainActivity don't collide
            AssistantRuntimeHub.claimMicrophoneOwner(ownerId) {
                stopListening(deliverPartialIfAny = false)
            }

            cancelPendingRestart()
            destroyRecognizerOnly()
            lastPartialText = ""
            deliveredFinal = false

            // Short delay lets AudioRecord/Binder cleanly release from any prior recognizer
            val delayMs = if (resetRetries) 80L else 380L * (retryCount.coerceAtLeast(1))
            val startRunnable = Runnable {
                if (!shouldBeListening) return@Runnable
                createAndStartRecognizer()
            }
            pendingRestartRunnable = startRunnable
            mainHandler.postDelayed(startRunnable, delayMs)
        }
    }

    private fun createAndStartRecognizer() {
        val recognizer = runCatching {
            SpeechRecognizer.createSpeechRecognizer(context.applicationContext)
        }.getOrElse { err ->
            handleRecoverableFailure(
                code = SpeechRecognizer.ERROR_CLIENT,
                fallbackMessage = "Could not initialize voice recognizer: ${err.message ?: "unknown"}"
            )
            return
        }
        speechRecognizer = recognizer

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                retryCount = 0
                onListeningChanged(true)
            }

            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                // Keep listening indicator until final result arrives
            }

            override fun onError(error: Int) {
                if (!shouldBeListening) {
                    onListeningChanged(false)
                    return
                }

                // Salvage partial command if user already spoke words before timeout/disconnect
                if (!deliveredFinal && lastPartialText.isNotBlank() &&
                    (error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                        error == SpeechRecognizer.ERROR_NO_MATCH ||
                        error == ERROR_SERVER_DISCONNECTED)
                ) {
                    deliveredFinal = true
                    shouldBeListening = false
                    val captured = lastPartialText
                    lastPartialText = ""
                    destroyRecognizerOnly()
                    AssistantRuntimeHub.releaseMicrophoneOwner(ownerId, listening = false)
                    onListeningChanged(false)
                    onFinalResult(captured)
                    return
                }

                // Auto-recover from Error 11 (ERROR_SERVER_DISCONNECTED), Busy (8), Client (5), Audio (3)
                val isTransientServiceError = error == ERROR_SERVER_DISCONNECTED ||
                    error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                    error == SpeechRecognizer.ERROR_CLIENT ||
                    error == SpeechRecognizer.ERROR_AUDIO

                if (isTransientServiceError && retryCount < MAX_AUTO_RETRIES) {
                    retryCount += 1
                    AssistantRuntimeHub.addLog(
                        LogLevel.WARNING,
                        "Voice Recovery (Code $error)",
                        "Reconnecting microphone (attempt $retryCount/$MAX_AUTO_RETRIES)…"
                    )
                    destroyRecognizerOnly()
                    startListening(resetRetries = false)
                    return
                }

                shouldBeListening = false
                destroyRecognizerOnly()
                AssistantRuntimeHub.releaseMicrophoneOwner(ownerId, listening = false)
                onListeningChanged(false)

                val message = when (error) {
                    ERROR_SERVER_DISCONNECTED -> "Voice server disconnected (code 11). Re-tap mic to retry."
                    SpeechRecognizer.ERROR_AUDIO -> "Microphone busy or audio error. Close other recording apps and retry."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission required."
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network timeout during speech recognition."
                    SpeechRecognizer.ERROR_NO_MATCH -> "Didn't catch that. Speak clearly and pause when finished."
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer was busy. Try again."
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected."
                    else -> "Voice input failed (code $error)."
                }
                onError(message)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (partial.isNotBlank()) {
                    lastPartialText = partial
                    onPartialResult(partial)
                }
            }

            override fun onResults(results: Bundle?) {
                shouldBeListening = false
                AssistantRuntimeHub.releaseMicrophoneOwner(ownerId, listening = false)
                onListeningChanged(false)
                if (deliveredFinal) return
                val best = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                    .ifBlank { lastPartialText }

                lastPartialText = ""
                destroyRecognizerOnly()
                if (best.isNotEmpty()) {
                    deliveredFinal = true
                    onFinalResult(best)
                } else {
                    onError("No speech text recognized.")
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            // Generous silence thresholds so chained commands aren't cut off mid-sentence
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1500L)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak full command, pause when done")
        }

        onListeningChanged(true)
        runCatching { recognizer.startListening(intent) }.onFailure { err ->
            handleRecoverableFailure(
                code = ERROR_SERVER_DISCONNECTED,
                fallbackMessage = "Could not start voice recognition: ${err.message ?: "unknown"}"
            )
        }
    }

    private fun handleRecoverableFailure(code: Int, fallbackMessage: String) {
        if (retryCount < MAX_AUTO_RETRIES && shouldBeListening) {
            retryCount += 1
            destroyRecognizerOnly()
            startListening(resetRetries = false)
        } else {
            shouldBeListening = false
            AssistantRuntimeHub.releaseMicrophoneOwner(ownerId, listening = false)
            onListeningChanged(false)
            onError(fallbackMessage)
        }
    }

    fun stopListening(deliverPartialIfAny: Boolean = false) {
        mainHandler.post {
            shouldBeListening = false
            cancelPendingRestart()
            AssistantRuntimeHub.releaseMicrophoneOwner(ownerId, listening = false)
            onListeningChanged(false)
            if (deliverPartialIfAny && !deliveredFinal && lastPartialText.isNotBlank()) {
                deliveredFinal = true
                val captured = lastPartialText
                lastPartialText = ""
                destroyRecognizerOnly()
                onFinalResult(captured)
                return@post
            }
            destroyRecognizerOnly()
        }
    }

    fun scheduleRelistenAfter(delayMs: Long) {
        mainHandler.post {
            cancelPendingRestart()
            val r = Runnable {
                if (!AssistantRuntimeHub.serviceStatus.value.isSpeakingTts &&
                    !AssistantRuntimeHub.serviceStatus.value.isExecutingSteps
                ) {
                    startListening(resetRetries = true)
                }
            }
            pendingRestartRunnable = r
            mainHandler.postDelayed(r, delayMs)
        }
    }

    fun release() {
        mainHandler.post {
            shouldBeListening = false
            cancelPendingRestart()
            AssistantRuntimeHub.releaseMicrophoneOwner(ownerId, listening = false)
            onListeningChanged(false)
            destroyRecognizerOnly()
        }
    }

    private fun cancelPendingRestart() {
        pendingRestartRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRestartRunnable = null
    }

    private fun destroyRecognizerOnly() {
        speechRecognizer?.apply {
            runCatching { stopListening() }
            runCatching { cancel() }
            runCatching { destroy() }
        }
        speechRecognizer = null
    }

    companion object {
        // Android 12+ SpeechRecognizer.ERROR_SERVER_DISCONNECTED = 11
        private const val ERROR_SERVER_DISCONNECTED = 11
        private const val MAX_AUTO_RETRIES = 8

        private val WAKE_PREFIX_REGEX = Regex(
            """^\s*(?:hey\s+assistant(?:\s+89)?|assistant\s+89|hi\s+89|hello\s+89|ok\s+89|assistant|sunno\s+89)\s*[,:-]?\s*""",
            RegexOption.IGNORE_CASE
        )

        /**
         * When [guardEnabled] is true (hands-free continuous background mode), requires a wake phrase
         * unless bypassed by manual button tap ([manualTrigger] = true). Strips wake prefix cleanly.
         */
        fun applyWakePhraseGuard(
            rawCommand: String,
            guardEnabled: Boolean,
            manualTrigger: Boolean
        ): Pair<Boolean, String> {
            val trimmed = rawCommand.trim()
            if (trimmed.isBlank()) return false to ""
            val stripped = trimmed.replace(WAKE_PREFIX_REGEX, "").trim()
            if (!guardEnabled || manualTrigger) {
                return true to stripped.ifBlank { trimmed }
            }
            val hadWakePhrase = stripped.length < trimmed.length
            return if (hadWakePhrase && stripped.isNotBlank()) {
                true to stripped
            } else {
                false to trimmed
            }
        }
    }
}
