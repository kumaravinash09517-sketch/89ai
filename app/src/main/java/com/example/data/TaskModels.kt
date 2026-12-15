package com.example.data

enum class StepStatus {
    PENDING,
    RUNNING,
    DONE,
    FAILED,
    SKIPPED
}

enum class AvatarExpression {
    IDLE,
    LISTENING,
    SPEAKING,
    GREETING_WAVE,
    THINKING_WORKING,
    HAPPY_SUCCESS,
    EMPHATIC_ALERT
}

/**
 * Voice reply output mode:
 * - [DEVICE_TTS] (Option 1): Direct on-device voice pack / Android TextToSpeech.
 * - [GEMINI_AUDIO_PRIORITY] (Option 2, Startup Default): Prioritizes Gemini natural audio output
 *   with automatic high-quality device voice pack / TTS fallback.
 */
enum class VoiceOutputMode {
    DEVICE_TTS,
    GEMINI_AUDIO_PRIORITY
}

data class VoiceEngineOption(
    val packageName: String,
    val label: String
)

data class VoicePackageOption(
    val name: String,
    val displayLabel: String,
    val localeTag: String,
    val qualityLabel: String,
    val isNaturalOrFemale: Boolean,
    val requiresNetwork: Boolean
)

enum class StepActionType {
    OPEN_APP,
    WAIT_FOR_APP,
    INSPECT_SCREEN,
    CAPTURE_SCREEN_VISION,
    CAMERA_RECOGNIZE_USER,
    SEARCH_IN_APP,
    OPEN_CHANNEL_OR_RESULT,
    TAP_SUBSCRIBE,
    SELECT_VIDEO,
    TAP_LIKE,
    POST_COMMENT,
    TAP_ELEMENT,
    TYPE_TEXT,
    SCROLL_SCREEN,
    GLOBAL_ACTION,
    SEND_WHATSAPP_MESSAGE,
    WHATSAPP_BROADCAST,
    SEND_WHATSAPP_MEDIA,
    MAKE_CALL,
    HANDLE_CALL,
    START_WHATSAPP_CHAT_LOOP,
    STOP_WHATSAPP_CHAT_LOOP,
    AI_TO_AI_CHAT,
    SOCIAL_MEDIA_ACTION,
    WEB_SEARCH,
    OPEN_SETTINGS,
    TOGGLE_DEVICE_SETTING,
    SEARCH_CONTACTS,
    SEARCH_FILES,
    INSPECT_NOTIFICATIONS,
    SAVE_MEMORY,
    RECALL_MEMORY,
    CREATE_CODE_FILE,
    CODE_APP_AUTOMATE,
    CHECK_UTILITY_INFO,
    GAME_INTERACT,
    PLAY_LUDO_TURN,
    ANSWER_CONVERSATION,
    WAIT
}

data class PlannedStep(
    val id: Long,
    val index: Int,
    val action: StepActionType,
    val label: String,
    val target: String = "",
    val payload: String = "",
    val status: StepStatus = StepStatus.PENDING,
    val detail: String = ""
)

data class ScreenElementInfo(
    val label: String,
    val viewId: String,
    val className: String,
    val isClickable: Boolean,
    val isEditable: Boolean,
    val isScrollable: Boolean,
    val centerX: Int,
    val centerY: Int,
    val windowIndex: Int = 0
)

data class ScreenSnapshot(
    val packageName: String = "",
    val appDisplayName: String = "",
    val capturedAtMs: Long = 0L,
    val totalNodes: Int = 0,
    val windowCount: Int = 0,
    val hasScrollableContainer: Boolean = false,
    val elements: List<ScreenElementInfo> = emptyList(),
    val fullVisibleText: String = "",
    val summaryText: String = "No active window inspected yet."
)

data class ConversationMessage(
    val id: Long,
    val isUser: Boolean,
    val text: String,
    val modelTag: String = "",
    val timestamp: String = ""
)

data class CapturedNotification(
    val id: Long,
    val packageName: String,
    val appName: String,
    val title: String,
    val sender: String,
    val message: String,
    val category: String,
    val timestamp: String,
    val timestampMs: Long
)

data class UserProfileMemory(
    val userName: String = "Avinash",
    val preferredAddress: String = "Avinash sir",
    val locationContext: String = "",
    val bioNotes: String = "",
    val customFacts: List<String> = emptyList(),
    val recentTaskMemories: List<String> = emptyList()
)
