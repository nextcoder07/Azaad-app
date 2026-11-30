package com.azaad.app.workflows

import com.azaad.app.accessibility.AccessibilityActionExecutor
import com.azaad.app.accessibility.ExecutionOutcome
import com.azaad.app.accessibility.SnapshotManager
import com.azaad.app.accessibility.TargetResolver
import com.azaad.app.adapters.FilesAdapter
import com.azaad.app.ai.TargetApplication
import com.azaad.app.ai.WorkflowId
import com.azaad.app.core.AzaadErrorCode
import com.azaad.app.core.AzaadFailure
import com.azaad.app.core.StepState
import com.azaad.app.execution.ActionValidator
import com.azaad.app.execution.OperationType
import com.azaad.app.execution.PostconditionVerifier
import com.azaad.app.execution.WorkflowStep

class FilesRowWorkflow(
    override val id: WorkflowId,
    private val filesAdapter: FilesAdapter,
    private val snapshotManager: SnapshotManager,
    private val actionValidator: ActionValidator,
    private val actionExecutor: AccessibilityActionExecutor,
    private val verifier: PostconditionVerifier,
) : Workflow {
    override val supportedApplications = setOf(TargetApplication.FILES)

    override fun validateInput(input: WorkflowInput): ValidationResult {
        return if (input.targetName.isNullOrBlank()) {
            ValidationResult.NeedsClarification("Which folder or file would you like me to open?")
        } else {
            ValidationResult.Valid
        }
    }

    override suspend fun buildSteps(context: WorkflowContext, input: WorkflowInput): List<WorkflowStep> {
        return listOf(
            WorkflowStep(
                stepId = "${context.taskId}-step-files-open",
                sequence = 1,
                workflowId = id,
                application = TargetApplication.FILES,
                operation = OperationType.CLICK_ROW,
                targetDescription = input.targetName,
                ordinal = input.ordinal,
                expectedOutcome = "Open ${input.targetName} in Files by Google",
                status = StepState.READY,
            ),
        )
    }

    override suspend fun executeStep(step: WorkflowStep, context: WorkflowContext): StepExecutionResult {
        val targetName = step.targetDescription.orEmpty()
        val (snap, match) = resolveTargetWithSingleRefresh(snapshotManager) {
            filesAdapter.findFolderOrFileRow(it, targetName, step.ordinal)
        }
        if (snap == null || match is TargetResolver.MatchResult.NotFound) {
            return StepExecutionResult.Failed(
                AzaadFailure(
                    AzaadErrorCode.TARGET_NOT_FOUND,
                    "I couldn't find an accessible item named $targetName in Files.",
                    true,
                    true,
                    false,
                ),
            )
        }
        if (match is TargetResolver.MatchResult.Ambiguous) {
            return StepExecutionResult.NeedsClarification(
                prompt = "I found multiple items matching $targetName. Which one?",
                options = match.candidates.mapNotNull { it.accessibleName },
                targetDescription = targetName,
            )
        }
        if (match is TargetResolver.MatchResult.Disabled) {
            return StepExecutionResult.Failed(
                AzaadFailure(AzaadErrorCode.TARGET_DISABLED, "$targetName cannot be opened.", false, true, false),
            )
        }
        val row = (match as TargetResolver.MatchResult.Unique).element
        when (val valid = actionValidator.validateElementAction(row, OperationType.CLICK_ROW)) {
            is ActionValidator.Validation.Denied -> return StepExecutionResult.Failed(valid.failure)
            is ActionValidator.Validation.Allowed -> Unit
        }
        return when (val res = actionExecutor.performClick(snap.snapshotId, row.candidateId)) {
            is ExecutionOutcome.ActionAccepted -> StepExecutionResult.Executed(
                snap.snapshotId,
                snap.packageName,
                mapOf("label" to (row.accessibleName ?: targetName)),
            )
            is ExecutionOutcome.Rejected -> StepExecutionResult.Failed(res.failure)
        }
    }

    override suspend fun verifyStep(
        step: WorkflowStep,
        result: StepExecutionResult,
        context: WorkflowContext,
    ): VerificationResult {
        val executed = result as? StepExecutionResult.Executed ?: return VerificationResult.Failed(
            AzaadFailure(AzaadErrorCode.POSTCONDITION_FAILED, "Could not open file or folder.", false, true, false),
        )
        val fresh = verifier.awaitAndRefreshSnapshot(2_000L)
        val label = executed.metadata["label"] ?: "item"
        return verifier.verifyHierarchyChanged(
            executed.snapshotIdBefore,
            fresh,
            "Opened $label.",
            "Files did not open $label.",
        )
    }
}
