package com.azaad.app.workflows

/**
 * In-memory execution context for the active workflow.
 * Never holds live AccessibilityNodeInfo references.
 */
data class WorkflowContext(
    val sessionId: String,
    val taskId: String,
    val activePackage: String?,
    val currentAdapterId: String?,
    val currentSnapshotId: String?,
    val currentStepIndex: Int,
    val pendingConfirmationId: String? = null,
    val pendingClarificationId: String? = null,
)
