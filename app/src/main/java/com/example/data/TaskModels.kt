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
    SEARCH_IN_APP,
    OPEN_CHANNEL_OR_RESULT,
    TAP_SUBSCRIBE,
    SELECT_VIDEO,
    TAP_LIKE,
    POST_COMMENT,
    SEND_WHATSAPP_MESSAGE,
    START_WHATSAPP_CHAT_LOOP,
    STOP_WHATSAPP_CHAT_LOOP,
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
