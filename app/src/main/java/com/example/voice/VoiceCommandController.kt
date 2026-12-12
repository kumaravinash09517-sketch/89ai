package com.example.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

sealed interface VoiceAction {
    data object StartAutoReply : VoiceAction
    data object StopAutoReply : VoiceAction
    data object ResetChatMemory : VoiceAction
    data class SetInstruction(val instruction: String) : VoiceAction
}

object VoiceCommandParser {
    fun parse(transcript: String): VoiceAction {
        val normalized = transcript.trim().lowercase(Locale.getDefault())
        return when {
            normalized == "stop" ||
                normalized.contains("stop auto") ||
                normalized.contains("stop reply") ||
                normalized.contains("band karo") ||
                normalized.contains("ruko") ||
                normalized == "off" -> VoiceAction.StopAutoReply

            normalized == "start" ||
                normalized.contains("start auto") ||
                normalized.contains("start reply") ||
                normalized.contains("chalu karo") ||
                normalized.contains("shuru karo") ||
                normalized == "on" -> VoiceAction.StartAutoReply

            normalized.contains("reset chat") ||
                normalized.contains("clear chat") ||
                normalized.contains("clear history") -> VoiceAction.ResetChatMemory

            else -> VoiceAction.SetInstruction(transcript.trim())
        }
    }
}

class VoiceCommandController(
    private val context: Context,
    private val onListeningChanged: (Boolean) -> Unit,
    private val onResult: (String) -> Unit,
    private val onError: (String) -> Unit
) {
    private var speechRecognizer: SpeechRecognizer? = null

    fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

    fun startListening() {
        if (!isAvailable()) {
            onError("Speech recognition service is not available on this device.")
            return
        }

        stopListening()

        val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
        speechRecognizer = recognizer

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                onListeningChanged(true)
            }

            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                onListeningChanged(false)
            }

            override fun onError(error: Int) {
                onListeningChanged(false)
                val message = when (error) {
                    SpeechRecognizer.ERROR_AUDIO -> "Audio recording error."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission required."
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network error during speech recognition."
                    SpeechRecognizer.ERROR_NO_MATCH -> "Didn't catch that. Try saying \"Start\", \"Stop\", or an instruction."
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer is busy."
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected."
                    else -> "Voice input failed (code $error)."
                }
                onError(message)
            }

            override fun onResults(results: Bundle?) {
                onListeningChanged(false)
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val best = matches?.firstOrNull()?.trim().orEmpty()
                if (best.isNotEmpty()) {
                    onResult(best)
                } else {
                    onError("No speech text recognized.")
                }
            }

            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Say Start, Stop, or reply instruction")
        }

        onListeningChanged(true)
        recognizer.startListening(intent)
    }

    fun stopListening() {
        onListeningChanged(false)
        speechRecognizer?.apply {
            runCatching { cancel() }
            runCatching { destroy() }
        }
        speechRecognizer = null
    }

    fun release() {
        stopListening()
    }
}
