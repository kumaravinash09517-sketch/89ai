package com.example.data

import com.example.config.Constants
import com.example.network.ChatHistoryItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class LogLevel {
    INFO,
    SUCCESS,
    WARNING,
    ERROR
}

data class ActivityLogEntry(
    val id: Long,
    val timestamp: String,
    val level: LogLevel,
    val title: String,
    val detail: String
)

data class PendingWhatsAppReply(
    val id: Long,
    val packageName: String,
    val chatTitle: String,
    val replyText: String,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class ServiceRuntimeStatus(
    val accessibilityConnected: Boolean = false,
    val notificationListenerConnected: Boolean = false,
    val activeConversationsCount: Int = 0,
    val totalRepliesSent: Int = 0,
    val lastVoiceCommand: String = ""
)

/**
 * Thread-safe singleton coordinating live service states, activity logs,
 * per-chat conversation context history, self-reply loop protection,
 * and pending accessibility dispatch queue.
 */
object AssistantRuntimeHub {

    private val chatHistories = ConcurrentHashMap<String, MutableList<ChatHistoryItem>>()
    private val lastIncomingByChat = ConcurrentHashMap<String, Pair<String, Long>>()
    private val lastSentByChat = ConcurrentHashMap<String, Pair<String, Long>>()
    private val lastReplyTimeByChat = ConcurrentHashMap<String, Long>()

    private val _logs = MutableStateFlow<List<ActivityLogEntry>>(emptyList())
    val logs: StateFlow<List<ActivityLogEntry>> = _logs.asStateFlow()

    private val _serviceStatus = MutableStateFlow(ServiceRuntimeStatus())
    val serviceStatus: StateFlow<ServiceRuntimeStatus> = _serviceStatus.asStateFlow()

    private val _pendingReply = MutableStateFlow<PendingWhatsAppReply?>(null)
    val pendingReply: StateFlow<PendingWhatsAppReply?> = _pendingReply.asStateFlow()

    private var sequenceId = 0L

    fun updateAccessibilityStatus(connected: Boolean) {
        _serviceStatus.value = _serviceStatus.value.copy(accessibilityConnected = connected)
    }

    fun updateNotificationListenerStatus(connected: Boolean) {
        _serviceStatus.value = _serviceStatus.value.copy(notificationListenerConnected = connected)
    }

    fun recordVoiceCommand(transcript: String) {
        _serviceStatus.value = _serviceStatus.value.copy(lastVoiceCommand = transcript)
    }

    fun addLog(level: LogLevel, title: String, detail: String) {
        val formatter = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        val entry = ActivityLogEntry(
            id = nextId(),
            timestamp = formatter.format(Date()),
            level = level,
            title = title,
            detail = detail
        )
        val updated = (listOf(entry) + _logs.value).take(Constants.MAX_ACTIVITY_LOGS)
        _logs.value = updated
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    /**
     * Checks whether an incoming notification text should be processed,
     * rejecting echoes of our own sent messages and rapid duplicate notifications.
     */
    fun shouldProcessIncomingMessage(chatKey: String, normalizedMessage: String): Boolean {
        val now = System.currentTimeMillis()
        if (normalizedMessage.isBlank()) return false

        // 1. Ignore echoes of our own last sent reply
        val lastSent = lastSentByChat[chatKey]
        if (lastSent != null) {
            val (sentText, sentAt) = lastSent
            if (now - sentAt <= Constants.SELF_ECHO_WINDOW_MS &&
                (normalizedMessage == sentText.trim() || normalizedMessage.endsWith(sentText.trim()))
            ) {
                return false
            }
        }

        // 2. Ignore duplicate notification re-posts for the exact same message
        val lastIncoming = lastIncomingByChat[chatKey]
        if (lastIncoming != null) {
            val (prevMsg, prevTime) = lastIncoming
            if (prevMsg == normalizedMessage && now - prevTime <= Constants.DUPLICATE_MESSAGE_WINDOW_MS) {
                return false
            }
        }

        // 3. Enforce per-chat cooldown so rapid bursts don't trigger spam loops
        val lastReplyAt = lastReplyTimeByChat[chatKey] ?: 0L
        if (now - lastReplyAt < Constants.REPLY_COOLDOWN_MS) {
            return false
        }

        lastIncomingByChat[chatKey] = normalizedMessage to now
        return true
    }

    fun getHistorySnapshot(chatKey: String): List<ChatHistoryItem> {
        val list = chatHistories[chatKey] ?: return emptyList()
        synchronized(list) {
            return list.toList()
        }
    }

    fun appendConversationTurn(chatKey: String, userMessage: String, modelReply: String) {
        val list = chatHistories.getOrPut(chatKey) { mutableListOf() }
        synchronized(list) {
            list.add(ChatHistoryItem(role = "user", content = userMessage))
            list.add(ChatHistoryItem(role = "model", content = modelReply))
            while (list.size > Constants.MAX_HISTORY_TURNS_PER_CHAT * 2) {
                list.removeAt(0)
            }
        }
        val now = System.currentTimeMillis()
        lastSentByChat[chatKey] = modelReply.trim() to now
        lastReplyTimeByChat[chatKey] = now

        _serviceStatus.value = _serviceStatus.value.copy(
            activeConversationsCount = chatHistories.size,
            totalRepliesSent = _serviceStatus.value.totalRepliesSent + 1
        )
    }

    fun enqueueReply(packageName: String, chatTitle: String, replyText: String) {
        _pendingReply.value = PendingWhatsAppReply(
            id = nextId(),
            packageName = packageName,
            chatTitle = chatTitle,
            replyText = replyText
        )
    }

    fun consumePendingReply(expectedId: Long): PendingWhatsAppReply? {
        val current = _pendingReply.value ?: return null
        if (current.id == expectedId) {
            _pendingReply.value = null
            return current
        }
        return null
    }

    fun clearPendingReplies() {
        _pendingReply.value = null
    }

    fun clearConversationHistory() {
        chatHistories.clear()
        lastIncomingByChat.clear()
        lastSentByChat.clear()
        lastReplyTimeByChat.clear()
        _pendingReply.value = null
        _serviceStatus.value = _serviceStatus.value.copy(activeConversationsCount = 0)
    }

    @Synchronized
    private fun nextId(): Long {
        sequenceId += 1L
        return sequenceId
    }
}
