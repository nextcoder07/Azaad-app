package com.azaad.app.workflows

import com.azaad.app.ai.ScrollDirection
import com.azaad.app.ai.TargetApplication
import com.azaad.app.ai.WorkflowId

data class WorkflowInput(
    val workflowId: WorkflowId,
    val application: TargetApplication,
    val targetName: String? = null,
    val literalPayload: String? = null,
    val direction: ScrollDirection? = null,
    val ordinal: Int? = null,
    val desiredToggleState: Boolean? = null,
)

sealed class ValidationResult {
    data object Valid : ValidationResult()
    data class NeedsClarification(val prompt: String) : ValidationResult()
    data class Invalid(val reason: String) : ValidationResult()
}
