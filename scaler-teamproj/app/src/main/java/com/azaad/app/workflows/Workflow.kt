package com.azaad.app.workflows

import com.azaad.app.ai.TargetApplication
import com.azaad.app.ai.WorkflowId
import com.azaad.app.core.AzaadFailure
import com.azaad.app.core.OutcomeType
import com.azaad.app.execution.WorkflowStep

sealed class StepExecutionResult {
    data class Executed(
        val snapshotIdBefore: String?,
        val packageBefore: String?,
        val metadata: Map<String, String> = emptyMap(),
        val spokenSummary: String? = null,
    ) : StepExecutionResult()

    data class NeedsClarification(
        val prompt: String,
        val options: List<String>,
        val targetDescription: String?,
    ) : StepExecutionResult()

    data class Failed(val failure: AzaadFailure) : StepExecutionResult()
}

sealed class VerificationResult {
    data class Verified(
        val outcome: OutcomeType = OutcomeType.SUCCESS,
        val message: String,
    ) : VerificationResult()

    data class Failed(val failure: AzaadFailure) : VerificationResult()
    data class Unknown(val failure: AzaadFailure) : VerificationResult()
}

interface Workflow {
    val id: WorkflowId
    val supportedApplications: Set<TargetApplication>

    fun validateInput(input: WorkflowInput): ValidationResult

    suspend fun buildSteps(
        context: WorkflowContext,
        input: WorkflowInput,
    ): List<WorkflowStep>

    suspend fun executeStep(
        step: WorkflowStep,
        context: WorkflowContext,
    ): StepExecutionResult

    suspend fun verifyStep(
        step: WorkflowStep,
        result: StepExecutionResult,
        context: WorkflowContext,
    ): VerificationResult
}
