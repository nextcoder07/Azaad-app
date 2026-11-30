package com.azaad.app.core

import com.azaad.app.execution.TaskPlan
import com.azaad.app.formfill.FormFillState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class AzaadRuntimeState(
    val sessionId: String? = null,
    val sessionState: SessionState = SessionState.IDLE,
    val micState: MicState = MicState.OFF,
    val taskState: TaskState = TaskState.IDLE,
    val activePackage: String? = null,
    val activeAppName: String? = null,
    val lastRecognizedInstruction: String? = null,
    val currentTaskPlan: TaskPlan? = null,
    val latestOutcomeMessage: String? = null,
    val latestOutcomeType: OutcomeType? = null,
    val pendingQuestion: String? = null,
    val pendingClarification: PendingClarification? = null,
    val pendingConfirmation: PendingConfirmation? = null,
    val activeFormFillState: FormFillState? = null,
    val pendingOrdinaryCommand: String? = null,
    val isUploadQueueFull: Boolean = false,
    val waitingUtteranceCount: Int = 0,
    val lastFailure: AzaadFailure? = null,
    val readiness: SessionReadiness = SessionReadiness(),
    val statusBanner: String? = null,
)

class StateController {
    private val _state = MutableStateFlow(AzaadRuntimeState())
    val state: StateFlow<AzaadRuntimeState> = _state.asStateFlow()

    fun update(transform: (AzaadRuntimeState) -> AzaadRuntimeState) {
        _state.update(transform)
    }

    fun setSessionState(sessionState: SessionState) {
        _state.update { it.copy(sessionState = sessionState) }
    }

    fun setMicState(micState: MicState) {
        _state.update { it.copy(micState = micState) }
    }

    fun setTaskState(taskState: TaskState) {
        _state.update { it.copy(taskState = taskState) }
    }

    fun setActiveApp(packageName: String?, displayName: String?) {
        _state.update { it.copy(activePackage = packageName, activeAppName = displayName) }
    }

    fun setTaskPlan(plan: TaskPlan?) {
        _state.update { it.copy(currentTaskPlan = plan) }
    }

    fun setLastFailure(failure: AzaadFailure?) {
        _state.update { it.copy(lastFailure = failure) }
    }

    fun updateReadiness(transform: (SessionReadiness) -> SessionReadiness) {
        _state.update { it.copy(readiness = transform(it.readiness)) }
    }

    fun clearTransientSessionState() {
        _state.update { current ->
            current.copy(
                sessionId = null,
                taskState = TaskState.IDLE,
                lastRecognizedInstruction = null,
                currentTaskPlan = null,
                pendingQuestion = null,
                pendingClarification = null,
                pendingConfirmation = null,
                activeFormFillState = null,
                pendingOrdinaryCommand = null,
                isUploadQueueFull = false,
                waitingUtteranceCount = 0,
                statusBanner = null,
            )
        }
    }
}
