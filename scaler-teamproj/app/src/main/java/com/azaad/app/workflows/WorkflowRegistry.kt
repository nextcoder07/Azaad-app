package com.azaad.app.workflows

import com.azaad.app.ai.TargetApplication
import com.azaad.app.ai.WorkflowId

class WorkflowRegistry(
    workflows: List<Workflow>,
) {
    private val map: Map<WorkflowId, Workflow> = workflows.associateBy { it.id }

    fun isRegistered(id: WorkflowId): Boolean = id in map

    fun get(id: WorkflowId): Workflow? = map[id]

    fun isCompatible(id: WorkflowId, application: TargetApplication): Boolean {
        val wf = map[id] ?: return false
        return application in wf.supportedApplications
    }

    fun allIds(): Set<WorkflowId> = map.keys
}
