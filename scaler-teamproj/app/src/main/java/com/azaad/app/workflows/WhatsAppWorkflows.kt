package com.azaad.app.workflows

import com.azaad.app.accessibility.AccessibilityActionExecutor
import com.azaad.app.accessibility.ExecutionOutcome
import com.azaad.app.accessibility.SnapshotManager
import com.azaad.app.accessibility.TargetResolver
import com.azaad.app.adapters.WhatsAppAdapter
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
import kotlinx.coroutines.delay

class WhatsAppFindContactWorkflow(
    private val whatsAppAdapter: WhatsAppAdapter,
    private val snapshotManager: SnapshotManager,
    private val actionExecutor: AccessibilityActionExecutor,
    private val verifier: PostconditionVerifier,
) : Workflow {
    override val id = WorkflowId.WHATSAPP_FIND_CONTACT
    override val supportedApplications = setOf(TargetApplication.WHATSAPP)

    override fun validateInput(input: WorkflowInput): ValidationResult {
        return if (input.targetName.isNullOrBlank() && input.literalPayload.isNullOrBlank()) {
            ValidationResult.NeedsClarification("Which WhatsApp contact should I search for?")
        } else {
            ValidationResult.Valid
        }
    }

    override suspend fun buildSteps(context: WorkflowContext, input: WorkflowInput): List<WorkflowStep> {
        val contact = input.targetName ?: input.literalPayload
        val s1 = "${context.taskId}-step-wa-search-focus"
        val s2 = "${context.taskId}-step-wa-search-enter"
        return listOf(
            WorkflowStep(
                stepId = s1,
                sequence = 1,
                workflowId = id,
                application = TargetApplication.WHATSAPP,
                operation = OperationType.FOCUS_SEARCH,
                targetDescription = "WhatsApp contact search",
                expectedOutcome = "Contact search box opens",
                status = StepState.READY,
            ),
            WorkflowStep(
                stepId = s2,
                sequence = 2,
                workflowId = id,
                application = TargetApplication.WHATSAPP,
                operation = OperationType.ENTER_CONTACT_NAME,
                targetDescription = "WhatsApp contact search field",
                literalPayload = contact,
                dependsOn = listOf(s1),
                expectedOutcome = "Contact name entered in search",
            ),
        )
    }

    override suspend fun executeStep(step: WorkflowStep, context: WorkflowContext): StepExecutionResult {
        val (snap, match) = resolveTargetWithSingleRefresh(snapshotManager) {
            whatsAppAdapter.findContactSearchControl(it)
        }
        if (snap == null || match !is TargetResolver.MatchResult.Unique) {
            return StepExecutionResult.Failed(
                AzaadFailure(
                    AzaadErrorCode.TARGET_NOT_FOUND,
                    "I couldn't find the contact search control in WhatsApp.",
                    true,
                    true,
                    false,
                ),
            )
        }
        val control = match.element
        if (step.operation == OperationType.FOCUS_SEARCH) {
            if (control.isEditable) {
                actionExecutor.performFocus(snap.snapshotId, control.candidateId)
                return StepExecutionResult.Executed(snap.snapshotId, snap.packageName, mapOf("alreadyEditable" to "true"))
            }
            return when (val res = actionExecutor.performClick(snap.snapshotId, control.candidateId)) {
                is ExecutionOutcome.ActionAccepted -> StepExecutionResult.Executed(snap.snapshotId, snap.packageName)
                is ExecutionOutcome.Rejected -> StepExecutionResult.Failed(res.failure)
            }
        } else {
            val query = step.literalPayload.orEmpty()
            return when (
                val res = actionExecutor.performSetText(
                    snap.snapshotId,
                    control.candidateId,
                    query,
                    requireEmptyBeforeInsert = false,
                )
            ) {
                is ExecutionOutcome.ActionAccepted -> StepExecutionResult.Executed(snap.snapshotId, snap.packageName)
                is ExecutionOutcome.Rejected -> StepExecutionResult.Failed(res.failure)
            }
        }
    }

    override suspend fun verifyStep(
        step: WorkflowStep,
        result: StepExecutionResult,
        context: WorkflowContext,
    ): VerificationResult {
        val executed = result as? StepExecutionResult.Executed ?: return VerificationResult.Failed(
            AzaadFailure(AzaadErrorCode.POSTCONDITION_FAILED, "Contact search failed.", false, true, false),
        )
        if (executed.metadata["alreadyEditable"] == "true") {
            return VerificationResult.Verified(OutcomeType.SUCCESS, "Search focused.")
        }
        val fresh = verifier.awaitAndRefreshSnapshot(2_000L)
        return verifier.verifyHierarchyChanged(
            executed.snapshotIdBefore,
            fresh,
            "Searched for ${step.literalPayload ?: "contact"}.",
            "WhatsApp search results did not update.",
        )
    }
}

class WhatsAppOpenContactWorkflow(
    private val whatsAppAdapter: WhatsAppAdapter,
    private val snapshotManager: SnapshotManager,
    private val actionValidator: ActionValidator,
    private val actionExecutor: AccessibilityActionExecutor,
    private val verifier: PostconditionVerifier,
) : Workflow {
    override val id = WorkflowId.WHATSAPP_OPEN_CONTACT
    override val supportedApplications = setOf(TargetApplication.WHATSAPP)

    override fun validateInput(input: WorkflowInput): ValidationResult {
        return if (input.targetName.isNullOrBlank()) {
            ValidationResult.NeedsClarification("Which contact would you like to open?")
        } else {
            ValidationResult.Valid
        }
    }

    override suspend fun buildSteps(context: WorkflowContext, input: WorkflowInput): List<WorkflowStep> {
        return listOf(
            WorkflowStep(
                stepId = "${context.taskId}-step-wa-open-contact",
                sequence = 1,
                workflowId = id,
                application = TargetApplication.WHATSAPP,
                operation = OperationType.SELECT_CONTACT,
                targetDescription = input.targetName,
                ordinal = input.ordinal,
                expectedOutcome = "Contact chat opens",
                status = StepState.READY,
            ),
        )
    }

    override suspend fun executeStep(step: WorkflowStep, context: WorkflowContext): StepExecutionResult {
        val contactName = step.targetDescription.orEmpty()
        var (snap, match) = resolveTargetWithSingleRefresh(snapshotManager) {
            whatsAppAdapter.findContactRow(it, contactName, step.ordinal)
        }

        // Fallback: If contact is not visible in the initial list, use WhatsApp's search bar to find them
        if (snap == null || match is TargetResolver.MatchResult.NotFound) {
            val currentSnap = snap ?: snapshotManager.refreshSnapshot()
            if (currentSnap != null) {
                val searchControl = whatsAppAdapter.findContactSearchControl(currentSnap)
                if (searchControl is TargetResolver.MatchResult.Unique) {
                    actionExecutor.performClick(currentSnap.snapshotId, searchControl.element.candidateId)
                    kotlinx.coroutines.delay(400)
                    val searchOpenSnap = snapshotManager.refreshSnapshot()
                    if (searchOpenSnap != null) {
                        val editBox = searchOpenSnap.elements.firstOrNull { it.isVisible && it.isEditable }
                        if (editBox != null) {
                            actionExecutor.performSetText(
                                snapshotId = searchOpenSnap.snapshotId,
                                candidateId = editBox.candidateId,
                                text = contactName,
                                requireEmptyBeforeInsert = false,
                            )
                            kotlinx.coroutines.delay(700)
                            val resultsSnap = snapshotManager.refreshSnapshot()
                            if (resultsSnap != null) {
                                snap = resultsSnap
                                match = whatsAppAdapter.findContactRow(resultsSnap, contactName, step.ordinal)
                            }
                        }
                    }
                }
            }
        }

        if (snap == null || match is TargetResolver.MatchResult.NotFound) {
            return StepExecutionResult.Failed(
                AzaadFailure(
                    AzaadErrorCode.TARGET_NOT_FOUND,
                    "I couldn't find an accessible contact named $contactName.",
                    true,
                    true,
                    false,
                ),
            )
        }
        if (match is TargetResolver.MatchResult.Ambiguous) {
            return StepExecutionResult.NeedsClarification(
                prompt = "I found multiple contacts matching $contactName. Which one?",
                options = match.candidates.mapNotNull { it.accessibleName },
                targetDescription = contactName,
            )
        }
        if (match is TargetResolver.MatchResult.Disabled) {
            return StepExecutionResult.Failed(
                AzaadFailure(AzaadErrorCode.TARGET_DISABLED, "That contact row is disabled.", false, true, false),
            )
        }
        val row = (match as TargetResolver.MatchResult.Unique).element
        when (val valid = actionValidator.validateElementAction(row, OperationType.SELECT_CONTACT)) {
            is ActionValidator.Validation.Denied -> return StepExecutionResult.Failed(valid.failure)
            is ActionValidator.Validation.Allowed -> Unit
        }
        return when (val res = actionExecutor.performClick(snap.snapshotId, row.candidateId)) {
            is ExecutionOutcome.ActionAccepted -> StepExecutionResult.Executed(
                snap.snapshotId,
                snap.packageName,
                mapOf("contact" to (row.accessibleName ?: contactName)),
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
            AzaadFailure(AzaadErrorCode.POSTCONDITION_FAILED, "Could not open contact.", false, true, false),
        )
        val fresh = verifier.awaitAndRefreshSnapshot(2_000L)
        if (fresh != null && whatsAppAdapter.findComposer(fresh) is TargetResolver.MatchResult.Unique) {
            return VerificationResult.Verified(
                OutcomeType.SUCCESS,
                "Opened chat with ${executed.metadata["contact"] ?: "contact"}.",
            )
        }
        return verifier.verifyHierarchyChanged(
            executed.snapshotIdBefore,
            fresh,
            "Opened ${executed.metadata["contact"] ?: "contact"}.",
            "Could not verify that the chat opened.",
        )
    }
}

class WhatsAppComposeWorkflow(
    private val whatsAppAdapter: WhatsAppAdapter,
    private val snapshotManager: SnapshotManager,
    private val actionExecutor: AccessibilityActionExecutor,
) : Workflow {
    override val id = WorkflowId.WHATSAPP_COMPOSE
    override val supportedApplications = setOf(TargetApplication.WHATSAPP)

    override fun validateInput(input: WorkflowInput): ValidationResult {
        return if (input.literalPayload.isNullOrBlank()) {
            ValidationResult.NeedsClarification("What message would you like to enter?")
        } else {
            ValidationResult.Valid
        }
    }

    override suspend fun buildSteps(context: WorkflowContext, input: WorkflowInput): List<WorkflowStep> {
        val s1 = "${context.taskId}-step-wa-check-empty"
        val s2 = "${context.taskId}-step-wa-enter-msg"
        return listOf(
            WorkflowStep(
                stepId = s1,
                sequence = 1,
                workflowId = id,
                application = TargetApplication.WHATSAPP,
                operation = OperationType.CHECK_COMPOSER_EMPTY,
                targetDescription = "WhatsApp message composer",
                expectedOutcome = "Composer verified empty",
                status = StepState.READY,
            ),
            WorkflowStep(
                stepId = s2,
                sequence = 2,
                workflowId = id,
                application = TargetApplication.WHATSAPP,
                operation = OperationType.ENTER_MESSAGE,
                targetDescription = "WhatsApp message composer",
                literalPayload = input.literalPayload,
                dependsOn = listOf(s1),
                riskLevel = RiskLevel.CONSEQUENTIAL,
                confirmationRequired = true,
                expectedOutcome = "Message entered into empty composer",
            ),
        )
    }

    override suspend fun executeStep(step: WorkflowStep, context: WorkflowContext): StepExecutionResult {
        val (snap, match) = resolveTargetWithSingleRefresh(snapshotManager) {
            whatsAppAdapter.findComposer(it)
        }
        if (snap == null || match !is TargetResolver.MatchResult.Unique) {
            return StepExecutionResult.Failed(
                AzaadFailure(
                    AzaadErrorCode.TARGET_NOT_FOUND,
                    "I couldn't find an open WhatsApp message composer.",
                    true,
                    true,
                    false,
                ),
            )
        }
        val composer = match.element
        if (step.operation == OperationType.CHECK_COMPOSER_EMPTY) {
            val isEmpty = actionExecutor.isEditableNodeCurrentlyEmpty(snap.snapshotId, composer.candidateId)
            return if (isEmpty == true) {
                StepExecutionResult.Executed(snap.snapshotId, snap.packageName)
            } else {
                StepExecutionResult.Failed(
                    AzaadFailure(
                        AzaadErrorCode.ACTION_REJECTED,
                        "The message box already has a draft. Please clear it manually before dictating.",
                        false,
                        true,
                        false,
                    ),
                )
            }
        } else {
            val text = step.literalPayload.orEmpty()
            actionExecutor.performFocus(snap.snapshotId, composer.candidateId)
            return when (
                val res = actionExecutor.performSetText(
                    snap.snapshotId,
                    composer.candidateId,
                    text,
                    requireEmptyBeforeInsert = true,
                )
            ) {
                is ExecutionOutcome.ActionAccepted -> StepExecutionResult.Executed(
                    snap.snapshotId,
                    snap.packageName,
                    metadata = mapOf("snapshotId" to snap.snapshotId, "candidateId" to composer.candidateId),
                )
                is ExecutionOutcome.Rejected -> StepExecutionResult.Failed(res.failure)
            }
        }
    }

    override suspend fun verifyStep(
        step: WorkflowStep,
        result: StepExecutionResult,
        context: WorkflowContext,
    ): VerificationResult {
        val executed = result as? StepExecutionResult.Executed ?: return VerificationResult.Failed(
            AzaadFailure(AzaadErrorCode.POSTCONDITION_FAILED, "Compose step failed.", false, true, false),
        )
        if (step.operation == OperationType.CHECK_COMPOSER_EMPTY) {
            return VerificationResult.Verified(OutcomeType.SUCCESS, "Message box is empty.")
        }
        delay(200)
        val snapId = executed.metadata["snapshotId"]
        val candId = executed.metadata["candidateId"]
        val ok = snapId != null && candId != null &&
            actionExecutor.verifyEditableMatchesExact(snapId, candId, step.literalPayload.orEmpty())
        return if (ok) {
            VerificationResult.Verified(OutcomeType.SUCCESS, "Message entered. Say send message when ready.")
        } else {
            VerificationResult.Failed(
                AzaadFailure(
                    AzaadErrorCode.POSTCONDITION_FAILED,
                    "Could not verify the message inside the composer.",
                    false,
                    true,
                    false,
                ),
            )
        }
    }
}

class WhatsAppSendWorkflow(
    private val whatsAppAdapter: WhatsAppAdapter,
    private val snapshotManager: SnapshotManager,
    private val actionValidator: ActionValidator,
    private val actionExecutor: AccessibilityActionExecutor,
    private val verifier: PostconditionVerifier,
) : Workflow {
    override val id = WorkflowId.WHATSAPP_SEND
    override val supportedApplications = setOf(TargetApplication.WHATSAPP)

    override fun validateInput(input: WorkflowInput) = ValidationResult.Valid

    override suspend fun buildSteps(context: WorkflowContext, input: WorkflowInput): List<WorkflowStep> {
        return listOf(
            WorkflowStep(
                stepId = "${context.taskId}-step-wa-send",
                sequence = 1,
                workflowId = id,
                application = TargetApplication.WHATSAPP,
                operation = OperationType.CLICK_SEND,
                targetDescription = "Send button",
                riskLevel = RiskLevel.CONSEQUENTIAL,
                confirmationRequired = true,
                expectedOutcome = "WhatsApp sends the composed message",
                status = StepState.READY,
            ),
        )
    }

    override suspend fun executeStep(step: WorkflowStep, context: WorkflowContext): StepExecutionResult {
        val (snap, match) = resolveTargetWithSingleRefresh(snapshotManager) {
            whatsAppAdapter.findSendButton(it)
        }
        if (snap == null || match !is TargetResolver.MatchResult.Unique) {
            return StepExecutionResult.Failed(
                AzaadFailure(
                    AzaadErrorCode.TARGET_NOT_FOUND,
                    "The Send button is not accessible. Please tap Send manually.",
                    false,
                    true,
                    false,
                ),
            )
        }
        val sendBtn = match.element
        when (val valid = actionValidator.validateElementAction(sendBtn, OperationType.CLICK_SEND)) {
            is ActionValidator.Validation.Denied -> return StepExecutionResult.Failed(valid.failure)
            is ActionValidator.Validation.Allowed -> Unit
        }
        return when (val res = actionExecutor.performClick(snap.snapshotId, sendBtn.candidateId)) {
            is ExecutionOutcome.ActionAccepted -> StepExecutionResult.Executed(snap.snapshotId, snap.packageName)
            is ExecutionOutcome.Rejected -> StepExecutionResult.Failed(res.failure)
        }
    }

    override suspend fun verifyStep(
        step: WorkflowStep,
        result: StepExecutionResult,
        context: WorkflowContext,
    ): VerificationResult {
        val fresh = verifier.awaitAndRefreshSnapshot(2_000L)
        if (fresh != null) {
            val composerMatch = whatsAppAdapter.findComposer(fresh)
            if (composerMatch is TargetResolver.MatchResult.Unique) {
                val cleared = actionExecutor.isEditableNodeCurrentlyEmpty(fresh.snapshotId, composerMatch.element.candidateId)
                if (cleared == true) {
                    return VerificationResult.Verified(
                        OutcomeType.SUCCESS,
                        "WhatsApp accepted the send action. Message delivery was not independently verified.",
                    )
                }
            }
        }
        return VerificationResult.Unknown(
            AzaadFailure(
                AzaadErrorCode.POSTCONDITION_UNKNOWN,
                "Send was clicked, but I could not confirm whether the composer cleared.",
                false,
                true,
                false,
            ),
        )
    }
}
