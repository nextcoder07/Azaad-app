package com.azaad.app.core

import com.azaad.app.execution.ExecutionQueue
import com.azaad.app.execution.TaskPlan

/**
 * Maintains in-memory conversational context (only one active question/confirmation at a time)
 * and answers task-status or unsupported content questions locally without calling AI.
 */
class ConversationManager(
    private val stateController: StateController,
    private val executionQueue: ExecutionQueue,
) {
    @Volatile
    var pausedDueToMidTaskQuestion: Boolean = false
        private set

    fun hasPendingConfirmation(): Boolean =
        stateController.state.value.pendingConfirmation != null

    fun hasPendingClarification(): Boolean =
        stateController.state.value.pendingClarification != null

    fun isAwaitingFormDictation(): Boolean =
        stateController.state.value.activeFormFillState?.awaitingDictation == true

    fun isAwaitingFormConfirmation(): Boolean =
        stateController.state.value.activeFormFillState?.awaitingConfirmation == true

    fun setPendingConfirmation(confirmation: PendingConfirmation?) {
        stateController.update {
            it.copy(
                pendingConfirmation = confirmation,
                pendingClarification = if (confirmation != null) null else it.pendingClarification,
                pendingQuestion = confirmation?.prompt,
                taskState = if (confirmation != null) TaskState.WAITING_FOR_CONFIRMATION else it.taskState,
            )
        }
    }

    fun setPendingClarification(clarification: PendingClarification?) {
        stateController.update {
            it.copy(
                pendingClarification = clarification,
                pendingConfirmation = if (clarification != null) null else it.pendingConfirmation,
                pendingQuestion = clarification?.prompt,
                taskState = if (clarification != null) TaskState.WAITING_FOR_CLARIFICATION else it.taskState,
            )
        }
    }

    fun markPausedForQuestion() {
        pausedDueToMidTaskQuestion = true
    }

    fun clearPausedForQuestion() {
        pausedDueToMidTaskQuestion = false
    }

    fun answerStatusQuestion(normalizedQuery: String): String {
        val state = stateController.state.value
        val plan: TaskPlan? = state.currentTaskPlan

        return when {
            normalizedQuery.contains("did it work") ||
                normalizedQuery.contains("did you open") ||
                normalizedQuery.contains("is the task complete") ||
                normalizedQuery.contains("is it done") -> {
                when (state.latestOutcomeType) {
                    OutcomeType.SUCCESS -> state.latestOutcomeMessage ?: "Yes, the last operation succeeded."
                    OutcomeType.FAILED -> state.latestOutcomeMessage ?: "No, the last operation failed."
                    OutcomeType.UNKNOWN -> state.latestOutcomeMessage ?: "I couldn't verify whether the operation worked."
                    OutcomeType.CANCELLED -> "The task was cancelled."
                    OutcomeType.INTERRUPTED -> "The task was interrupted."
                    null -> if (plan != null && state.taskState == TaskState.EXECUTING) {
                        "The task is still running."
                    } else {
                        "No task has completed yet in this session."
                    }
                }
            }

            normalizedQuery.contains("what's left") || normalizedQuery.contains("what is left") -> {
                if (plan == null) {
                    "There is no active task right now."
                } else {
                    val done = plan.steps.filter { it.status == StepState.SUCCEEDED }
                    val remaining = plan.steps.filter {
                        it.status == StepState.QUEUED || it.status == StepState.READY || it.status == StepState.EXECUTING
                    }
                    if (remaining.isEmpty()) {
                        "All steps in ${plan.goalEnglish} are finished."
                    } else {
                        val donePart = if (done.isNotEmpty()) "${done.last().expectedOutcome}. " else ""
                        "${donePart}Still remaining: ${remaining.joinToString(", then ") { it.expectedOutcome }}."
                    }
                }
            }

            else -> {
                // "What is Azaad doing?" / "What are you doing?"
                val currentStep = plan?.currentStep()
                when {
                    state.activeFormFillState?.isActive == true -> {
                        val fieldName = state.activeFormFillState.currentField?.category?.spokenPromptName ?: "a field"
                        "I'm filling the $fieldName field on the current form."
                    }
                    currentStep != null && state.taskState in setOf(
                        TaskState.EXECUTING,
                        TaskState.VERIFYING,
                        TaskState.WAITING_FOR_TARGET,
                        TaskState.WAITING_FOR_CLARIFICATION,
                        TaskState.WAITING_FOR_CONFIRMATION,
                    ) -> "I'm working on: ${currentStep.expectedOutcome}."
                    state.pendingConfirmation != null -> state.pendingConfirmation.prompt
                    state.pendingClarification != null -> state.pendingClarification.prompt
                    else -> "I'm listening for your next English instruction."
                }
            }
        }
    }

    fun clearAll() {
        pausedDueToMidTaskQuestion = false
        executionQueue.clear()
        stateController.update {
            it.copy(
                pendingQuestion = null,
                pendingClarification = null,
                pendingConfirmation = null,
                pendingOrdinaryCommand = null,
            )
        }
    }
}
