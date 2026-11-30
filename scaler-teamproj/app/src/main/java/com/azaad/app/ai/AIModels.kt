package com.azaad.app.ai

import kotlinx.serialization.Serializable

@Serializable
enum class TargetApplication {
    CHROME,
    ANDROID_SETTINGS,
    FILES,
    WHATSAPP,
    YOUTUBE,
}

@Serializable
enum class InterpretationStatus {
    PARSED,
    NEEDS_CLARIFICATION,
    UNSUPPORTED,
}

@Serializable
enum class ScrollDirection {
    UP,
    DOWN,
    LEFT,
    RIGHT,
}

@Serializable
enum class WorkflowId {
    OPEN_APP,
    CHROME_SEARCH,
    CHROME_OPEN_URL,
    CHROME_SHOW_TABS,
    CHROME_SELECT_TAB,
    CHROME_FIND_LINK,
    CHROME_OPEN_LINK,
    CHROME_SCROLL,
    CHROME_BACK,
    FORM_FILL,
    SETTINGS_NAVIGATE,
    SETTINGS_TOGGLE,
    FILES_NAVIGATE,
    FILES_OPEN,
    WHATSAPP_FIND_CONTACT,
    WHATSAPP_OPEN_CONTACT,
    WHATSAPP_COMPOSE,
    WHATSAPP_SEND,
}

@Serializable
data class WorkflowRequest(
    val workflowId: WorkflowId,
    val application: TargetApplication,
    val targetName: String? = null,
    val literalPayload: String? = null,
    val direction: ScrollDirection? = null,
    val ordinal: Int? = null,
)

@Serializable
data class AIInterpretationResponse(
    val status: InterpretationStatus,
    val workflowRequests: List<WorkflowRequest> = emptyList(),
    val clarification: String? = null,
)

@Serializable
data class InterpretCommandRequest(
    val transcript: String,
    val activePackage: String? = null,
    val workflowCatalogueVersion: String = "1.0",
)
