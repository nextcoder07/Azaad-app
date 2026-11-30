package com.azaad.app.workflows

import com.azaad.app.ai.WorkflowId
import com.azaad.app.core.AzaadErrorCode
import com.azaad.app.core.AzaadFailure

class WorkflowRunner(
    private val registry: WorkflowRegistry,
) {
    fun lookupAndValidate(input: WorkflowInput): Result<Workflow> {
        val workflow = registry.get(input.workflowId)
            ?: return Result.failure(
                IllegalArgumentException("Unsupported workflow: ${input.workflowId}"),
            )
        if (!registry.isCompatible(input.workflowId, input.application)) {
            return Result.failure(
                IllegalArgumentException("Workflow ${input.workflowId} cannot run on ${input.application}"),
            )
        }
        return Result.success(workflow)
    }

    fun unsupportedFailure(id: WorkflowId): AzaadFailure = AzaadFailure(
        code = AzaadErrorCode.INVALID_WORKFLOW_REQUEST,
        message = "Workflow $id is not supported.",
        retryAllowed = false,
        stopTask = true,
        canResumePendingTask = false,
    )
}
