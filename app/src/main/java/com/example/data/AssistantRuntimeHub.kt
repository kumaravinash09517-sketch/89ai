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
    val contactsPermissionGranted: Boolean = false,
    val cameraPermissionGranted: Boolean = false,
    val safFolderGranted: Boolean = false,
    val screenVisionProjectionActive: Boolean = false,
    val notificationPostPermissionGranted: Boolean = true,
    val isExecutingSteps: Boolean = false,
    val isListeningVoice: Boolean = false,
    val isSpeakingTts: Boolean = false,
    val voiceOutputMode: VoiceOutputMode = VoiceOutputMode.GEMINI_AUDIO_PRIORITY,
    val manualTtsEnabled: Boolean = false,
    val voiceEngineDetail: String = "Gemini Natural Voice Active • Warm Companion (TTS OFF)",
    val deviceVoicePackReady: Boolean = false,
    val availableTtsEngines: List<VoiceEngineOption> = emptyList(),
    val availableVoicePackages: List<VoicePackageOption> = emptyList(),
    val geminiAudioRateLimitUntilMs: Long = 0L,
    val liveScreenMonitorActive: Boolean = false,
    val lastScreenRefreshMs: Long = 0L,
    val verifiedClicksCount: Int = 0,
    val avatarExpression: AvatarExpression = AvatarExpression.IDLE,
    val activeMicOwner: String = "",
    val overlayStatusText: String = "89 Ready • Live screen & Gemini Voice active",
    val latestAssistantReply: String = "",
    val activeConversationsCount: Int = 0,
    val totalRepliesSent: Int = 0,
    val capturedNotificationsCount: Int = 0,
    val lastVoiceCommand: String = "",
    val lastGeneratedFilePath: String = ""
)

/**
 * Thread-safe runtime coordinator for Assistant 89:
 * - Multi-step queue state & abort control
 * - Full-screen UI snapshot & conversational Q&A memory
 * - Universal notification inspector store ("Kundli")
 * - Single-owner voice microphone coordination across MainActivity and OverlayService
 * - WhatsApp per-chat context history & self-echo loop protection
 */
object AssistantRuntimeHub {

    private val chatHistories = ConcurrentHashMap<String, MutableList<GeminiContent>>()
    private val lastIncomingByChat = ConcurrentHashMap<String, Pair<String, Long>>()
    private val lastSentByChat = ConcurrentHashMap<String, Pair<String, Long>>()
    private val lastReplyTimeByChat = ConcurrentHashMap<String, Long>()
    private val assistantDialogHistory = mutableListOf<GeminiContent>()

    private val _logs = MutableStateFlow<List<ActivityLogEntry>>(emptyList())
    val logs: StateFlow<List<ActivityLogEntry>> = _logs.asStateFlow()

    private val _serviceStatus = MutableStateFlow(ServiceRuntimeStatus())
    val serviceStatus: StateFlow<ServiceRuntimeStatus> = _serviceStatus.asStateFlow()

    private val _stepQueue = MutableStateFlow<List<PlannedStep>>(emptyList())
    val stepQueue: StateFlow<List<PlannedStep>> = _stepQueue.asStateFlow()

    private val _pendingReply = MutableStateFlow<PendingWhatsAppReply?>(null)
    val pendingReply: StateFlow<PendingWhatsAppReply?> = _pendingReply.asStateFlow()

    private val _screenSnapshot = MutableStateFlow(ScreenSnapshot())
    val screenSnapshot: StateFlow<ScreenSnapshot> = _screenSnapshot.asStateFlow()

    private val _conversation = MutableStateFlow<List<ConversationMessage>>(emptyList())
    val conversation: StateFlow<List<ConversationMessage>> = _conversation.asStateFlow()

    private val _capturedNotifications = MutableStateFlow<List<CapturedNotification>>(emptyList())
    val capturedNotifications: StateFlow<List<CapturedNotification>> = _capturedNotifications.asStateFlow()

    private val abortFlag = AtomicBoolean(false)
    private var sequenceId = 0L
    private var activeVoiceStopCallback: (() -> Unit)? = null

    @Volatile
    private var latestCallAnswerIntent: android.app.PendingIntent? = null

    @Volatile
    private var latestCallDeclineIntent: android.app.PendingIntent? = null

    @Volatile
    private var latestCallTimestampMs: Long = 0L

    fun recordCallNotificationActions(
        answerIntent: android.app.PendingIntent?,
        declineIntent: android.app.PendingIntent?
    ) {
        if (answerIntent != null) latestCallAnswerIntent = answerIntent
        if (declineIntent != null) latestCallDeclineIntent = declineIntent
        latestCallTimestampMs = System.currentTimeMillis()
    }

    fun consumeLatestCallAction(accept: Boolean): Boolean {
        if (System.currentTimeMillis() - latestCallTimestampMs > 90_000L) return false
        val intent = if (accept) latestCallAnswerIntent else latestCallDeclineIntent
        return runCatching {
            intent?.send()
            intent != null
        }.getOrDefault(false)
    }

    fun updatePermissionStates(
        accessibilityConnected: Boolean = _serviceStatus.value.accessibilityConnected,
        notificationListenerConnected: Boolean = _serviceStatus.value.notificationListenerConnected,
        overlayPermissionGranted: Boolean = _serviceStatus.value.overlayPermissionGranted,
        microphonePermissionGranted: Boolean = _serviceStatus.value.microphonePermissionGranted,
        contactsPermissionGranted: Boolean = _serviceStatus.value.contactsPermissionGranted,
        cameraPermissionGranted: Boolean = _serviceStatus.value.cameraPermissionGranted,
        safFolderGranted: Boolean = _serviceStatus.value.safFolderGranted,
        notificationPostPermissionGranted: Boolean = _serviceStatus.value.notificationPostPermissionGranted
    ) {
        _serviceStatus.value = _serviceStatus.value.copy(
            accessibilityConnected = accessibilityConnected,
            notificationListenerConnected = notificationListenerConnected,
            overlayPermissionGranted = overlayPermissionGranted,
            microphonePermissionGranted = microphonePermissionGranted,
            contactsPermissionGranted = contactsPermissionGranted,
            cameraPermissionGranted = cameraPermissionGranted,
            safFolderGranted = safFolderGranted,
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

    fun updateScreenVisionProjectionActive(active: Boolean) {
        _serviceStatus.value = _serviceStatus.value.copy(screenVisionProjectionActive = active)
    }

    fun setAvatarExpression(expression: AvatarExpression) {
        _serviceStatus.value = _serviceStatus.value.copy(avatarExpression = expression)
    }

    fun setOverlayStatus(text: String) {
        _serviceStatus.value = _serviceStatus.value.copy(overlayStatusText = text)
    }

    fun setExecutingSteps(executing: Boolean) {
        val nextExpr = when {
            executing -> AvatarExpression.THINKING_WORKING
            _serviceStatus.value.isSpeakingTts -> AvatarExpression.SPEAKING
            _serviceStatus.value.isListeningVoice -> AvatarExpression.LISTENING
            else -> AvatarExpression.IDLE
        }
        _serviceStatus.value = _serviceStatus.value.copy(
            isExecutingSteps = executing,
            avatarExpression = nextExpr
        )
    }

    fun setSpeakingTts(speaking: Boolean) {
        val nextExpr = when {
            speaking -> AvatarExpression.SPEAKING
            _serviceStatus.value.isExecutingSteps -> AvatarExpression.THINKING_WORKING
            _serviceStatus.value.isListeningVoice -> AvatarExpression.LISTENING
            else -> AvatarExpression.IDLE
        }
        _serviceStatus.value = _serviceStatus.value.copy(
            isSpeakingTts = speaking,
            avatarExpression = nextExpr
        )
    }

    @Synchronized
    fun claimMicrophoneOwner(owner: String, stopCallback: () -> Unit) {
        val currentOwner = _serviceStatus.value.activeMicOwner
        if (currentOwner.isNotBlank() && currentOwner != owner) {
            runCatching { activeVoiceStopCallback?.invoke() }
        }
        activeVoiceStopCallback = stopCallback
        _serviceStatus.value = _serviceStatus.value.copy(
            activeMicOwner = owner,
            isListeningVoice = true,
            avatarExpression = AvatarExpression.LISTENING
        )
    }

    @Synchronized
    fun releaseMicrophoneOwner(owner: String, listening: Boolean = false) {
        if (_serviceStatus.value.activeMicOwner == owner || !listening) {
            if (!listening && _serviceStatus.value.activeMicOwner == owner) {
                activeVoiceStopCallback = null
                _serviceStatus.value = _serviceStatus.value.copy(
                    activeMicOwner = "",
                    isListeningVoice = false,
                    avatarExpression = if (_serviceStatus.value.isSpeakingTts) {
                        AvatarExpression.SPEAKING
                    } else if (_serviceStatus.value.isExecutingSteps) {
                        AvatarExpression.THINKING_WORKING
                    } else {
                        AvatarExpression.IDLE
                    }
                )
            } else {
                _serviceStatus.value = _serviceStatus.value.copy(isListeningVoice = listening)
            }
        }
    }

    fun updateScreenSnapshot(snapshot: ScreenSnapshot) {
        _screenSnapshot.value = snapshot
        _serviceStatus.value = _serviceStatus.value.copy(lastScreenRefreshMs = snapshot.capturedAtMs)
    }

    fun updateLiveScreenMonitor(active: Boolean) {
        _serviceStatus.value = _serviceStatus.value.copy(liveScreenMonitorActive = active)
    }

    fun recordVerifiedClick() {
        _serviceStatus.value = _serviceStatus.value.copy(
            verifiedClicksCount = _serviceStatus.value.verifiedClicksCount + 1
        )
    }

    fun updateVoiceStatus(
        mode: VoiceOutputMode = _serviceStatus.value.voiceOutputMode,
        manualTtsEnabled: Boolean = _serviceStatus.value.manualTtsEnabled,
        detail: String = _serviceStatus.value.voiceEngineDetail,
        devicePackReady: Boolean = _serviceStatus.value.deviceVoicePackReady
    ) {
        _serviceStatus.value = _serviceStatus.value.copy(
            voiceOutputMode = mode,
            manualTtsEnabled = manualTtsEnabled,
            voiceEngineDetail = detail,
            deviceVoicePackReady = devicePackReady
        )
    }

    fun updateAvailableVoiceCatalog(
        engines: List<VoiceEngineOption>,
        packages: List<VoicePackageOption>
    ) {
        _serviceStatus.value = _serviceStatus.value.copy(
            availableTtsEngines = engines,
            availableVoicePackages = packages
        )
    }

    fun updateAudioRateLimitUntil(untilMs: Long) {
        _serviceStatus.value = _serviceStatus.value.copy(geminiAudioRateLimitUntilMs = untilMs)
    }

    fun setLastGeneratedFilePath(path: String) {
        _serviceStatus.value = _serviceStatus.value.copy(lastGeneratedFilePath = path)
    }

    fun recordVoiceCommand(transcript: String) {
        _serviceStatus.value = _serviceStatus.value.copy(lastVoiceCommand = transcript)
    }

    fun recordCapturedNotification(entry: CapturedNotification) {
        val current = _capturedNotifications.value
        val duplicateRecent = current.firstOrNull()?.let { latest ->
            latest.packageName == entry.packageName &&
                latest.title == entry.title &&
                latest.message == entry.message &&
                (entry.timestampMs - latest.timestampMs) < 3_500L
        } ?: false
        if (duplicateRecent) return

        val updated = (listOf(entry) + current).take(Constants.MAX_CAPTURED_NOTIFICATIONS)
        _capturedNotifications.value = updated
        _serviceStatus.value = _serviceStatus.value.copy(capturedNotificationsCount = updated.size)
    }

    fun clearCapturedNotifications() {
        _capturedNotifications.value = emptyList()
        _serviceStatus.value = _serviceStatus.value.copy(capturedNotificationsCount = 0)
    }

    fun appendAssistantConversation(userText: String, assistantText: String, modelTag: String = "") {
        val formatter = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        val nowStr = formatter.format(Date())
        val items = mutableListOf<ConversationMessage>()
        if (userText.isNotBlank()) {
            items.add(
                ConversationMessage(
                    id = nextId(),
                    isUser = true,
                    text = userText.trim(),
                    timestamp = nowStr
                )
            )
        }
        if (assistantText.isNotBlank()) {
            items.add(
                ConversationMessage(
                    id = nextId(),
                    isUser = false,
                    text = assistantText.trim(),
                    modelTag = modelTag,
                    timestamp = nowStr
                )
            )
        }
        _conversation.value = (_conversation.value + items).takeLast(Constants.MAX_CONVERSATION_ITEMS)
        if (assistantText.isNotBlank()) {
            _serviceStatus.value = _serviceStatus.value.copy(latestAssistantReply = assistantText.trim())
        }

        synchronized(assistantDialogHistory) {
            if (userText.isNotBlank()) {
                assistantDialogHistory.add(
                    GeminiContent(role = "user", parts = listOf(GeminiPart(text = userText.trim())))
                )
            }
            if (assistantText.isNotBlank()) {
                assistantDialogHistory.add(
                    GeminiContent(role = "model", parts = listOf(GeminiPart(text = assistantText.trim())))
                )
            }
            while (assistantDialogHistory.size > 14) {
                assistantDialogHistory.removeAt(0)
            }
        }
    }

    fun getAssistantDialogHistorySnapshot(): List<GeminiContent> {
        synchronized(assistantDialogHistory) {
            return assistantDialogHistory.toList()
        }
    }

    fun clearAssistantConversation() {
        _conversation.value = emptyList()
        synchronized(assistantDialogHistory) {
            assistantDialogHistory.clear()
        }
        _serviceStatus.value = _serviceStatus.value.copy(latestAssistantReply = "")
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
