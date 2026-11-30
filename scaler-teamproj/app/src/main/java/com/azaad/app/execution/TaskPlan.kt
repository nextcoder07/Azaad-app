package com.azaad.app.execution

import com.azaad.app.ai.TargetApplication
import com.azaad.app.ai.WorkflowId
import com.azaad.app.core.StepState
import com.azaad.app.core.TaskState
import com.azaad.app.workflows.WorkflowInput

enum class OperationType {
    OPEN_APP,
    FOCUS_AND_SET_QUERY,
    SUBMIT_IME_ACTION,
    OPEN_TAB_SWITCHER,
    LIST_TABS,
    SELECT_TAB,
    LIST_LINKS,
    CLICK_LINK,
    SCROLL_FORWARD,
    SCROLL_BACKWARD,
    GLOBAL_BACK,
    START_FORM_FILL,
    CLICK_ROW,
    TOGGLE_SWITCH,
    FOCUS_SEARCH,
    ENTER_CONTACT_NAME,
    SELECT_CONTACT,
    CHECK_COMPOSER_EMPTY,
    ENTER_MESSAGE,
    CLICK_SEND,
}

enum class RiskLevel {
    LOW,
    MEDIUM,
    CONSEQUENTIAL,
}

data class WorkflowStep(
    val stepId: String,
    val sequence: Int,
    val workflowId: WorkflowId,
    val application: TargetApplication,
    val operation: OperationType,
    val targetDescription: String?,
    val literalPayload: String? = null,
    val ordinal: Int? = null,
    val desiredToggleState: Boolean? = null,
    val candidateId: String? = null,
    val dependsOn: List<String> = emptyList(),
    val riskLevel: RiskLevel = RiskLevel.LOW,
    val confirmationRequired: Boolean = false,
    val expectedOutcome: String,
    val status: StepState = StepState.QUEUED,
)

data class TaskPlan(
    val taskId: String,
    val goalEnglish: String,
    val primaryApplication: TargetApplication,
    val adapterId: String,
    val workflowInputs: List<WorkflowInput>,
    val steps: List<WorkflowStep>,
    val currentStepIndex: Int = 0,
    val status: TaskState = TaskState.PLANNING,
    val createdAtMs: Long = System.currentTimeMillis(),
) {
    val completedStepsCount: Int
        get() = steps.count { it.status == StepState.SUCCEEDED }

    fun currentStep(): WorkflowStep? = steps.getOrNull(currentStepIndex)
}
