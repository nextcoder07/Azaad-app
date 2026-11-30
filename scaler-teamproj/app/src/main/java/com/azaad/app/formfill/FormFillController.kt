package com.azaad.app.formfill

import com.azaad.app.accessibility.AccessibilityActionExecutor
import com.azaad.app.accessibility.ActionableElement
import com.azaad.app.accessibility.ExecutionOutcome
import com.azaad.app.accessibility.SnapshotManager
import com.azaad.app.core.AzaadErrorCode
import com.azaad.app.core.OutcomeType
import com.azaad.app.core.ResponsePolicyEngine
import com.azaad.app.core.StateController
import com.azaad.app.core.TaskState
import com.azaad.app.data.remote.ActivityRepository
import kotlinx.coroutines.delay

data class FormFieldTarget(
    val candidateId: String,
    val snapshotId: String,
    val category: FieldCategory,
    val label: String,
)

data class FormFillState(
    val isActive: Boolean = false,
    val awaitingDictation: Boolean = false,
    val awaitingConfirmation: Boolean = false,
    val currentField: FormFieldTarget? = null,
    val pendingDictatedValue: String? = null,
    val remainingFields: List<FormFieldTarget> = emptyList(),
    val filledFieldCategories: List<String> = emptyList(),
    val skippedFieldCategories: List<String> = emptyList(),
    val hasSensitiveFieldsSkipped: Boolean = false,
)

/**
 * Handles sequential one-by-one speech-to-text entry into supported empty fields.
 * Never overwrites populated fields, never edits existing text, never submits forms,
 * and never fills password/OTP/PIN/payment fields.
 */
class FormFillController(
    private val stateController: StateController,
    private val snapshotManager: SnapshotManager,
    private val actionExecutor: AccessibilityActionExecutor,
    private val responsePolicy: ResponsePolicyEngine,
    private val activityRepository: ActivityRepository,
) {
    fun beginFormFill(): String {
        val snapshot = snapshotManager.refreshSnapshot()
            ?: return "I cannot see any form fields right now."

        val editableElements = snapshot.elements.filter { it.isEditable && it.isVisible }
        if (editableElements.isEmpty()) {
            return "I couldn't find any editable form fields on this screen."
        }

        val eligible = mutableListOf<FormFieldTarget>()
        val skipped = mutableListOf<String>()
        var sawSensitive = false

        for (element in editableElements) {
            if (SensitiveFieldDetector.isSensitive(element)) {
                sawSensitive = true
                skipped.add("sensitive credential field")
                continue
            }
            val category = FieldClassifier.classify(element)
            if (category == FieldCategory.UNKNOWN) {
                skipped.add("unlabelled or unsupported field")
                continue
            }
            val isEmpty = actionExecutor.isEditableNodeCurrentlyEmpty(snapshot.snapshotId, element.candidateId)
            if (isEmpty != true) {
                // Never overwrite populated fields or fields whose emptiness cannot be proven locally.
                skipped.add("${category.spokenPromptName} (already filled)")
                continue
            }
            eligible.add(
                FormFieldTarget(
                    candidateId = element.candidateId,
                    snapshotId = snapshot.snapshotId,
                    category = category,
                    label = element.accessibleName ?: element.hint ?: category.spokenPromptName,
                ),
            )
        }

        if (eligible.isEmpty()) {
            val summary = if (sawSensitive) {
                "All supported fields are already filled or skipped. Password and sensitive fields must be entered manually."
            } else {
                "No empty supported form fields were found."
            }
            responsePolicy.speak(summary)
            return summary
        }

        val first = eligible.first()
        val remaining = eligible.drop(1)
        actionExecutor.performFocus(first.snapshotId, first.candidateId)

        val newState = FormFillState(
            isActive = true,
            awaitingDictation = true,
            awaitingConfirmation = false,
            currentField = first,
            pendingDictatedValue = null,
            remainingFields = remaining,
            filledFieldCategories = emptyList(),
            skippedFieldCategories = skipped.distinct(),
            hasSensitiveFieldsSkipped = sawSensitive,
        )
        stateController.update {
            it.copy(
                activeFormFillState = newState,
                taskState = TaskState.WAITING_FOR_TARGET,
            )
        }
        val prompt = "Please say your ${first.category.spokenPromptName}."
        responsePolicy.speak(prompt)
        return prompt
    }

    fun onDictationReceived(originalTranscript: String): String {
        val current = stateController.state.value.activeFormFillState ?: return ""
        val field = current.currentField ?: return ""
        // Keep exact recognized transcript unchanged; display in UI without speaking private values aloud.
        val updated = current.copy(
            awaitingDictation = false,
            awaitingConfirmation = true,
            pendingDictatedValue = originalTranscript,
        )
        stateController.update {
            it.copy(
                activeFormFillState = updated,
                taskState = TaskState.WAITING_FOR_CONFIRMATION,
            )
        }
        val prompt = "I captured your ${field.category.spokenPromptName} on screen. Should I enter this value? Say Confirm or Repeat."
        responsePolicy.speak(prompt)
        return prompt
    }

    suspend fun onConfirmationAnswer(confirmed: Boolean, repeatRequested: Boolean): String {
        val current = stateController.state.value.activeFormFillState ?: return ""
        val field = current.currentField ?: return ""
        val value = current.pendingDictatedValue

        if (repeatRequested || !confirmed || value == null) {
            if (!confirmed && !repeatRequested) {
                // User cancelled form filling
                cancelFormFill()
                val msg = "Form filling stopped."
                responsePolicy.speak(msg)
                return msg
            }
            // Discard transcript and re-request dictation
            val reset = current.copy(
                awaitingDictation = true,
                awaitingConfirmation = false,
                pendingDictatedValue = null,
            )
            stateController.update {
                it.copy(
                    activeFormFillState = reset,
                    taskState = TaskState.WAITING_FOR_TARGET,
                )
            }
            val msg = "Okay, please say your ${field.category.spokenPromptName} again."
            responsePolicy.speak(msg)
            return msg
        }

        // Insert exact text into empty field
        val outcome = actionExecutor.performSetText(
            snapshotId = field.snapshotId,
            candidateId = field.candidateId,
            text = value,
            requireEmptyBeforeInsert = true,
        )

        if (outcome is ExecutionOutcome.Rejected) {
            cancelFormFill()
            activityRepository.logEvent(
                sessionId = stateController.state.value.sessionId,
                appPackage = stateController.state.value.activePackage,
                workflowId = "FORM_FILL",
                operation = "SET_TEXT_ON_EMPTY_FIELD",
                outcome = OutcomeType.FAILED,
                errorCode = outcome.failure.code,
            )
            val msg = "${outcome.failure.message} Please enter it manually."
            responsePolicy.speak(msg)
            return msg
        }

        delay(250)
        val verified = actionExecutor.verifyEditableMatchesExact(
            snapshotId = field.snapshotId,
            candidateId = field.candidateId,
            expectedText = value,
        )

        if (!verified) {
            cancelFormFill()
            activityRepository.logEvent(
                sessionId = stateController.state.value.sessionId,
                appPackage = stateController.state.value.activePackage,
                workflowId = "FORM_FILL",
                operation = "SET_TEXT_ON_EMPTY_FIELD",
                outcome = OutcomeType.UNKNOWN,
                errorCode = AzaadErrorCode.POSTCONDITION_UNKNOWN,
            )
            val msg = "I could not verify that the field accepted the value. Please check and edit it manually."
            responsePolicy.speak(msg)
            return msg
        }

        activityRepository.logEvent(
            sessionId = stateController.state.value.sessionId,
            appPackage = stateController.state.value.activePackage,
            workflowId = "FORM_FILL",
            operation = "SET_TEXT_ON_EMPTY_FIELD",
            outcome = OutcomeType.SUCCESS,
        )

        val updatedFilled = current.filledFieldCategories + field.category.spokenPromptName
        val next = current.remainingFields.firstOrNull()
        if (next == null) {
            stateController.update {
                it.copy(
                    activeFormFillState = null,
                    taskState = TaskState.COMPLETED,
                    latestOutcomeType = OutcomeType.SUCCESS,
                    latestOutcomeMessage = "Supported form fields filled.",
                )
            }
            val filledList = updatedFilled.joinToString(", ")
            val sensitiveNotice = if (current.hasSensitiveFieldsSkipped) {
                " Password and sensitive fields were left for you."
            } else {
                ""
            }
            val completion = "Your $filledList ${if (updatedFilled.size == 1) "field has" else "fields have"} been filled.$sensitiveNotice Review the form and submit it yourself."
            responsePolicy.speak(completion)
            return completion
        }

        actionExecutor.performFocus(next.snapshotId, next.candidateId)
        val nextState = current.copy(
            awaitingDictation = true,
            awaitingConfirmation = false,
            currentField = next,
            pendingDictatedValue = null,
            remainingFields = current.remainingFields.drop(1),
            filledFieldCategories = updatedFilled,
        )
        stateController.update {
            it.copy(
                activeFormFillState = nextState,
                taskState = TaskState.WAITING_FOR_TARGET,
            )
        }
        val nextPrompt = "Please say your ${next.category.spokenPromptName}."
        responsePolicy.speak(nextPrompt)
        return nextPrompt
    }

    fun cancelFormFill() {
        stateController.update {
            it.copy(
                activeFormFillState = null,
                taskState = TaskState.CANCELLED,
            )
        }
    }
}
