package com.azaad.app.runtime

import com.azaad.app.core.AzaadErrorCode
import com.azaad.app.core.AzaadFailure
import com.azaad.app.core.AzaadRuntimeState
import com.azaad.app.core.MicState
import com.azaad.app.core.OutcomeType
import com.azaad.app.core.PendingClarification
import com.azaad.app.core.PendingConfirmation
import com.azaad.app.core.ResponsePolicyEngine
import com.azaad.app.core.SessionControlAction
import com.azaad.app.core.SessionState
import com.azaad.app.core.StateController
import com.azaad.app.core.TaskState
import com.azaad.app.execution.TaskOrchestrator
import com.azaad.app.execution.TaskPlan
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * InteractionCoordinator (Level 1 Central Authority):
 * Sits across all four logical engines and owns:
 * - Current task and task plan
 * - Pending clarification & pending confirmation
 * - Completed and failed operations
 * - Task cancellation and interruption
 * - Authoritative derived runtime state
 *
 * All three Android components (MainActivity, VoiceSessionService, AzaadAccessibilityService)
 * report their actual status here. The coordinator derives the true operational state.
 *
 * Sequential execution guardrail:
 * Protects against conflicting UI actions and ensures confirmation-dependent steps are serialized.
 */
class InteractionCoordinator(
    private val stateController: StateController,
    private val screenIntelligence: ScreenIntelligenceEngine,
    private val understandingPlanning: UnderstandingPlanningEngine,
    private val universalInteraction: UniversalInteractionEngine,
    private val taskOrchestrator: TaskOrchestrator,
    private val responsePolicy: ResponsePolicyEngine,
    private val onSessionControlRequested: suspend (SessionControlAction) -> Unit,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val coordinatorScope = CoroutineScope(SupervisorJob() + dispatcher)
    private val executionMutex = Mutex()

    val runtimeState: StateFlow<AzaadRuntimeState> = stateController.state

    @Volatile
    private var isVoiceServiceRunning: Boolean = false

    @Volatile
    private var isAccessibilityConnected: Boolean = false

    @Volatile
    private var isActivityInForeground: Boolean = false

    fun reportVoiceServiceStatus(running: Boolean, micState: MicState) {
        isVoiceServiceRunning = running
        stateController.setMicState(micState)
        deriveAuthoritativeState()
    }

    fun reportAccessibilityStatus(connected: Boolean, activePackage: String?) {
        isAccessibilityConnected = connected
        screenIntelligence.onScreenObserved(activePackage)
        stateController.updateReadiness { it.copy(accessibilityEnabled = connected) }
        deriveAuthoritativeState()
    }

    fun reportActivityLifecycle(isInForeground: Boolean) {
        isActivityInForeground = isInForeground
    }

    /**
     * Derives the true operational state to prevent conflicting state across components.
     */
    private fun deriveAuthoritativeState() {
        val current = stateController.state.value
        if (current.sessionState == SessionState.ACTIVE && !isVoiceServiceRunning) {
            // Service died or process was terminated
            stateController.setSessionState(SessionState.INTERRUPTED)
            stateController.setMicState(MicState.OFF)
            stateController.setLastFailure(
                AzaadFailure(
                    code = AzaadErrorCode.MICROPHONE_INTERRUPTED,
                    message = "Voice session service stopped unexpectedly.",
                    retryAllowed = true,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }
    }

    /**
     * Entry point when VoiceProcessingEngine finalizes a speech transcript.
     * Speech intake and screen observation operate concurrently until this point.
     */
    fun onFinalTranscriptReceived(finalTranscript: FinalTranscript) {
        val currentSessionState = stateController.state.value.sessionState
        if (currentSessionState != SessionState.ACTIVE) return

        coordinatorScope.launch {
            val screenContext = screenIntelligence.getCurrentContext()

            stateController.update {
                it.copy(
                    lastRecognizedInstruction = finalTranscript.text,
                    taskState = TaskState.PLANNING,
                    statusBanner = "Planning action for: \"${finalTranscript.text}\"",
                )
            }

            val intentPlan = understandingPlanning.planInstruction(finalTranscript, screenContext)
            dispatchIntentPlan(intentPlan, screenContext)
        }
    }

    private suspend fun dispatchIntentPlan(
        plan: IntentPlan,
        screenContext: CurrentScreenContext,
    ) {
        when (plan.planType) {
            PlanType.LOCAL_ACTION -> {
                val command = plan.deterministicCommand
                if (command != null && isSessionControlCommand(command)) {
                    val action = SessionControlAction.valueOf(command)
                    onSessionControlRequested(action)
                    return
                }

                executePlanSequentially(plan, screenContext)
            }
            PlanType.CONTEXTUAL_ACTION -> {
                executePlanSequentially(plan, screenContext)
            }
            PlanType.INFORMATION_QUERY -> {
                val answer = plan.informationAnswer ?: "I could not find an answer for that."
                stateController.update {
                    it.copy(
                        taskState = TaskState.COMPLETED,
                        latestOutcomeMessage = answer,
                        latestOutcomeType = OutcomeType.SUCCESS,
                        statusBanner = answer,
                    )
                }
                responsePolicy.speak(answer)
            }
            PlanType.UNSUPPORTED -> {
                val reason = plan.explanation ?: "That instruction is not supported."
                stateController.update {
                    it.copy(
                        taskState = TaskState.FAILED,
                        latestOutcomeMessage = reason,
                        latestOutcomeType = OutcomeType.FAILED,
                        statusBanner = reason,
                    )
                }
                responsePolicy.speak(reason)
            }
            PlanType.CLARIFICATION_NEEDED -> {
                stateController.update {
                    it.copy(
                        taskState = TaskState.WAITING_FOR_CLARIFICATION,
                        statusBanner = plan.explanation,
                    )
                }
                plan.explanation?.let { responsePolicy.speak(it) }
            }
            PlanType.CONFIRMATION_NEEDED -> {
                stateController.update {
                    it.copy(
                        taskState = TaskState.WAITING_FOR_CONFIRMATION,
                        pendingConfirmation = plan.pendingConfirmation,
                        statusBanner = plan.explanation,
                    )
                }
                plan.explanation?.let { responsePolicy.speak(it) }
            }
        }
    }

    private suspend fun executePlanSequentially(
        plan: IntentPlan,
        screenContext: CurrentScreenContext,
    ) {
        executionMutex.withLock {
            universalInteraction.executeIntentPlan(
                plan = plan,
                currentContext = screenContext,
                onActionResult = { result ->
                    stateController.update {
                        it.copy(
                            taskState = if (result.success) TaskState.COMPLETED else TaskState.FAILED,
                            latestOutcomeMessage = result.verifiedOutcome ?: result.failure?.message,
                            latestOutcomeType = if (result.success) OutcomeType.SUCCESS else OutcomeType.FAILED,
                            lastFailure = result.failure,
                        )
                    }
                },
            )
        }
    }

    fun cancelCurrentTask() {
        taskOrchestrator.cancelCurrentTask()
        stateController.update {
            it.copy(
                taskState = TaskState.CANCELLED,
                currentTaskPlan = null,
                pendingConfirmation = null,
                pendingClarification = null,
                statusBanner = "Task cancelled.",
            )
        }
        responsePolicy.speak("Task cancelled.")
    }

    fun handleInterruption(reason: String) {
        taskOrchestrator.cancelCurrentTask()
        stateController.update {
            it.copy(
                sessionState = SessionState.INTERRUPTED,
                micState = MicState.INTERRUPTED,
                taskState = TaskState.IDLE,
                lastFailure = AzaadFailure(
                    code = AzaadErrorCode.TASK_INTERRUPTED,
                    message = reason,
                    retryAllowed = true,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }
    }

    private fun isSessionControlCommand(command: String): Boolean = try {
        SessionControlAction.valueOf(command)
        true
    } catch (_: Exception) {
        false
    }
}
