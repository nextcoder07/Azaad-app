package com.azaad.app.workflows

import com.azaad.app.accessibility.AccessibilityActionExecutor
import com.azaad.app.accessibility.ExecutionOutcome
import com.azaad.app.accessibility.SnapshotManager
import com.azaad.app.accessibility.TargetResolver
import com.azaad.app.adapters.SettingsAdapter
import com.azaad.app.ai.TargetApplication
import com.azaad.app.ai.WorkflowId
import com.azaad.app.core.AzaadErrorCode
import com.azaad.app.core.AzaadFailure
import com.azaad.app.core.OutcomeType
import com.azaad.app.core.StepState
import com.azaad.app.execution.ActionValidator
import com.azaad.app.execution.OperationType
import com.azaad.app.execution.PostconditionVerifier
import com.azaad.app.execution.RiskLevel
import com.azaad.app.execution.WorkflowStep

class SettingsNavigateWorkflow(
    private val settingsAdapter: SettingsAdapter,
    private val snapshotManager: SnapshotManager,
    private val actionValidator: ActionValidator,
    private val actionExecutor: AccessibilityActionExecutor,
    private val verifier: PostconditionVerifier,
) : Workflow {
    override val id = WorkflowId.SETTINGS_NAVIGATE
    override val supportedApplications = setOf(TargetApplication.ANDROID_SETTINGS)

    override fun validateInput(input: WorkflowInput): ValidationResult {
        return if (input.targetName.isNullOrBlank()) {
            ValidationResult.NeedsClarification("Which Settings section should I open?")
        } else {
            ValidationResult.Valid
        }
    }

    override suspend fun buildSteps(context: WorkflowContext, input: WorkflowInput): List<WorkflowStep> {
        return listOf(
            WorkflowStep(
                stepId = "${context.taskId}-step-settings-nav",
                sequence = 1,
                workflowId = id,
                application = TargetApplication.ANDROID_SETTINGS,
                operation = OperationType.CLICK_ROW,
                targetDescription = input.targetName,
                ordinal = input.ordinal,
                expectedOutcome = "Settings page ${input.targetName} opens",
                status = StepState.READY,
            ),
        )
    }

    override suspend fun executeStep(step: WorkflowStep, context: WorkflowContext): StepExecutionResult {
        val targetName = step.targetDescription.orEmpty()
        val (snap, match) = resolveTargetWithSingleRefresh(snapshotManager) {
            settingsAdapter.findMenuRow(it, targetName)
        }
        if (snap == null || match is TargetResolver.MatchResult.NotFound) {
            return StepExecutionResult.Failed(
                AzaadFailure(
                    AzaadErrorCode.TARGET_NOT_FOUND,
                    "I couldn't find $targetName in Android Settings.",
                    true,
                    true,
                    false,
                ),
            )
        }
        if (match is TargetResolver.MatchResult.Ambiguous) {
            return StepExecutionResult.NeedsClarification(
                prompt = "I found multiple Settings rows matching $targetName. Which one?",
                options = match.candidates.mapNotNull { it.accessibleName },
                targetDescription = targetName,
            )
        }
        if (match is TargetResolver.MatchResult.Disabled) {
            return StepExecutionResult.Failed(
                AzaadFailure(AzaadErrorCode.TARGET_DISABLED, "$targetName is disabled.", false, true, false),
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
            AzaadFailure(AzaadErrorCode.POSTCONDITION_FAILED, "Navigation failed.", false, true, false),
        )
        val fresh = verifier.awaitAndRefreshSnapshot(2_000L)
        val label = executed.metadata["label"] ?: "Settings page"
        return verifier.verifyHierarchyChanged(
            executed.snapshotIdBefore,
            fresh,
            "Opened $label.",
            "Settings did not open $label.",
        )
    }
}

class SettingsToggleWorkflow(
    private val settingsAdapter: SettingsAdapter,
    private val snapshotManager: SnapshotManager,
    private val actionValidator: ActionValidator,
    private val actionExecutor: AccessibilityActionExecutor,
    private val verifier: PostconditionVerifier,
) : Workflow {
    override val id = WorkflowId.SETTINGS_TOGGLE
    override val supportedApplications = setOf(TargetApplication.ANDROID_SETTINGS)

    override fun validateInput(input: WorkflowInput): ValidationResult {
        return if (input.targetName.isNullOrBlank()) {
            ValidationResult.NeedsClarification("Which setting toggle do you want to change?")
        } else {
            ValidationResult.Valid
        }
    }

    override suspend fun buildSteps(context: WorkflowContext, input: WorkflowInput): List<WorkflowStep> {
        return listOf(
            WorkflowStep(
                stepId = "${context.taskId}-step-settings-toggle",
                sequence = 1,
                workflowId = id,
                application = TargetApplication.ANDROID_SETTINGS,
                operation = OperationType.TOGGLE_SWITCH,
                targetDescription = input.targetName,
                desiredToggleState = input.desiredToggleState,
                ordinal = input.ordinal,
                riskLevel = RiskLevel.CONSEQUENTIAL,
                confirmationRequired = true,
                expectedOutcome = "Toggle ${input.targetName} changes state",
                status = StepState.READY,
            ),
        )
    }

    override suspend fun executeStep(step: WorkflowStep, context: WorkflowContext): StepExecutionResult {
        val targetName = step.targetDescription.orEmpty()
        val (snap, match) = resolveTargetWithSingleRefresh(snapshotManager) {
            settingsAdapter.findToggle(it, targetName, step.ordinal)
        }
        if (snap == null || match is TargetResolver.MatchResult.NotFound) {
            return StepExecutionResult.Failed(
                AzaadFailure(
                    AzaadErrorCode.TARGET_NOT_FOUND,
                    "That setting control isn't exposed on this Settings page.",
                    true,
                    true,
                    false,
                ),
            )
        }
        if (match is TargetResolver.MatchResult.Ambiguous) {
            return StepExecutionResult.NeedsClarification(
                prompt = "I found multiple switches matching $targetName. Which one?",
                options = match.candidates.mapNotNull { it.accessibleName },
                targetDescription = targetName,
            )
        }
        if (match is TargetResolver.MatchResult.Disabled) {
            return StepExecutionResult.Failed(
                AzaadFailure(AzaadErrorCode.TARGET_DISABLED, "$targetName is disabled.", false, true, false),
            )
        }
        val toggle = (match as TargetResolver.MatchResult.Unique).element
        val currentChecked = toggle.isChecked
        if (step.desiredToggleState != null && currentChecked == step.desiredToggleState) {
            val stateWord = if (currentChecked) "on" else "off"
            return StepExecutionResult.Executed(
                snap.snapshotId,
                snap.packageName,
                metadata = mapOf("alreadyInState" to "true", "stateWord" to stateWord, "label" to (toggle.accessibleName ?: targetName)),
            )
        }

        when (val valid = actionValidator.validateElementAction(toggle, OperationType.TOGGLE_SWITCH)) {
            is ActionValidator.Validation.Denied -> return StepExecutionResult.Failed(valid.failure)
            is ActionValidator.Validation.Allowed -> Unit
        }

        return when (val res = actionExecutor.performClick(snap.snapshotId, toggle.candidateId)) {
            is ExecutionOutcome.ActionAccepted -> StepExecutionResult.Executed(
                snap.snapshotId,
                snap.packageName,
                metadata = mapOf(
                    "previousChecked" to (currentChecked?.toString() ?: "unknown"),
                    "label" to (toggle.accessibleName ?: targetName),
                ),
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
            AzaadFailure(AzaadErrorCode.POSTCONDITION_FAILED, "Toggle failed.", false, true, false),
        )
        val label = executed.metadata["label"] ?: "setting"
        if (executed.metadata["alreadyInState"] == "true") {
            val stateWord = executed.metadata["stateWord"] ?: "the requested state"
            return VerificationResult.Verified(OutcomeType.SUCCESS, "$label is already $stateWord.")
        }

        val fresh = verifier.awaitAndRefreshSnapshot(2_000L) ?: return VerificationResult.Unknown(
            AzaadFailure(AzaadErrorCode.POSTCONDITION_UNKNOWN, "Unable to inspect updated toggle state.", false, true, false),
        )
        val prev = executed.metadata["previousChecked"]?.toBooleanStrictOrNull()
        val updatedMatch = settingsAdapter.findToggle(fresh, step.targetDescription.orEmpty(), step.ordinal)
        if (prev != null && updatedMatch is TargetResolver.MatchResult.Unique) {
            val newState = updatedMatch.element.isChecked
            if (newState != null && newState != prev) {
                val word = if (newState) "on" else "off"
                return VerificationResult.Verified(OutcomeType.SUCCESS, "$label is now $word.")
            }
            return VerificationResult.Failed(
                AzaadFailure(
                    AzaadErrorCode.POSTCONDITION_FAILED,
                    "$label did not change state.",
                    false,
                    true,
                    false,
                ),
            )
        }
        return verifier.verifyHierarchyChanged(
            executed.snapshotIdBefore,
            fresh,
            "Updated $label.",
            "Could not verify whether $label changed.",
        )
    }
}
