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
import com.example.network.RenderApiClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class WhatsAppNotificationService : NotificationListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val renderApiClient = RenderApiClient()

    override fun onListenerConnected() {
        super.onListenerConnected()
        AssistantRuntimeHub.updateNotificationListenerStatus(true)
        AssistantRuntimeHub.addLog(
            LogLevel.INFO,
            "Notification Listener Connected",
            "Monitoring WhatsApp & WhatsApp Business incoming chats."
        )
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        AssistantRuntimeHub.updateNotificationListenerStatus(false)
        AssistantRuntimeHub.addLog(
            LogLevel.WARNING,
            "Notification Listener Disconnected",
            "Re-enable Notification Access if WhatsApp events stop."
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
        // Ignore ongoing call/recording/backup notifications and multi-chat summary headers
        if ((flags and Notification.FLAG_ONGOING_EVENT) != 0) return
        if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val configRepo = SecureConfigRepository.getInstance(applicationContext)
        val config = configRepo.currentConfig
        if (!config.autoReplyEnabled) return

        if (!config.isReadyForAutoReply) {
            AssistantRuntimeHub.addLog(
                LogLevel.WARNING,
                "Configuration Incomplete",
                "Add Gemini API Key and Render Server URL to reply automatically."
            )
            return
        }

        val extracted = extractIncomingMessage(notification) ?: return
        val chatTitle = extracted.first
        val incomingText = extracted.second
        val chatKey = "$packageName::$chatTitle"

        if (!AssistantRuntimeHub.shouldProcessIncomingMessage(chatKey, incomingText)) {
            return
        }

        AssistantRuntimeHub.addLog(
            LogLevel.INFO,
            "Incoming from $chatTitle",
            incomingText.take(120)
        )

        val historySnapshot = AssistantRuntimeHub.getHistorySnapshot(chatKey)
        val contentIntent = notification.contentIntent

        serviceScope.launch {
            val result = renderApiClient.generateReply(
                rawServerUrl = config.renderServerUrl,
                apiKey = config.geminiApiKey,
                model = config.selectedModel,
                sender = chatTitle,
                message = incomingText,
                history = historySnapshot,
                systemInstruction = config.customSystemPrompt
            )

            // Re-verify the user didn't tap Stop while waiting for Render/Gemini
            if (!configRepo.currentConfig.autoReplyEnabled) {
                AssistantRuntimeHub.addLog(
                    LogLevel.WARNING,
                    "Reply Aborted",
                    "Auto-Reply was stopped before sending to $chatTitle."
                )
                return@launch
            }

            result.onSuccess { generatedReply ->
                AssistantRuntimeHub.appendConversationTurn(chatKey, incomingText, generatedReply)
                AssistantRuntimeHub.enqueueReply(packageName, chatTitle, generatedReply)
                AssistantRuntimeHub.addLog(
                    LogLevel.INFO,
                    "AI Reply Ready (${config.selectedModel})",
                    generatedReply.take(120)
                )

                try {
                    contentIntent?.send()
                } catch (e: Exception) {
                    AssistantRuntimeHub.addLog(
                        LogLevel.WARNING,
                        "Chat Launch Warning",
                        "Could not open chat window automatically: ${e.message ?: "unknown"}"
                    )
                }
            }.onFailure { err ->
                AssistantRuntimeHub.addLog(
                    LogLevel.ERROR,
                    "Render / Gemini Error",
                    err.message ?: "Failed to generate reply"
                )
            }
        }
    }

    private fun extractIncomingMessage(notification: Notification): Pair<String, String>? {
        val extras = notification.extras ?: return null
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        if (title.isBlank() || title.equals("WhatsApp", ignoreCase = true) ||
            title.equals("WhatsApp Business", ignoreCase = true)
        ) {
            return null
        }

        // Prefer MessagingStyle bundle array on API 24+ to capture exact last sender & text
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

            // Ignore self-authored notifications if WhatsApp marks sender as "You"
            if (senderPerson != null &&
                (senderPerson.equals("You", ignoreCase = true) || senderPerson == "आप")
            ) {
                return null
            }

            if (lastText.isNotBlank() && !isNonReplyableAttachmentPlaceholder(lastText)) {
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

        if (fallbackText.isBlank() || isNonReplyableAttachmentPlaceholder(fallbackText)) {
            return null
        }
        return title to fallbackText
    }

    private fun isNonReplyableAttachmentPlaceholder(text: String): Boolean {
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
