package com.example.data

import com.example.config.Constants
import com.example.network.GeminiContent
import com.example.network.GeminiPart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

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
    val overlayPermissionGranted: Boolean = false,
    val overlayRunning: Boolean = false,
    val microphonePermissionGranted: Boolean = false,
    val notificationPostPermissionGranted: Boolean = true,
    val isExecutingSteps: Boolean = false,
    val overlayStatusText: String = "Ready • Tap mic or type a command",
    val activeConversationsCount: Int = 0,
    val totalRepliesSent: Int = 0,
    val lastVoiceCommand: String = ""
)

/**
 * Thread-safe runtime coordinator for Assistant 89:
 * - Multi-step queue state & abort control
 * - Floating overlay status & service readiness
 * - WhatsApp per-chat context history & self-echo loop protection
 * - Live execution activity log
 */
object AssistantRuntimeHub {

    private val chatHistories = ConcurrentHashMap<String, MutableList<GeminiContent>>()
    private val lastIncomingByChat = ConcurrentHashMap<String, Pair<String, Long>>()
    private val lastSentByChat = ConcurrentHashMap<String, Pair<String, Long>>()
    private val lastReplyTimeByChat = ConcurrentHashMap<String, Long>()

    private val _logs = MutableStateFlow<List<ActivityLogEntry>>(emptyList())
    val logs: StateFlow<List<ActivityLogEntry>> = _logs.asStateFlow()

    private val _serviceStatus = MutableStateFlow(ServiceRuntimeStatus())
    val serviceStatus: StateFlow<ServiceRuntimeStatus> = _serviceStatus.asStateFlow()

    private val _stepQueue = MutableStateFlow<List<PlannedStep>>(emptyList())
    val stepQueue: StateFlow<List<PlannedStep>> = _stepQueue.asStateFlow()

    private val _pendingReply = MutableStateFlow<PendingWhatsAppReply?>(null)
    val pendingReply: StateFlow<PendingWhatsAppReply?> = _pendingReply.asStateFlow()

    private val abortFlag = AtomicBoolean(false)
    private var sequenceId = 0L

    fun updatePermissionStates(
        accessibilityConnected: Boolean = _serviceStatus.value.accessibilityConnected,
        notificationListenerConnected: Boolean = _serviceStatus.value.notificationListenerConnected,
        overlayPermissionGranted: Boolean = _serviceStatus.value.overlayPermissionGranted,
        microphonePermissionGranted: Boolean = _serviceStatus.value.microphonePermissionGranted,
        notificationPostPermissionGranted: Boolean = _serviceStatus.value.notificationPostPermissionGranted
    ) {
        _serviceStatus.value = _serviceStatus.value.copy(
            accessibilityConnected = accessibilityConnected,
            notificationListenerConnected = notificationListenerConnected,
            overlayPermissionGranted = overlayPermissionGranted,
            microphonePermissionGranted = microphonePermissionGranted,
            notificationPostPermissionGranted = notificationPostPermissionGranted
        )
    }

    fun updateAccessibilityStatus(connected: Boolean) {
        _serviceStatus.value = _serviceStatus.value.copy(accessibilityConnected = connected)
    }

    fun updateNotificationListenerStatus(connected: Boolean) {
        _serviceStatus.value = _serviceStatus.value.copy(notificationListenerConnected = connected)
    }

    fun updateOverlayRunning(running: Boolean) {
        _serviceStatus.value = _serviceStatus.value.copy(overlayRunning = running)
    }

    fun setOverlayStatus(text: String) {
        _serviceStatus.value = _serviceStatus.value.copy(overlayStatusText = text)
    }

    fun setExecutingSteps(executing: Boolean) {
        _serviceStatus.value = _serviceStatus.value.copy(isExecutingSteps = executing)
    }

    fun recordVoiceCommand(transcript: String) {
        _serviceStatus.value = _serviceStatus.value.copy(lastVoiceCommand = transcript)
    }

    fun setPlannedSteps(steps: List<PlannedStep>) {
        abortFlag.set(false)
        _stepQueue.value = steps
    }

    fun updateStepStatus(stepId: Long, status: StepStatus, detail: String = "") {
        _stepQueue.value = _stepQueue.value.map { step ->
            if (step.id == stepId) {
                step.copy(
                    status = status,
                    detail = detail.ifBlank { step.detail }
                )
            } else {
                step
            }
        }
    }

    fun requestAbort() {
        abortFlag.set(true)
        _serviceStatus.value = _serviceStatus.value.copy(
            isExecutingSteps = false,
            overlayStatusText = "Stopped by user"
        )
        _stepQueue.value = _stepQueue.value.map { step ->
            if (step.status == StepStatus.PENDING || step.status == StepStatus.RUNNING) {
                step.copy(status = StepStatus.SKIPPED, detail = "Stopped by user")
            } else {
                step
            }
        }
    }

    fun isAbortRequested(): Boolean = abortFlag.get()

    fun resetAbort() {
        abortFlag.set(false)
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
        _logs.value = (listOf(entry) + _logs.value).take(Constants.MAX_ACTIVITY_LOGS)
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun shouldProcessIncomingMessage(chatKey: String, normalizedMessage: String): Boolean {
        val now = System.currentTimeMillis()
        if (normalizedMessage.isBlank()) return false

        val lastSent = lastSentByChat[chatKey]
        if (lastSent != null) {
            val (sentText, sentAt) = lastSent
            if (now - sentAt <= Constants.SELF_ECHO_WINDOW_MS &&
                (normalizedMessage == sentText.trim() || normalizedMessage.endsWith(sentText.trim()))
            ) {
                return false
            }
        }

        val lastIncoming = lastIncomingByChat[chatKey]
        if (lastIncoming != null) {
            val (prevMsg, prevTime) = lastIncoming
            if (prevMsg == normalizedMessage && now - prevTime <= Constants.DUPLICATE_MESSAGE_WINDOW_MS) {
                return false
            }
        }

        val lastReplyAt = lastReplyTimeByChat[chatKey] ?: 0L
        if (now - lastReplyAt < Constants.REPLY_COOLDOWN_MS) {
            return false
        }

        lastIncomingByChat[chatKey] = normalizedMessage to now
        return true
    }

    fun getHistorySnapshot(chatKey: String): List<GeminiContent> {
        val list = chatHistories[chatKey] ?: return emptyList()
        synchronized(list) {
            return list.toList()
        }
    }

    fun appendConversationTurn(chatKey: String, userMessage: String, modelReply: String) {
        val list = chatHistories.getOrPut(chatKey) { mutableListOf() }
        synchronized(list) {
            list.add(GeminiContent(role = "user", parts = listOf(GeminiPart(text = userMessage))))
            list.add(GeminiContent(role = "model", parts = listOf(GeminiPart(text = modelReply))))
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
    fun nextId(): Long {
        sequenceId += 1L
        return sequenceId
    }
}
