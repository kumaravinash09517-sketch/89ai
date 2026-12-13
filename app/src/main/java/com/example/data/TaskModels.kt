package com.example.data

enum class StepStatus {
    PENDING,
    RUNNING,
    DONE,
    FAILED,
    SKIPPED
}

enum class StepActionType {
    OPEN_APP,
    WAIT_FOR_APP,
    INSPECT_SCREEN,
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
    SEND_WHATSAPP_MEDIA,
    MAKE_CALL,
    START_WHATSAPP_CHAT_LOOP,
    STOP_WHATSAPP_CHAT_LOOP,
    WEB_SEARCH,
    OPEN_SETTINGS,
    CREATE_CODE_FILE,
    CHECK_UTILITY_INFO,
    GAME_INTERACT,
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
    val centerY: Int
)

data class ScreenSnapshot(
    val packageName: String = "",
    val appDisplayName: String = "",
    val capturedAtMs: Long = 0L,
    val totalNodes: Int = 0,
    val hasScrollableContainer: Boolean = false,
    val elements: List<ScreenElementInfo> = emptyList(),
    val summaryText: String = "No active window inspected yet."
)

data class ConversationMessage(
    val id: Long,
    val isUser: Boolean,
    val text: String,
    val modelTag: String = "",
    val timestamp: String = ""
)
