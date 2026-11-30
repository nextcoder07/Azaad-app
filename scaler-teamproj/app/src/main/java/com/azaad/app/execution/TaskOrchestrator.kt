package com.azaad.app.execution

import com.azaad.app.adapters.AdapterRegistry
import com.azaad.app.ai.TargetApplication
import com.azaad.app.core.AzaadErrorCode
import com.azaad.app.core.AzaadFailure
import com.azaad.app.core.ConversationManager
import com.azaad.app.core.OutcomeType
import com.azaad.app.core.PendingClarification
import com.azaad.app.core.PendingConfirmation
import com.azaad.app.core.ResponsePolicyEngine
import com.azaad.app.core.SessionState
import com.azaad.app.core.StateController
import com.azaad.app.core.StepState
import com.azaad.app.core.TaskState
import com.azaad.app.data.preferences.PreferencesRepository
import com.azaad.app.data.remote.ActivityRepository
import com.azaad.app.workflows.StepExecutionResult
import com.azaad.app.workflows.VerificationResult
import com.azaad.app.workflows.WorkflowContext
import com.azaad.app.workflows.WorkflowInput
import com.azaad.app.workflows.WorkflowRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.UUID

class TaskOrchestrator(
    private val stateController: StateController,
    private val workflowRegistry: WorkflowRegistry,
    private val adapterRegistry: AdapterRegistry,
    private val preferencesRepository: PreferencesRepository,
    private val planBuilder: TaskPlanBuilder,
    private val actionPolicyEngine: ActionPolicyEngine,
    private val conversationManager: ConversationManager,
    private val responsePolicy: ResponsePolicyEngine,
    private val executionQueue: ExecutionQueue,
    private val activityRepository: ActivityRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var activeJob: Job? = null
    private var currentPlan: TaskPlan? = null
    private val confirmedStepIds = HashSet<String>()

    @Volatile
    private var cancelRequested = false

    @Volatile
    private var pauseAfterCurrentStep = false

    @Volatile
    private var onPendingCommandReady: (suspend (String) -> Unit)? = null

    fun setPendingCommandDispatcher(dispatcher: suspend (String) -> Unit) {
        onPendingCommandReady = dispatcher
    }

    fun hasActiveOrPausedTask(): Boolean {
        val ts = stateController.state.value.taskState
        return currentPlan != null && ts in setOf(
            TaskState.PLANNING,
            TaskState.WAITING_FOR_TARGET,
            TaskState.WAITING_FOR_CLARIFICATION,
            TaskState.WAITING_FOR_CONFIRMATION,
            TaskState.EXECUTING,
            TaskState.VERIFYING,
        )
    }

    fun isActivelyExecuting(): Boolean {
        val ts = stateController.state.value.taskState
        return activeJob?.isActive == true && ts in setOf(
            TaskState.PLANNING,
            TaskState.EXECUTING,
            TaskState.VERIFYING,
        )
    }

    suspend fun startWorkflows(
        goalEnglish: String,
        inputs: List<WorkflowInput>,
    ) {
        val prefs = preferencesRepository.getCurrentPreferences()
        for (input in inputs) {
            val adapterId = when (input.application) {
                TargetApplication.CHROME -> adapterRegistry.chromeAdapter.id
                TargetApplication.ANDROID_SETTINGS -> adapterRegistry.settingsAdapter.id
                TargetApplication.FILES -> adapterRegistry.filesAdapter.id
                TargetApplication.WHATSAPP -> adapterRegistry.whatsAppAdapter.id
                TargetApplication.YOUTUBE -> adapterRegistry.youtubeAdapter.id
            }
            if (!adapterRegistry.isAdapterEnabled(adapterId, prefs)) {
                val msg = "${input.application.name.lowercase().replace('_', ' ')} integration is disabled in Settings."
                stateController.update {
                    it.copy(
                        taskState = TaskState.FAILED,
                        latestOutcomeType = OutcomeType.FAILED,
                        latestOutcomeMessage = msg,
                        lastFailure = AzaadFailure(
                            AzaadErrorCode.UNSUPPORTED_APPLICATION,
                            msg,
                            retryAllowed = false,
                            stopTask = true,
                            canResumePendingTask = false,
                        ),
                    )
                }
                responsePolicy.speak(msg)
                return
            }
        }

        val sessionId = stateController.state.value.sessionId ?: "local-session"
        val buildOutcome = planBuilder.buildPlan(
            sessionId = sessionId,
            goalEnglish = goalEnglish,
            inputs = inputs,
            activePackage = stateController.state.value.activePackage,
            activeSnapshotId = null,
        )

        when (buildOutcome) {
            is PlanBuildOutcome.NeedsClarification -> {
                conversationManager.setPendingClarification(
                    PendingClarification(
                        id = UUID.randomUUID().toString(),
                        prompt = buildOutcome.prompt,
                        options = emptyList(),
                        targetDescription = null,
                        stepId = null,
                    ),
                )
                responsePolicy.speak(buildOutcome.prompt)
            }
            is PlanBuildOutcome.Rejected -> {
                stateController.update {
                    it.copy(
                        taskState = TaskState.FAILED,
                        latestOutcomeType = OutcomeType.FAILED,
                        latestOutcomeMessage = buildOutcome.reason,
                    )
                }
                responsePolicy.speak(buildOutcome.reason)
            }
            is PlanBuildOutcome.Built -> {
                cancelRequested = false
                pauseAfterCurrentStep = false
                confirmedStepIds.clear()
                conversationManager.clearPausedForQuestion()
                currentPlan = buildOutcome.plan
                stateController.setTaskPlan(buildOutcome.plan)
                responsePolicy.resetProgressTimer()
                launchExecutionLoop()
            }
        }
    }

    fun pauseAfterCurrentSafeActionForQuestion() {
        pauseAfterCurrentStep = true
        conversationManager.markPausedForQuestion()
    }

    fun resumePausedTask() {
        val plan = currentPlan ?: return
        if (stateController.state.value.sessionState != SessionState.ACTIVE) return
        pauseAfterCurrentStep = false
        conversationManager.clearPausedForQuestion()
        if (activeJob?.isActive != true && plan.currentStepIndex < plan.steps.size) {
            launchExecutionLoop()
        }
    }

    fun resumeAfterConfirmation(confirmed: Boolean) {
        val plan = currentPlan ?: return
        val pending = stateController.state.value.pendingConfirmation ?: return
        conversationManager.setPendingConfirmation(null)

        if (!confirmed) {
            val step = plan.currentStep()
            val isWhatsAppSendAfterCompose = step?.operation == OperationType.CLICK_SEND
            cancelCurrentTask(
                customMessage = if (isWhatsAppSendAfterCompose) {
                    "Message was not sent. Your draft remains in the composer."
                } else {
                    "Action cancelled."
                },
            )
            return
        }

        confirmedStepIds.add(pending.stepId)
        launchExecutionLoop()
    }

    fun resumeAfterClarification(answer: String) {
        val plan = currentPlan
        val pending = stateController.state.value.pendingClarification ?: return
        conversationManager.setPendingClarification(null)

        if (plan == null || pending.stepId == null) {
            return
        }

        val idx = plan.currentStepIndex
        val step = plan.steps.getOrNull(idx) ?: return
        val parsedOrdinal = parseOrdinalFromAnswer(answer)
        val matchedOption = matchOptionFromAnswer(answer, pending.options)

        val updatedStep = step.copy(
            targetDescription = matchedOption ?: if (parsedOrdinal == null) answer.trim() else step.targetDescription,
            ordinal = parsedOrdinal ?: step.ordinal,
            status = StepState.READY,
        )
        val updatedSteps = plan.steps.toMutableList().apply { set(idx, updatedStep) }
        val updatedPlan = plan.copy(steps = updatedSteps)
        currentPlan = updatedPlan
        stateController.setTaskPlan(updatedPlan)
        launchExecutionLoop()
    }

    fun cancelCurrentTask(customMessage: String = "Current task cancelled.") {
        cancelRequested = true
        pauseAfterCurrentStep = false
        conversationManager.setPendingConfirmation(null)
        conversationManager.setPendingClarification(null)
        conversationManager.clearPausedForQuestion()

        val plan = currentPlan
        if (plan != null) {
            val updatedSteps = plan.steps.map { step ->
                if (step.status == StepState.SUCCEEDED || step.status == StepState.FAILED) {
                    step
                } else {
                    step.copy(status = StepState.CANCELLED)
                }
            }
            val cancelledPlan = plan.copy(steps = updatedSteps, status = TaskState.CANCELLED)
            currentPlan = null
            stateController.update {
                it.copy(
                    currentTaskPlan = cancelledPlan,
                    taskState = TaskState.CANCELLED,
                    latestOutcomeType = OutcomeType.CANCELLED,
                    latestOutcomeMessage = customMessage,
                )
            }
            scope.launch(Dispatchers.IO) {
                activityRepository.logEvent(
                    sessionId = stateController.state.value.sessionId,
                    appPackage = stateController.state.value.activePackage,
                    workflowId = plan.workflowInputs.firstOrNull()?.workflowId?.name,
                    operation = "TASK_CANCELLED",
                    outcome = OutcomeType.CANCELLED,
                    errorCode = AzaadErrorCode.TASK_CANCELLED,
                )
            }
        }
        responsePolicy.speak(customMessage)
    }

    fun clearOnSessionEnd() {
        cancelRequested = true
        activeJob?.cancel()
        activeJob = null
        currentPlan = null
        confirmedStepIds.clear()
        pauseAfterCurrentStep = false
    }

    private fun launchExecutionLoop() {
        if (activeJob?.isActive == true) return
        activeJob = scope.launch {
            val planStartMs = System.currentTimeMillis()
            var lastSpokenOutcome: String? = null

            while (true) {
                val plan = currentPlan ?: break
                if (cancelRequested) break
                if (stateController.state.value.sessionState != SessionState.ACTIVE) break
                if (pauseAfterCurrentStep) break

                val idx = plan.currentStepIndex
                if (idx >= plan.steps.size) {
                    val donePlan = plan.copy(status = TaskState.COMPLETED)
                    val finalMsg = lastSpokenOutcome ?: ResponsePolicyEngine.TASK_COMPLETED
                    currentPlan = null
                    com.azaad.app.core.AzaadLogger.i(
                        com.azaad.app.core.AzaadLogger.TAG_EXEC,
                        "Task COMPLETED silently: \"${plan.goalEnglish}\"",
                        "Outcome: $finalMsg",
                    )
                    stateController.update {
                        it.copy(
                            currentTaskPlan = donePlan,
                            taskState = TaskState.COMPLETED,
                            latestOutcomeType = OutcomeType.SUCCESS,
                            latestOutcomeMessage = finalMsg,
                        )
                    }
                    dispatchNextQueuedCommandIfAny()
                    break
                }

                val step = plan.steps[idx]
                val dependenciesMet = step.dependsOn.all { depId ->
                    plan.steps.firstOrNull { it.stepId == depId }?.status == StepState.SUCCEEDED
                }
                if (!dependenciesMet) {
                    failTask(
                        plan = plan,
                        failedIndex = idx,
                        failure = AzaadFailure(
                            AzaadErrorCode.POSTCONDITION_FAILED,
                            "Previous step did not complete.",
                            retryAllowed = false,
                            stopTask = true,
                            canResumePendingTask = false,
                        ),
                    )
                    break
                }

                if (actionPolicyEngine.requiresConfirmation(step) && step.stepId !in confirmedStepIds) {
                    val prompt = actionPolicyEngine.buildConfirmationPrompt(step)
                    updateStepStatus(idx, StepState.WAITING_FOR_CONFIRMATION)
                    conversationManager.setPendingConfirmation(
                        PendingConfirmation(
                            id = UUID.randomUUID().toString(),
                            prompt = prompt,
                            actionDescription = step.expectedOutcome,
                            stepId = step.stepId,
                        ),
                    )
                    responsePolicy.speak(prompt)
                    break
                }

                val workflow = workflowRegistry.get(step.workflowId)
                if (workflow == null) {
                    failTask(
                        plan = plan,
                        failedIndex = idx,
                        failure = AzaadFailure(
                            AzaadErrorCode.INVALID_WORKFLOW_REQUEST,
                            "Workflow ${step.workflowId} is unavailable.",
                            retryAllowed = false,
                            stopTask = true,
                            canResumePendingTask = false,
                        ),
                    )
                    break
                }

                updateStepStatus(idx, StepState.EXECUTING, TaskState.EXECUTING)
                val stepStartTime = System.currentTimeMillis()
                val context = WorkflowContext(
                    sessionId = stateController.state.value.sessionId ?: "local-session",
                    taskId = plan.taskId,
                    activePackage = stateController.state.value.activePackage,
                    currentAdapterId = plan.adapterId,
                    currentSnapshotId = null,
                    currentStepIndex = idx,
                )

                val execResult = UiMutationSerializer.withUiLock {
                    workflow.executeStep(step, context)
                }
                when (execResult) {
                    is StepExecutionResult.NeedsClarification -> {
                        updateStepStatus(idx, StepState.RESOLVING_TARGET, TaskState.WAITING_FOR_CLARIFICATION)
                        conversationManager.setPendingClarification(
                            PendingClarification(
                                id = UUID.randomUUID().toString(),
                                prompt = execResult.prompt,
                                options = execResult.options,
                                targetDescription = execResult.targetDescription,
                                stepId = step.stepId,
                            ),
                        )
                        responsePolicy.speak(execResult.prompt)
                        return@launch
                    }

                    is StepExecutionResult.Failed -> {
                        val durationMs = System.currentTimeMillis() - stepStartTime
                        failTask(plan, idx, execResult.failure, details = execResult.failure.message, durationMs = durationMs)
                        return@launch
                    }

                    is StepExecutionResult.Executed -> {
                        if (cancelRequested) {
                            // Verify in-progress action before stopping
                            workflow.verifyStep(step, execResult, context)
                            cancelCurrentTask()
                            return@launch
                        }

                        updateStepStatus(idx, StepState.VERIFYING, TaskState.VERIFYING)
                        when (val verify = workflow.verifyStep(step, execResult, context)) {
                            is VerificationResult.Verified -> {
                                val durationMs = System.currentTimeMillis() - stepStartTime
                                lastSpokenOutcome = verify.message
                                logStepEvent(step, OutcomeType.SUCCESS, null, details = verify.message, durationMs = durationMs)
                                val updatedSteps = currentPlan?.steps?.toMutableList() ?: break
                                updatedSteps[idx] = step.copy(status = StepState.SUCCEEDED)
                                val nextIndex = idx + 1
                                if (nextIndex < updatedSteps.size) {
                                    updatedSteps[nextIndex] = updatedSteps[nextIndex].copy(status = StepState.READY)
                                }
                                val nextPlan = plan.copy(
                                    steps = updatedSteps,
                                    currentStepIndex = nextIndex,
                                    status = if (nextIndex >= updatedSteps.size) TaskState.COMPLETED else plan.status,
                                )
                                currentPlan = nextPlan
                                stateController.setTaskPlan(nextPlan)
                            }

                            is VerificationResult.Failed -> {
                                val durationMs = System.currentTimeMillis() - stepStartTime
                                failTask(plan, idx, verify.failure, OutcomeType.FAILED, details = verify.failure.message, durationMs = durationMs)
                                return@launch
                            }

                            is VerificationResult.Unknown -> {
                                val durationMs = System.currentTimeMillis() - stepStartTime
                                failTask(plan, idx, verify.failure, OutcomeType.UNKNOWN, details = verify.failure.message, durationMs = durationMs)
                                return@launch
                            }
                        }
                    }
                }
            }
        }
    }

    private fun updateStepStatus(
        index: Int,
        stepState: StepState,
        taskState: TaskState? = null,
    ) {
        val plan = currentPlan ?: return
        val updatedSteps = plan.steps.toMutableList()
        if (index in updatedSteps.indices) {
            updatedSteps[index] = updatedSteps[index].copy(status = stepState)
        }
        val updated = plan.copy(
            steps = updatedSteps,
            status = taskState ?: plan.status,
        )
        currentPlan = updated
        stateController.update {
            it.copy(
                currentTaskPlan = updated,
                taskState = taskState ?: it.taskState,
            )
        }
    }

    private fun failTask(
        plan: TaskPlan,
        failedIndex: Int,
        failure: AzaadFailure,
        outcomeType: OutcomeType = OutcomeType.FAILED,
        details: String? = null,
        durationMs: Long? = null,
    ) {
        val failedStep = plan.steps.getOrNull(failedIndex)
        if (failedStep != null) {
            logStepEvent(failedStep, outcomeType, failure.code, details = details ?: failure.message, durationMs = durationMs)
        }

        val updatedSteps = plan.steps.mapIndexed { idx, step ->
            when {
                idx < failedIndex -> step
                idx == failedIndex -> step.copy(status = if (outcomeType == OutcomeType.UNKNOWN) StepState.UNKNOWN else StepState.FAILED)
                else -> step.copy(status = StepState.SKIPPED)
            }
        }
        val finalTaskState = if (outcomeType == OutcomeType.UNKNOWN) TaskState.UNKNOWN else TaskState.FAILED
        val failedPlan = plan.copy(steps = updatedSteps, status = finalTaskState)
        currentPlan = null

        stateController.update {
            it.copy(
                currentTaskPlan = failedPlan,
                taskState = finalTaskState,
                latestOutcomeType = outcomeType,
                latestOutcomeMessage = failure.message,
                lastFailure = failure,
            )
        }
        com.azaad.app.core.AzaadLogger.w(
            com.azaad.app.core.AzaadLogger.TAG_EXEC,
            "Task FAILED (${failure.code.name}): \"${plan.goalEnglish}\"",
            failure.message,
        )
        responsePolicy.speak(failure.message)
    }

    private fun logStepEvent(
        step: WorkflowStep,
        outcome: OutcomeType,
        errorCode: AzaadErrorCode?,
        details: String? = null,
        durationMs: Long? = null,
    ) {
        val pkg = when (step.application) {
            TargetApplication.CHROME -> adapterRegistry.chromeAdapter.packageName
            TargetApplication.ANDROID_SETTINGS -> adapterRegistry.settingsAdapter.packageName
            TargetApplication.FILES -> adapterRegistry.filesAdapter.packageName
            TargetApplication.WHATSAPP -> adapterRegistry.whatsAppAdapter.packageName
            TargetApplication.YOUTUBE -> adapterRegistry.youtubeAdapter.packageName
        }
        com.azaad.app.core.AzaadLogger.logStepExecution(
            workflowId = step.workflowId.name,
            operation = step.operation.name,
            target = step.targetDescription ?: step.literalPayload,
            outcome = outcome,
            durationMs = durationMs ?: 0L,
            verificationDetails = details,
        )
        scope.launch(Dispatchers.IO) {
            activityRepository.logEvent(
                sessionId = stateController.state.value.sessionId,
                appPackage = pkg,
                workflowId = step.workflowId.name,
                operation = step.operation.name,
                outcome = outcome,
                errorCode = errorCode,
                details = details,
                durationMs = durationMs,
            )
        }
    }

    private fun dispatchNextQueuedCommandIfAny() {
        val next = executionQueue.poll() ?: return
        stateController.update { it.copy(pendingOrdinaryCommand = null) }
        scope.launch {
            onPendingCommandReady?.invoke(next)
        }
    }

    private fun parseOrdinalFromAnswer(answer: String): Int? {
        val lower = answer.lowercase()
        return when {
            "first" in lower || "1st" in lower || Regex("""\b1\b""").containsMatchIn(lower) -> 1
            "second" in lower || "2nd" in lower || Regex("""\b2\b""").containsMatchIn(lower) -> 2
            "third" in lower || "3rd" in lower || Regex("""\b3\b""").containsMatchIn(lower) -> 3
            "fourth" in lower || "4th" in lower || Regex("""\b4\b""").containsMatchIn(lower) -> 4
            "fifth" in lower || "5th" in lower || Regex("""\b5\b""").containsMatchIn(lower) -> 5
            else -> null
        }
    }

    private fun matchOptionFromAnswer(answer: String, options: List<String>): String? {
        if (options.isEmpty()) return null
        val lower = answer.lowercase().trim()
        return options.firstOrNull { opt ->
            val optLower = opt.lowercase()
            optLower == lower || optLower.contains(lower) || lower.contains(optLower)
        }
    }
}
