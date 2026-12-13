package com.example.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.example.data.AssistantRuntimeHub
import java.util.Locale

/**
 * Lightweight on-device TextToSpeech speaker for conversational two-way replies.
 * Coordinates with AssistantRuntimeHub.isSpeakingTts so continuous voice listening pauses while speaking.
 */
class VoiceReplySpeaker private constructor(context: Context) : TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = TextToSpeech(context.applicationContext, this)
    private var isReady = false
    private var pendingSpeak: Pair<String, (() -> Unit)?>? = null

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            isReady = true
            tts?.language = Locale.getDefault()
            tts?.setSpeechRate(1.03f)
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
                    onCompleteCallback = null
                }
            })

            pendingSpeak?.let { (text, cb) ->
                pendingSpeak = null
                speak(text, cb)
            }
        }
    }

    private var onCompleteCallback: (() -> Unit)? = null

    fun speak(text: String, onComplete: (() -> Unit)? = null) {
        val clean = text.trim()
        if (clean.isBlank()) {
            onComplete?.invoke()
            return
        }
        if (!isReady) {
            pendingSpeak = clean to onComplete
            return
        }
        onCompleteCallback = onComplete
        AssistantRuntimeHub.setSpeakingTts(true)
        val utteranceId = "a89_${System.currentTimeMillis()}"
        tts?.speak(clean.take(500), TextToSpeech.QUEUE_FLUSH, null, utteranceId)
    }

    fun stop() {
        onCompleteCallback = null
        AssistantRuntimeHub.setSpeakingTts(false)
        runCatching { tts?.stop() }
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
