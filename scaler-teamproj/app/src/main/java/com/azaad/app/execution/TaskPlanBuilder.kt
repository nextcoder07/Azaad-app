package com.azaad.app.execution

import com.azaad.app.adapters.AdapterRegistry
import com.azaad.app.ai.TargetApplication
import com.azaad.app.core.StepState
import com.azaad.app.core.TaskState
import com.azaad.app.workflows.ValidationResult
import com.azaad.app.workflows.WorkflowContext
import com.azaad.app.workflows.WorkflowInput
import com.azaad.app.workflows.WorkflowRegistry
import java.util.UUID

sealed class PlanBuildOutcome {
    data class Built(val plan: TaskPlan) : PlanBuildOutcome()
    data class NeedsClarification(val prompt: String) : PlanBuildOutcome()
    data class Rejected(val reason: String) : PlanBuildOutcome()
}

class TaskPlanBuilder(
    private val workflowRegistry: WorkflowRegistry,
    private val adapterRegistry: AdapterRegistry,
) {
    suspend fun buildPlan(
        sessionId: String,
        goalEnglish: String,
        inputs: List<WorkflowInput>,
        activePackage: String?,
        activeSnapshotId: String?,
    ): PlanBuildOutcome {
        if (inputs.isEmpty()) {
            return PlanBuildOutcome.Rejected("No workflows requested.")
        }

        val taskId = UUID.randomUUID().toString()
        val allSteps = mutableListOf<WorkflowStep>()
        var lastPreviousStepId: String? = null
        var seqCounter = 1

        for (input in inputs) {
            val workflow = workflowRegistry.get(input.workflowId)
                ?: return PlanBuildOutcome.Rejected("Workflow ${input.workflowId} is not registered.")
            if (!workflowRegistry.isCompatible(input.workflowId, input.application)) {
                return PlanBuildOutcome.Rejected("Workflow ${input.workflowId} is incompatible with ${input.application}.")
            }
            when (val validation = workflow.validateInput(input)) {
                is ValidationResult.NeedsClarification -> return PlanBuildOutcome.NeedsClarification(validation.prompt)
                is ValidationResult.Invalid -> return PlanBuildOutcome.Rejected(validation.reason)
                is ValidationResult.Valid -> Unit
            }

            val context = WorkflowContext(
                sessionId = sessionId,
                taskId = taskId,
                activePackage = activePackage,
                currentAdapterId = adapterIdFor(input.application),
                currentSnapshotId = activeSnapshotId,
                currentStepIndex = allSteps.size,
            )
            val builtSteps = workflow.buildSteps(context, input)
            val idMap = mutableMapOf<String, String>()
            val firstNewSeq = seqCounter
            for ((offset, step) in builtSteps.withIndex()) {
                idMap[step.stepId] = "$taskId-s${firstNewSeq + offset}"
            }
            for (step in builtSteps) {
                val mappedDepends = if (step.dependsOn.isEmpty()) {
                    if (lastPreviousStepId != null) listOf(lastPreviousStepId) else emptyList()
                } else {
                    step.dependsOn.map { dep -> idMap[dep] ?: dep }
                }
                val newStepId = idMap[step.stepId] ?: "$taskId-s$seqCounter"
                val resequenced = step.copy(
                    stepId = newStepId,
                    sequence = seqCounter,
                    dependsOn = mappedDepends,
                    status = if (seqCounter == 1) StepState.READY else StepState.QUEUED,
                )
                allSteps.add(resequenced)
                seqCounter++
            }
            lastPreviousStepId = allSteps.lastOrNull()?.stepId
        }

        val primaryApp = inputs.first().application
        val plan = TaskPlan(
            taskId = taskId,
            goalEnglish = goalEnglish,
            primaryApplication = primaryApp,
            adapterId = adapterIdFor(primaryApp),
            workflowInputs = inputs,
            steps = allSteps,
            currentStepIndex = 0,
            status = TaskState.PLANNING,
        )
        return PlanBuildOutcome.Built(plan)
    }

    private fun adapterIdFor(app: TargetApplication): String = when (app) {
        TargetApplication.CHROME -> adapterRegistry.chromeAdapter.id
        TargetApplication.ANDROID_SETTINGS -> adapterRegistry.settingsAdapter.id
        TargetApplication.FILES -> adapterRegistry.filesAdapter.id
        TargetApplication.WHATSAPP -> adapterRegistry.whatsAppAdapter.id
        TargetApplication.YOUTUBE -> adapterRegistry.youtubeAdapter.id
    }
}
