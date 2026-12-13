package com.example.service

import android.app.Notification
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.example.config.Constants
import com.example.data.AssistantRuntimeHub
import com.example.data.LogLevel
import com.example.data.SecureConfigRepository
import com.example.network.GeminiDirectClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class WhatsAppNotificationService : NotificationListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val geminiClient = GeminiDirectClient()

    override fun onListenerConnected() {
        super.onListenerConnected()
        AssistantRuntimeHub.updateNotificationListenerStatus(true)
        AssistantRuntimeHub.addLog(
            LogLevel.INFO,
            "Notification Listener Connected",
            "Monitoring WhatsApp & WhatsApp Business incoming messages."
        )
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        AssistantRuntimeHub.updateNotificationListenerStatus(false)
        AssistantRuntimeHub.addLog(
            LogLevel.WARNING,
            "Notification Listener Disconnected",
            "Re-enable Notification Access in Setup if WhatsApp events stop."
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val packageName = sbn.packageName ?: return
        if (packageName !in Constants.WHATSAPP_PACKAGES) return

        val notification = sbn.notification ?: return
        val flags = notification.flags
        if ((flags and Notification.FLAG_ONGOING_EVENT) != 0) return
        if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val configRepo = SecureConfigRepository.getInstance(applicationContext)
        val config = configRepo.currentConfig
        if (!config.autoReplyEnabled) return

        if (!config.isReadyForGemini) {
            AssistantRuntimeHub.addLog(
                LogLevel.WARNING,
                "Gemini API Key Missing",
                "Save your Gemini API Key in Assistant 89 to enable WhatsApp AI replies."
            )
            return
        }

        val extracted = extractIncomingMessage(notification) ?: return
        val chatTitle = extracted.first
        val incomingText = extracted.second

        // If user specified a target contact for ongoing chat loop, filter politely
        val targetFilter = config.whatsappTargetContact.trim()
        if (targetFilter.isNotBlank() && !chatTitle.contains(targetFilter, ignoreCase = true)) {
            return
        }

        val chatKey = "$packageName::$chatTitle"
        if (!AssistantRuntimeHub.shouldProcessIncomingMessage(chatKey, incomingText)) {
            return
        }

        AssistantRuntimeHub.addLog(
            LogLevel.INFO,
            "WhatsApp from $chatTitle",
            incomingText.take(120)
        )
        AssistantRuntimeHub.setOverlayStatus("Replying to $chatTitle…")

        val historySnapshot = AssistantRuntimeHub.getHistorySnapshot(chatKey)
        val contentIntent = notification.contentIntent

        serviceScope.launch {
            val result = geminiClient.generateWhatsAppReply(
                apiKey = config.geminiApiKey,
                candidateModels = config.orderedCandidateModels(),
                sender = chatTitle,
                incomingMessage = incomingText,
                history = historySnapshot,
                systemInstruction = config.customSystemPrompt
            )

            if (!configRepo.currentConfig.autoReplyEnabled) {
                AssistantRuntimeHub.addLog(
                    LogLevel.WARNING,
                    "Reply Aborted",
                    "WhatsApp loop was stopped before sending to $chatTitle."
                )
                return@launch
            }

            result.onSuccess { geminiRes ->
                if (geminiRes.modelUsed != config.activeModel) {
                    configRepo.saveActiveModel(geminiRes.modelUsed)
                }
                AssistantRuntimeHub.appendConversationTurn(chatKey, incomingText, geminiRes.text)
                AssistantRuntimeHub.enqueueReply(packageName, chatTitle, geminiRes.text)
                AssistantRuntimeHub.addLog(
                    LogLevel.INFO,
                    "AI Reply (${geminiRes.modelUsed})",
                    geminiRes.text.take(120)
                )
                AssistantRuntimeHub.setOverlayStatus("Sending reply to $chatTitle")

                try {
                    contentIntent?.send()
                } catch (e: Exception) {
                    AssistantRuntimeHub.addLog(
                        LogLevel.WARNING,
                        "Chat Launch Warning",
                        "Could not open WhatsApp chat automatically: ${e.message ?: "unknown"}"
                    )
                }
            }.onFailure { err ->
                AssistantRuntimeHub.addLog(
                    LogLevel.ERROR,
                    "Gemini Reply Error",
                    err.message ?: "Failed to generate reply"
                )
                AssistantRuntimeHub.setOverlayStatus("Gemini error • check key")
            }
        }
    }

    private fun extractIncomingMessage(notification: Notification): Pair<String, String>? {
        val extras = notification.extras ?: return null
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        if (title.isBlank() ||
            title.equals("WhatsApp", ignoreCase = true) ||
            title.equals("WhatsApp Business", ignoreCase = true)
        ) {
            return null
        }

        val messagesArray = getParcelableBundleArray(extras, Notification.EXTRA_MESSAGES)
        if (!messagesArray.isNullOrEmpty()) {
            val lastBundle = messagesArray.lastOrNull()
            val lastText = lastBundle?.getCharSequence("text")?.toString()?.trim().orEmpty()
            val senderPerson = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                @Suppress("DEPRECATION")
                lastBundle?.getParcelable<android.app.Person>("sender_person")?.name?.toString()?.trim()
            } else {
                null
            } ?: lastBundle?.getCharSequence("sender")?.toString()?.trim()

            if (senderPerson != null &&
                (senderPerson.equals("You", ignoreCase = true) || senderPerson == "आप")
            ) {
                return null
            }

            if (lastText.isNotBlank() && !isNonReplyablePlaceholder(lastText)) {
                val effectiveSender = if (!senderPerson.isNullOrBlank() && senderPerson != title) {
                    "$title ($senderPerson)"
                } else {
                    title
                }
                return effectiveSender to lastText
            }
        }

        val fallbackText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()

        if (fallbackText.isBlank() || isNonReplyablePlaceholder(fallbackText)) {
            return null
        }
        return title to fallbackText
    }

    private fun isNonReplyablePlaceholder(text: String): Boolean {
        val lower = text.lowercase()
        return lower == "checking for new messages" ||
            lower.endsWith("new messages") ||
            lower == "missed voice call" ||
            lower == "missed video call"
    }

    @Suppress("DEPRECATION")
    private fun getParcelableBundleArray(extras: Bundle, key: String): Array<Bundle>? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            extras.getParcelableArray(key, Bundle::class.java)
        } else {
            extras.getParcelableArray(key)?.mapNotNull { it as? Bundle }?.toTypedArray()
        }
    }
}
