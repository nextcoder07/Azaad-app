package com.azaad.app.runtime

import com.azaad.app.core.PendingClarification
import com.azaad.app.core.PendingConfirmation
import com.azaad.app.execution.TaskPlan
import com.azaad.app.workflows.WorkflowInput

enum class PlanType {
    LOCAL_ACTION,
    CONTEXTUAL_ACTION,
    INFORMATION_QUERY,
    CLARIFICATION_NEEDED,
    CONFIRMATION_NEEDED,
    UNSUPPORTED,
}

data class ScreenAssumptions(
    val screenGeneration: Long,
    val expectedPackage: String?,
)

data class PlannedOperation(
    val id: String,
    val sequenceNumber: Int,
    val operationType: String,
    val targetApplication: String?,
    val targetDescription: String?,
    val parameters: Map<String, String> = emptyMap(),
    val dependencies: Set<String> = emptySet(),
    val expectedOutcome: String,
    val requiresConfirmation: Boolean = false,
)

/**
 * Output of the UnderstandingPlanningEngine representing the structured operation
 * or response to be executed.
 */
data class IntentPlan(
    val planId: String,
    val transcript: String,
    val planType: PlanType,
    val deterministicCommand: String? = null,
    val taskPlan: TaskPlan? = null,
    val workflowInputs: List<WorkflowInput> = emptyList(),
    val plannedOperations: List<PlannedOperation> = emptyList(),
    val informationAnswer: String? = null,
    val pendingClarification: PendingClarification? = null,
    val pendingConfirmation: PendingConfirmation? = null,
    val targetAssumptions: ScreenAssumptions? = null,
    val explanation: String? = null,
)
