package com.azaad.app.ai

import com.azaad.app.core.AzaadErrorCode
import com.azaad.app.core.AzaadFailure
import com.azaad.app.workflows.WorkflowRegistry

class StructuredOutputValidator(
    private val workflowRegistry: WorkflowRegistry,
) {
    sealed class ValidationOutcome {
        data class Valid(val response: AIInterpretationResponse) : ValidationOutcome()
        data class NeedsClarification(val prompt: String) : ValidationOutcome()
        data class Invalid(val failure: AzaadFailure) : ValidationOutcome()
    }

    fun validate(
        response: AIInterpretationResponse,
        originalTranscript: String,
    ): ValidationOutcome {
        if (response.workflowRequests.size > MAX_WORKFLOWS) {
            return ValidationOutcome.Invalid(
                AzaadFailure(
                    code = AzaadErrorCode.INVALID_WORKFLOW_REQUEST,
                    message = "The interpreter returned more than the allowed maximum of $MAX_WORKFLOWS workflows.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }

        if (response.status == InterpretationStatus.NEEDS_CLARIFICATION) {
            val question = response.clarification?.takeIf { it.isNotBlank() }
                ?: "Could you clarify what you would like me to do?"
            return ValidationOutcome.NeedsClarification(question)
        }

        if (response.status == InterpretationStatus.UNSUPPORTED) {
            return ValidationOutcome.Invalid(
                AzaadFailure(
                    code = AzaadErrorCode.INVALID_WORKFLOW_REQUEST,
                    message = response.clarification ?: "That instruction is not supported in this version of Azaad.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }

        if (response.workflowRequests.isEmpty()) {
            return ValidationOutcome.NeedsClarification("I'm not sure which action you want. Please rephrase.")
        }

        val lowerTranscript = originalTranscript.lowercase()
        for (req in response.workflowRequests) {
            if (!workflowRegistry.isRegistered(req.workflowId)) {
                return ValidationOutcome.Invalid(
                    AzaadFailure(
                        code = AzaadErrorCode.INVALID_WORKFLOW_REQUEST,
                        message = "Unknown workflow identifier: ${req.workflowId}",
                        retryAllowed = false,
                        stopTask = true,
                        canResumePendingTask = false,
                    ),
                )
            }
            if (!workflowRegistry.isCompatible(req.workflowId, req.application)) {
                return ValidationOutcome.Invalid(
                    AzaadFailure(
                        code = AzaadErrorCode.UNSUPPORTED_APPLICATION,
                        message = "Workflow ${req.workflowId} is not compatible with ${req.application}.",
                        retryAllowed = false,
                        stopTask = true,
                        canResumePendingTask = false,
                    ),
                )
            }
            val ord = req.ordinal
            if (ord != null && ord !in 1..25) {
                return ValidationOutcome.Invalid(
                    AzaadFailure(
                        code = AzaadErrorCode.INVALID_WORKFLOW_REQUEST,
                        message = "Invalid ordinal $ord returned by interpreter.",
                        retryAllowed = false,
                        stopTask = true,
                        canResumePendingTask = false,
                    ),
                )
            }
            val literal = req.literalPayload?.trim()
            if (!literal.isNullOrEmpty() && !lowerTranscript.contains(literal.lowercase())) {
                // Literal search phrases, URLs, and dictated content must match the transcript verbatim.
                return ValidationOutcome.NeedsClarification(
                    "Please repeat the exact text or website address you want me to use.",
                )
            }
        }

        return ValidationOutcome.Valid(response)
    }

    companion object {
        const val MAX_WORKFLOWS = 5
    }
}
