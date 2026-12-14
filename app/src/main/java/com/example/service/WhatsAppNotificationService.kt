package com.example.service

import android.app.Notification
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.example.config.Constants
import com.example.data.AssistantRuntimeHub
import com.example.data.CapturedNotification
import com.example.data.LogLevel
import com.example.data.SecureConfigRepository
import com.example.data.UserMemoryRepository
import com.example.network.GeminiDirectClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Universal Notification Inspector ("Kundli") + WhatsApp Auto-Reply Loop Listener.
 * Captures rich notification details across Phone Calls, SMS, WhatsApp, Instagram, Facebook,
 * YouTube, and other apps while keeping the hands-free WhatsApp AI reply loop running cleanly.
 */
class WhatsAppNotificationService : NotificationListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val geminiClient = GeminiDirectClient()

    override fun onListenerConnected() {
        super.onListenerConnected()
        AssistantRuntimeHub.updateNotificationListenerStatus(true)
        AssistantRuntimeHub.addLog(
            LogLevel.INFO,
            "Notification Inspector Connected",
            "Capturing full notification details & monitoring WhatsApp auto-replies."
        )
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        AssistantRuntimeHub.updateNotificationListenerStatus(false)
        AssistantRuntimeHub.addLog(
            LogLevel.WARNING,
            "Notification Listener Disconnected",
            "Re-enable Notification Access in Setup if notifications stop updating."
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val packageName = sbn.packageName ?: return
        if (packageName == applicationContext.packageName) return

        val notification = sbn.notification ?: return
        val flags = notification.flags
        if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        // Capture universal notification details for all apps (calls, SMS, social, WhatsApp, YouTube, etc.)
        recordUniversalNotification(packageName, notification, sbn.postTime)

        // Skip ongoing foreground banners for auto-reply logic
        if ((flags and Notification.FLAG_ONGOING_EVENT) != 0) return
        if (packageName !in Constants.WHATSAPP_PACKAGES) return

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
        val memoryContext = UserMemoryRepository.getInstance(applicationContext).buildMemoryPromptContext()
        val contentIntent = notification.contentIntent

        serviceScope.launch {
            val result = geminiClient.generateWhatsAppReply(
                apiKey = config.geminiApiKey,
                candidateModels = config.orderedCandidateModels(),
                sender = chatTitle,
                incomingMessage = incomingText,
                history = historySnapshot,
                systemInstruction = config.customSystemPrompt,
                memoryContext = memoryContext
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

    private fun recordUniversalNotification(
        packageName: String,
        notification: Notification,
        postTimeMs: Long
    ) {
        val extras = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val normalText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()

        val msgFromHistory = getParcelableBundleArray(extras, Notification.EXTRA_MESSAGES)
            ?.lastOrNull()
            ?.getCharSequence("text")
            ?.toString()
            ?.trim()
            .orEmpty()

        val message = msgFromHistory.ifBlank { bigText }.ifBlank { normalText }.ifBlank { subText }
        if (title.isBlank() && message.isBlank()) return
        if (isNonReplyablePlaceholder(message) && !message.contains("call", ignoreCase = true)) return

        val appName = runCatching {
            val info = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(packageName)

        val category = when {
            notification.category == Notification.CATEGORY_CALL ||
                packageName.contains("dialer") || packageName.contains("telecom") ||
                message.contains("incoming call", ignoreCase = true) ||
                message.contains("video call", ignoreCase = true) ||
                message.contains("voice call", ignoreCase = true) -> "Call"
            packageName in Constants.WHATSAPP_PACKAGES -> "WhatsApp"
            packageName.contains("messaging") || packageName.contains("mms") ||
                packageName.contains("sms") -> "SMS"
            packageName == Constants.PACKAGE_INSTAGRAM -> "Instagram"
            packageName == Constants.PACKAGE_FACEBOOK || packageName == Constants.PACKAGE_MESSENGER -> "Facebook"
            packageName == Constants.PACKAGE_YOUTUBE -> "YouTube"
            else -> notification.category ?: "App"
        }

        if (category == "Call") {
            val actions = notification.actions.orEmpty()
            var answerIntent: android.app.PendingIntent? = null
            var declineIntent: android.app.PendingIntent? = null
            for (act in actions) {
                val label = act.title?.toString()?.lowercase().orEmpty()
                when {
                    label.contains("answer") || label.contains("accept") || label.contains("pick") -> {
                        answerIntent = act.actionIntent
                    }
                    label.contains("decline") || label.contains("reject") ||
                        label.contains("dismiss") || label.contains("hang") || label.contains("end") -> {
                        declineIntent = act.actionIntent
                    }
                }
            }
            if (answerIntent != null || declineIntent != null) {
                AssistantRuntimeHub.recordCallNotificationActions(answerIntent, declineIntent)
            }
        }

        val timeFmt = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date(postTimeMs))
        AssistantRuntimeHub.recordCapturedNotification(
            CapturedNotification(
                id = AssistantRuntimeHub.nextId(),
                packageName = packageName,
                appName = appName,
                title = title.ifBlank { appName },
                sender = title,
                message = message.ifBlank { title },
                category = category,
                timestamp = timeFmt,
                timestampMs = postTimeMs
            )
        )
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
