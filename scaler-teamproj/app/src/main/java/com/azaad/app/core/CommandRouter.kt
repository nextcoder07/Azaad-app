package com.azaad.app.core

import com.azaad.app.accessibility.FocusActionOutcome
import com.azaad.app.accessibility.FocusAndScrollController
import com.azaad.app.accessibility.SnapshotManager
import com.azaad.app.ai.AICommandInterpreter
import com.azaad.app.ai.InterpretationOutcome
import com.azaad.app.ai.ScrollDirection
import com.azaad.app.ai.agent.AgentExecutionResult
import com.azaad.app.ai.agent.AgentOrchestrator
import com.azaad.app.context.ContextEngine
import com.azaad.app.execution.ExecutionQueue
import com.azaad.app.execution.TaskOrchestrator
import com.azaad.app.formfill.FormFillController
import com.azaad.app.runtime.ScreenIntelligenceEngine
import com.azaad.app.security.SecurityClassifier
import com.azaad.app.ai.WorkflowId
import com.azaad.app.workflows.WorkflowInput

/**
 * Routes finalized English transcripts in strict priority order:
 * 1. SESSION_CONTROL
 * 2. Pending confirmation (form confirmation or action confirmation)
 * 3. Pending clarification
 * 4. Active form-fill dictation
 * 5. Protected-screen local firewall (PROTECTED_INTERACTION / UNKNOWN_RESTRICTED: AI hard-blocked)
 * 6. Question / Help request & local deterministic CommandParser
 * 7. Iterative AgentOrchestrator (only when local parser returns NEEDS_INTERPRETATION)
 */
class CommandRouter(
    private val stateController: StateController,
    private val commandParser: CommandParser,
    private val conversationManager: ConversationManager,
    private val formFillController: FormFillController,
    private val taskOrchestrator: TaskOrchestrator,
    private val executionQueue: ExecutionQueue,
    private val aiCommandInterpreter: AICommandInterpreter,
    private val responsePolicy: ResponsePolicyEngine,
    private val onSessionControl: suspend (SessionControlAction) -> Unit,
    private val instructionSegmenter: com.azaad.app.runtime.InstructionSegmenter = com.azaad.app.runtime.InstructionSegmenter(),
    private val activityRepository: com.azaad.app.data.remote.ActivityRepository? = null,
    private val enforceScreenSecurityGate: Boolean = false,
    private val protectedCommandParser: ProtectedCommandParser? = null,
    private val focusAndScrollController: FocusAndScrollController? = null,
    private val snapshotManager: SnapshotManager? = null,
    private val contextEngine: ContextEngine? = null,
    private val screenIntelligence: ScreenIntelligenceEngine? = null,
    private val agentOrchestrator: AgentOrchestrator? = null,
) {
    init {
        taskOrchestrator.setPendingCommandDispatcher { queuedTranscript ->
            routeTranscript(queuedTranscript)
        }
    }

    suspend fun routeTranscript(originalTranscript: String) {
        val trimmed = originalTranscript.trim()
        if (trimmed.isEmpty()) return

        AzaadLogger.logTranscript(trimmed)

        val wasAwaitingAiClarification =
            stateController.state.value.taskState == TaskState.WAITING_FOR_CLARIFICATION

        stateController.update {
            it.copy(
                lastRecognizedInstruction = trimmed,
                lastFailure = null,
                statusBanner = null,
                taskState = TaskState.CLASSIFYING,
            )
        }

        // 1. SESSION_CONTROL always takes highest priority.
        commandParser.parseSessionControl(trimmed)?.let { control ->
            if (control == SessionControlAction.CANCEL_TASK ||
                control == SessionControlAction.END_SESSION ||
                control == SessionControlAction.PAUSE_SESSION
            ) {
                focusAndScrollController?.stopContinuousScroll()
                agentOrchestrator?.cancelActive()
            }
            val sessId = stateController.state.value.sessionId
            val pkg = stateController.state.value.activePackage
            AzaadLogger.logInstructionRouting(trimmed, "SESSION_CONTROL", pkg, control.name)
            activityRepository?.logEvent(
                sessionId = sessId,
                appPackage = pkg,
                workflowId = "SESSION_CONTROL",
                operation = control.name,
                outcome = OutcomeType.SUCCESS,
                details = "Spoken session control: \"$trimmed\"",
                route = "SESSION_CONTROL",
            )
            onSessionControl(control)
            return
        }

        if (stateController.state.value.sessionState != SessionState.ACTIVE) {
            return
        }

        // 2a. Pending form-fill confirmation
        if (conversationManager.isAwaitingFormConfirmation()) {
            AzaadLogger.logInstructionRouting(trimmed, "FORM_CONFIRMATION", stateController.state.value.activePackage)
            when (commandParser.parseConfirmation(trimmed)) {
                CommandParser.ConfirmationDecision.CONFIRMED ->
                    formFillController.onConfirmationAnswer(confirmed = true, repeatRequested = false)
                CommandParser.ConfirmationDecision.REPEAT ->
                    formFillController.onConfirmationAnswer(confirmed = false, repeatRequested = true)
                CommandParser.ConfirmationDecision.DENIED ->
                    formFillController.onConfirmationAnswer(confirmed = false, repeatRequested = false)
                CommandParser.ConfirmationDecision.AMBIGUOUS ->
                    responsePolicy.speak("Please say Confirm, Repeat, or Cancel.")
            }
            return
        }

        // 2b. Pending consequential task confirmation
        if (conversationManager.hasPendingConfirmation()) {
            AzaadLogger.logInstructionRouting(trimmed, "TASK_CONFIRMATION", stateController.state.value.activePackage)
            when (commandParser.parseConfirmation(trimmed)) {
                CommandParser.ConfirmationDecision.CONFIRMED ->
                    taskOrchestrator.resumeAfterConfirmation(confirmed = true)
                CommandParser.ConfirmationDecision.DENIED,
                CommandParser.ConfirmationDecision.REPEAT ->
                    taskOrchestrator.resumeAfterConfirmation(confirmed = false)
                CommandParser.ConfirmationDecision.AMBIGUOUS ->
                    responsePolicy.speak("Please say Yes or No.")
            }
            return
        }

        // 3. Pending target clarification
        if (conversationManager.hasPendingClarification()) {
            AzaadLogger.logInstructionRouting(trimmed, "CLARIFICATION_ANSWER", stateController.state.value.activePackage)
            taskOrchestrator.resumeAfterClarification(trimmed)
            return
        }

        // 4. Active form-fill dictation (exact original transcript preserved, never parsed as navigation!)
        if (conversationManager.isAwaitingFormDictation()) {
            AzaadLogger.logInstructionRouting(trimmed, "FORM_DICTATION", stateController.state.value.activePackage)
            formFillController.onDictationReceived(trimmed)
            return
        }

        val normalized = commandParser.normalizeForMatching(trimmed)

        // If a task was paused specifically for a mid-task question and user says "continue" / "resume task"
        if (conversationManager.pausedDueToMidTaskQuestion &&
            normalized in setOf("continue", "yes continue", "keep going", "go on", "resume task")
        ) {
            taskOrchestrator.resumePausedTask()
            return
        }

        // 4b. Pre-command security classification gate: protected screens never reach AI.
        val serviceLivePkg = com.azaad.app.accessibility.AzaadAccessibilityService.instance?.activePackageName()
            ?.takeUnless { com.azaad.app.accessibility.ScreenObserver.isTransientOverlayPackage(it) }
        val snapForRoute = if (snapshotManager != null) snapshotManager.getCurrentOrBuild() else null
        val snapPkg = snapForRoute?.packageName
            ?.takeUnless { com.azaad.app.accessibility.ScreenObserver.isTransientOverlayPackage(it) }
        val activePackage = serviceLivePkg ?: snapPkg ?: stateController.state.value.activePackage
        if (enforceScreenSecurityGate && snapshotManager != null) {
            val snap = snapForRoute
            val sec = SecurityClassifier.classifyScreen(snap?.packageName ?: activePackage, snap)
            AzaadLogger.d(
                AzaadLogger.TAG_SCREEN,
                "Security mode=${sec.securityMode.name} pkg=${sec.packageName ?: "unknown"}",
                sec.reason,
            )
            contextEngine?.onSecurityOrPackageTransition(snap?.packageName ?: activePackage, sec)
            if (sec.securityMode.blocksExternalAi) {
                routeProtectedTranscript(trimmed, activePackage)
                return
            }
        }

        // 4c. Follow-up answer to an AI clarification question (never runs on protected screens)
        val pendingAiQuestion = stateController.state.value.pendingQuestion
        if (wasAwaitingAiClarification && !pendingAiQuestion.isNullOrBlank()) {
            val directParse = commandParser.parse(trimmed, activePackage)
            val isExplicitNewCommand = directParse is ParseResult.SessionControl ||
                directParse is ParseResult.QuestionOrHelp ||
                directParse is ParseResult.UnsupportedContentRequest ||
                trimmed.trim().endsWith("?") ||
                (directParse is ParseResult.LocalWorkflow && directParse.workflows.any {
                    it.workflowId == WorkflowId.OPEN_APP ||
                        it.workflowId == WorkflowId.CHROME_BACK ||
                        it.workflowId == WorkflowId.CHROME_SEARCH
                })

            if (!isExplicitNewCommand) {
                stateController.update { it.copy(pendingQuestion = null) }
                if (normalized in setOf("no", "no thanks", "never mind", "skip", "neither")) {
                    AzaadLogger.logInstructionRouting(trimmed, "CLARIFICATION_DECLINED", activePackage, pendingAiQuestion)
                    stateController.update {
                        it.copy(
                            taskState = TaskState.COMPLETED,
                            latestOutcomeType = OutcomeType.CANCELLED,
                            latestOutcomeMessage = "Okay.",
                        )
                    }
                    return
                }
                if (agentOrchestrator != null) {
                    val followUpPrompt = "User answer to your question (\"$pendingAiQuestion\"): \"$trimmed\""
                    AzaadLogger.logInstructionRouting(trimmed, "AI_CLARIFICATION_REPLY", activePackage, followUpPrompt)
                    invokeAiFallback(followUpPrompt, activePackage)
                    return
                }
            } else {
                stateController.update { it.copy(pendingQuestion = null) }
            }
        }

        // 5. Local parser (handles questions, help, unsupported content requests, and deterministic commands)
        when (val parseResult = commandParser.parse(trimmed, activePackage)) {
            is ParseResult.SessionControl -> {
                onSessionControl(parseResult.action)
                return
            }

            is ParseResult.DirectFocusAction -> {
                executeFocusCommand(
                    cmd = parseResult.command,
                    fallbackTranscript = trimmed,
                    activePackage = activePackage,
                )
                return
            }

            is ParseResult.UnsupportedContentRequest -> {
                if (taskOrchestrator.isActivelyExecuting()) {
                    taskOrchestrator.pauseAfterCurrentSafeActionForQuestion()
                }
                responsePolicy.speak(parseResult.reason)
                return
            }

            is ParseResult.QuestionOrHelp -> {
                val wasRunning = taskOrchestrator.isActivelyExecuting()
                if (wasRunning) {
                    taskOrchestrator.pauseAfterCurrentSafeActionForQuestion()
                }
                val answer = if (parseResult.mode == IntentMode.QUESTION) {
                    conversationManager.answerStatusQuestion(parseResult.normalizedQuery)
                } else {
                    HelpCatalogue.findAnswer(parseResult.normalizedQuery)
                        ?: "Azaad supports Chrome, Android Settings, Files by Google, and limited WhatsApp actions using accessibility controls."
                }
                val fullReply = if (wasRunning) {
                    "$answer Do you want me to continue the task?"
                } else {
                    answer
                }
                AzaadLogger.logInstructionRouting(trimmed, "QUESTION_OR_HELP", activePackage, answer)
                activityRepository?.logEvent(
                    sessionId = stateController.state.value.sessionId,
                    appPackage = activePackage,
                    workflowId = "QUESTION_HELP",
                    operation = "ANSWER_QUESTION",
                    outcome = OutcomeType.SUCCESS,
                    details = "Spoken question: \"$trimmed\" -> Answer: $answer",
                    route = "QUESTION_OR_HELP",
                )
                stateController.update {
                    it.copy(
                        pendingQuestion = if (wasRunning) "Continue the paused task?" else null,
                        latestOutcomeMessage = answer,
                    )
                }
                responsePolicy.speak(fullReply)
                return
            }

            is ParseResult.NeedsClarification -> {
                AzaadLogger.logInstructionRouting(trimmed, "NEEDS_CLARIFICATION", activePackage, parseResult.prompt)
                activityRepository?.logEvent(
                    sessionId = stateController.state.value.sessionId,
                    appPackage = activePackage,
                    workflowId = "CLARIFICATION",
                    operation = "REQUEST_CLARIFICATION",
                    outcome = OutcomeType.UNKNOWN,
                    details = "Prompt: ${parseResult.prompt}",
                    route = "NEEDS_CLARIFICATION",
                )
                responsePolicy.speak(parseResult.prompt)
                return
            }

            is ParseResult.LocalWorkflow -> {
                AzaadLogger.logInstructionRouting(trimmed, "FAST_LOCAL", activePackage, parseResult.goalEnglish)
                activityRepository?.logEvent(
                    sessionId = stateController.state.value.sessionId,
                    appPackage = activePackage,
                    workflowId = parseResult.workflows.firstOrNull()?.workflowId?.name,
                    operation = parseResult.goalEnglish,
                    outcome = OutcomeType.SUCCESS,
                    details = "Spoken input: \"$trimmed\" -> Fast deterministic path (${parseResult.workflows.size} steps)",
                    route = "FAST_LOCAL",
                )
                dispatchOrQueueCommand(
                    originalTranscript = trimmed,
                    goalEnglish = parseResult.goalEnglish,
                    workflows = parseResult.workflows,
                )
                return
            }

            ParseResult.NeedsInterpretation -> {
                // Check if segmentable into multiple local deterministic commands first
                val segments = instructionSegmenter.segment(trimmed)
                if (segments.size > 1) {
                    val combinedWorkflows = mutableListOf<WorkflowInput>()
                    var allDeterministic = true
                    var effectivePackage = activePackage
                    for (seg in segments) {
                        val subParse = commandParser.parse(seg, effectivePackage)
                        if (subParse is ParseResult.LocalWorkflow) {
                            for (wf in subParse.workflows) {
                                // Deduplicate redundant OPEN_APP if already present in combined workflow
                                if (wf.workflowId == com.azaad.app.ai.WorkflowId.OPEN_APP &&
                                    combinedWorkflows.any { it.workflowId == com.azaad.app.ai.WorkflowId.OPEN_APP && it.application == wf.application }
                                ) {
                                    continue
                                }
                                combinedWorkflows.add(wf)
                                effectivePackage = when (wf.application) {
                                    com.azaad.app.ai.TargetApplication.CHROME -> com.azaad.app.adapters.ChromeAdapter.PACKAGE_NAME
                                    com.azaad.app.ai.TargetApplication.YOUTUBE -> com.azaad.app.adapters.YouTubeAdapter.PACKAGE_NAME
                                    com.azaad.app.ai.TargetApplication.WHATSAPP -> com.azaad.app.adapters.WhatsAppAdapter.PACKAGE_NAME
                                    com.azaad.app.ai.TargetApplication.FILES -> com.azaad.app.adapters.FilesAdapter.PACKAGE_NAME
                                    com.azaad.app.ai.TargetApplication.ANDROID_SETTINGS -> "com.android.settings"
                                }
                            }
                        } else {
                            allDeterministic = false
                            break
                        }
                    }
                    if (allDeterministic && combinedWorkflows.isNotEmpty()) {
                        AzaadLogger.logInstructionRouting(trimmed, "COMPOUND_SEGMENTED", activePackage, "${segments.size} segments")
                        activityRepository?.logEvent(
                            sessionId = stateController.state.value.sessionId,
                            appPackage = activePackage,
                            workflowId = combinedWorkflows.firstOrNull()?.workflowId?.name,
                            operation = "COMPOUND_COMMAND",
                            outcome = OutcomeType.SUCCESS,
                            details = "Spoken compound instruction: \"$trimmed\" -> ${segments.size} sequential actions",
                            route = "COMPOUND_SEGMENTED",
                        )
                        dispatchOrQueueCommand(
                            originalTranscript = trimmed,
                            goalEnglish = trimmed,
                            workflows = combinedWorkflows,
                        )
                        return
                    }
                }

                // Filter out filler, politeness, and incomplete speech fragments before invoking remote AI
                if (isFillerOrIncompleteUtterance(normalized)) {
                    AzaadLogger.i(AzaadLogger.TAG_ROUTE, "Ignoring filler/incomplete utterance: \"$trimmed\"")
                    if (normalized.contains("thank")) {
                        responsePolicy.speak("You're welcome.")
                    }
                    stateController.update {
                        it.copy(
                            taskState = TaskState.IDLE,
                            statusBanner = null,
                        )
                    }
                    return
                }

                // If an active task is running, queue raw transcript in the one-slot pending queue first.
                if (taskOrchestrator.hasActiveOrPausedTask()) {
                    AzaadLogger.i(AzaadLogger.TAG_ROUTE, "Active task running; queueing raw instruction: \"$trimmed\"")
                    enqueuePendingOrdinaryCommand(trimmed)
                    return
                }
                AzaadLogger.logInstructionRouting(trimmed, "AI_FALLBACK", activePackage, "Invoking OpenAI Responses API")
                activityRepository?.logEvent(
                    sessionId = stateController.state.value.sessionId,
                    appPackage = activePackage,
                    workflowId = "AI_FALLBACK",
                    operation = "INVOKE_AI",
                    outcome = OutcomeType.SUCCESS,
                    details = "Spoken input: \"$trimmed\" -> AI interpretation fallback",
                    route = "AI_FALLBACK",
                )
                invokeAiFallback(trimmed, activePackage)
            }
        }
    }

    private suspend fun dispatchOrQueueCommand(
        originalTranscript: String,
        goalEnglish: String,
        workflows: List<WorkflowInput>,
    ) {
        if (taskOrchestrator.hasActiveOrPausedTask()) {
            enqueuePendingOrdinaryCommand(originalTranscript)
            return
        }
        taskOrchestrator.startWorkflows(goalEnglish, workflows)
    }

    private fun enqueuePendingOrdinaryCommand(transcript: String) {
        when (executionQueue.tryEnqueue(transcript)) {
            ExecutionQueue.EnqueueResult.ACCEPTED -> {
                stateController.update { it.copy(pendingOrdinaryCommand = transcript) }
                responsePolicy.speakPendingCommandQueued()
            }
            ExecutionQueue.EnqueueResult.OCCUPIED -> {
                responsePolicy.speak(
                    "I already have a queued instruction. Please wait for the current task to finish or say cancel.",
                )
            }
        }
    }

    private suspend fun routeProtectedTranscript(
        trimmed: String,
        activePackage: String?,
    ) {
        val parser = protectedCommandParser ?: ProtectedCommandParser()
        val cmd = parser.parse(trimmed)
        AzaadLogger.logInstructionRouting(trimmed, "PROTECTED_LOCAL", activePackage, cmd.type.name)

        if (cmd.type == ProtectedCommandType.SESSION_CONTROL && cmd.sessionControl != null) {
            if (cmd.sessionControl == SessionControlAction.CANCEL_TASK ||
                cmd.sessionControl == SessionControlAction.END_SESSION ||
                cmd.sessionControl == SessionControlAction.PAUSE_SESSION
            ) {
                focusAndScrollController?.stopContinuousScroll()
            }
            onSessionControl(cmd.sessionControl)
            return
        }

        if (cmd.type == ProtectedCommandType.REJECTED) {
            val msg = cmd.rejectReason ?: "Command not supported on this protected screen."
            stateController.update {
                it.copy(
                    taskState = TaskState.FAILED,
                    latestOutcomeType = OutcomeType.FAILED,
                    latestOutcomeMessage = msg,
                )
            }
            responsePolicy.speak("Command not supported on this protected screen.")
            return
        }

        executeFocusCommand(cmd)
    }

    private suspend fun executeFocusCommand(
        cmd: ProtectedCommand,
        fallbackTranscript: String? = null,
        activePackage: String? = null,
    ) {
        val ctrl = focusAndScrollController
        if (ctrl == null) {
            if (fallbackTranscript != null && agentOrchestrator != null) {
                AzaadLogger.logInstructionRouting(fallbackTranscript, "AI_FALLBACK", activePackage, "Focus controller unavailable")
                invokeAiFallback(fallbackTranscript, activePackage)
                return
            }
            responsePolicy.speak(ResponsePolicyEngine.ACTION_UNSUPPORTED)
            return
        }
        val outcome = when (cmd.type) {
            ProtectedCommandType.TYPE_TEXT -> ctrl.typeIntoFocusedField(cmd.exactPayload.orEmpty())
            ProtectedCommandType.CLICK_TARGET -> ctrl.clickNamedTarget(cmd.targetName.orEmpty(), cmd.ordinal)
            ProtectedCommandType.CLICK_FOCUSED -> ctrl.clickAccessibilityFocused()
            ProtectedCommandType.CLICK_LOGICAL_TARGET -> ctrl.clickLogicalTarget()
            ProtectedCommandType.FOCUS_TARGET -> ctrl.focusNamedTarget(cmd.targetName.orEmpty())
            ProtectedCommandType.NEXT_FIELD -> ctrl.moveFocusToField(forward = true)
            ProtectedCommandType.PREVIOUS_FIELD -> ctrl.moveFocusToField(forward = false)
            ProtectedCommandType.CLEAR_FIELD -> ctrl.clearFocusedField()
            ProtectedCommandType.SELECT_ALL -> ctrl.selectAllFocusedField()
            ProtectedCommandType.SCROLL_STEP -> ctrl.scrollSingleStep(cmd.direction ?: ScrollDirection.DOWN)
            ProtectedCommandType.KEEP_SCROLLING -> ctrl.startContinuousScroll(cmd.direction ?: ScrollDirection.DOWN)
            ProtectedCommandType.STOP_SCROLL -> {
                ctrl.stopContinuousScroll()
                FocusActionOutcome.Success("Stopped scrolling.")
            }
            ProtectedCommandType.NAVIGATE_BACK -> ctrl.goBack()
            ProtectedCommandType.NAVIGATE_HOME -> ctrl.goHome()
            ProtectedCommandType.LAUNCH_AZAAD -> ctrl.launchAzaadApp()
            ProtectedCommandType.SEARCH_GOOGLE_APP -> ctrl.searchGoogleApp(cmd.exactPayload.orEmpty())
            ProtectedCommandType.SESSION_CONTROL,
            ProtectedCommandType.REJECTED,
            -> FocusActionOutcome.Failure(
                AzaadFailure(AzaadErrorCode.UNSUPPORTED_ACTION, ResponsePolicyEngine.ACTION_UNSUPPORTED, false, true, false),
            )
        }

        when (outcome) {
            is FocusActionOutcome.Success -> {
                AzaadLogger.i(AzaadLogger.TAG_EXEC, "Focus/Scroll ${cmd.type.name} -> SUCCESS", outcome.message)
                stateController.update {
                    it.copy(
                        taskState = TaskState.COMPLETED,
                        latestOutcomeType = OutcomeType.SUCCESS,
                        latestOutcomeMessage = outcome.message,
                        lastFailure = null,
                    )
                }
                // Routine visual focus/scroll/type execution completes silently.
            }
            is FocusActionOutcome.Ambiguous -> {
                AzaadLogger.w(AzaadLogger.TAG_EXEC, "Focus/Scroll ${cmd.type.name} -> AMBIGUOUS", outcome.prompt)
                stateController.setTaskState(TaskState.WAITING_FOR_CLARIFICATION)
                responsePolicy.speak(outcome.prompt)
            }
            is FocusActionOutcome.Failure -> {
                if (fallbackTranscript != null &&
                    agentOrchestrator != null &&
                    (cmd.type == ProtectedCommandType.CLICK_TARGET || cmd.type == ProtectedCommandType.TYPE_TEXT) &&
                    (outcome.failure.code == AzaadErrorCode.TARGET_NOT_FOUND || outcome.failure.code == AzaadErrorCode.TARGET_DISABLED)
                ) {
                    AzaadLogger.i(
                        AzaadLogger.TAG_ROUTE,
                        "Local ${cmd.type.name} missed (${outcome.failure.code.name}); falling back to AI for \"$fallbackTranscript\"",
                    )
                    invokeAiFallback(fallbackTranscript, activePackage)
                    return
                }
                AzaadLogger.w(AzaadLogger.TAG_EXEC, "Focus/Scroll ${cmd.type.name} -> FAILED (${outcome.failure.code.name})", outcome.failure.message)
                stateController.update {
                    it.copy(
                        taskState = TaskState.FAILED,
                        latestOutcomeType = OutcomeType.FAILED,
                        latestOutcomeMessage = outcome.failure.message,
                        lastFailure = outcome.failure,
                    )
                }
                responsePolicy.speak(outcome.failure.message)
            }
        }
    }

    private suspend fun invokeAiFallback(
        originalTranscript: String,
        activePackage: String?,
    ) {
        stateController.setTaskState(TaskState.INTERPRETING)
        val orchestrator = agentOrchestrator
        if (orchestrator != null && screenIntelligence != null) {
            val ctx = screenIntelligence.getCurrentContext()
            when (
                val result = orchestrator.executeInstruction(
                    instruction = originalTranscript,
                    screenContext = ctx,
                    sessionId = stateController.state.value.sessionId,
                )
            ) {
                is AgentExecutionResult.Completed -> {
                    val answer = result.finalAnswer?.trim()
                    val isQuestion = looksLikeQuestionOrSummary(originalTranscript)
                    val readOnlyTools = setOf("get_screen_snapshot", "read_screen_content")
                    val hasMutatingTool = result.executedTools.any { (call, res) ->
                        call.name !in readOnlyTools &&
                            res.status == com.azaad.app.ai.tools.ToolExecutionStatus.SUCCESS
                    }
                    val summary = answer?.takeIf { it.isNotEmpty() } ?: "Done."
                    val isAiClarificationQuestion = answer != null && answer.endsWith("?")
                    if (isAiClarificationQuestion) {
                        AzaadLogger.i(AzaadLogger.TAG_EXEC, "Response [CLARIFICATION]", answer!!)
                        stateController.update {
                            it.copy(
                                taskState = TaskState.WAITING_FOR_CLARIFICATION,
                                pendingQuestion = answer,
                                latestOutcomeMessage = answer,
                                statusBanner = answer,
                            )
                        }
                        responsePolicy.speak(answer)
                    } else if (!isQuestion && hasMutatingTool) {
                        AzaadLogger.i(AzaadLogger.TAG_EXEC, "Response [SILENT_SUCCESS]", summary)
                        // Routine visual actions executed via mutating tools stay silent
                        stateController.update {
                            it.copy(
                                taskState = TaskState.COMPLETED,
                                latestOutcomeType = OutcomeType.SUCCESS,
                                latestOutcomeMessage = summary,
                                lastFailure = null,
                            )
                        }
                    } else if (!answer.isNullOrEmpty()) {
                        AzaadLogger.i(AzaadLogger.TAG_EXEC, "Response [ANSWER]", answer)
                        stateController.update {
                            it.copy(
                                taskState = TaskState.COMPLETED,
                                latestOutcomeType = OutcomeType.SUCCESS,
                                latestOutcomeMessage = answer,
                                statusBanner = answer,
                                lastFailure = null,
                            )
                        }
                        responsePolicy.speak(answer)
                    } else {
                        AzaadLogger.i(AzaadLogger.TAG_EXEC, "Response [DONE]")
                        stateController.update {
                            it.copy(
                                taskState = TaskState.COMPLETED,
                                latestOutcomeType = OutcomeType.SUCCESS,
                                latestOutcomeMessage = "Done.",
                                lastFailure = null,
                            )
                        }
                    }
                }
                is AgentExecutionResult.Blocked -> {
                    val failure = AzaadFailure(
                        code = AzaadErrorCode.ACTION_REJECTED,
                        message = "Protected screen. AI disabled.",
                        retryAllowed = false,
                        stopTask = true,
                        canResumePendingTask = false,
                    )
                    stateController.update {
                        it.copy(
                            taskState = TaskState.FAILED,
                            latestOutcomeType = OutcomeType.FAILED,
                            latestOutcomeMessage = result.reason,
                            lastFailure = failure,
                        )
                    }
                    responsePolicy.speak(failure.message)
                }
                is AgentExecutionResult.Failed -> {
                    val failure = AzaadFailure(
                        code = AzaadErrorCode.AI_INTERPRETATION_FAILED,
                        message = result.message,
                        retryAllowed = true,
                        stopTask = true,
                        canResumePendingTask = false,
                    )
                    stateController.update {
                        it.copy(
                            taskState = TaskState.FAILED,
                            latestOutcomeType = OutcomeType.FAILED,
                            latestOutcomeMessage = result.message,
                            lastFailure = failure,
                        )
                    }
                    responsePolicy.speak(result.message)
                }
            }
            return
        }

        when (val outcome = aiCommandInterpreter.interpret(originalTranscript, activePackage)) {
            is InterpretationOutcome.Success -> {
                val inputs = outcome.response.workflowRequests.map { req ->
                    WorkflowInput(
                        workflowId = req.workflowId,
                        application = req.application,
                        targetName = req.targetName,
                        literalPayload = req.literalPayload,
                        direction = req.direction,
                        ordinal = req.ordinal,
                    )
                }
                taskOrchestrator.startWorkflows(originalTranscript, inputs)
            }
            is InterpretationOutcome.NeedsClarification -> {
                stateController.setTaskState(TaskState.WAITING_FOR_CLARIFICATION)
                responsePolicy.speak(outcome.prompt)
            }
            is InterpretationOutcome.Failure -> {
                stateController.update {
                    it.copy(
                        taskState = TaskState.FAILED,
                        latestOutcomeType = OutcomeType.FAILED,
                        latestOutcomeMessage = outcome.failure.message,
                        lastFailure = outcome.failure,
                    )
                }
                responsePolicy.speak(outcome.failure.message)
            }
        }
    }

    private fun looksLikeQuestionOrSummary(transcript: String): Boolean {
        val lower = transcript.lowercase().trim()
        return lower.startsWith("what ") ||
            lower.startsWith("who ") ||
            lower.startsWith("why ") ||
            lower.startsWith("how ") ||
            lower.startsWith("where ") ||
            lower.contains("summarize") ||
            lower.contains("explain") ||
            lower.contains("compare") ||
            lower.contains("tell me")
    }

    private fun isFillerOrIncompleteUtterance(norm: String): Boolean {
        val exactFillers = setOf(
            "thank you", "thanks", "thank you so much", "thanks a lot", "many thanks",
            "okay", "ok", "alright", "all right", "cool", "fine", "good", "great", "awesome", "nice",
            "and this", "let me just", "and that", "and then", "and", "or", "so", "but",
            "wait", "hmm", "um", "uh", "ah", "just a second", "just a sec", "hold on", "one second",
            "let's see", "let me see", "yeah", "yep", "nope", "hello", "hi", "hey",
        )
        if (norm in exactFillers) return true

        val cleanWords = norm.split(Regex("[\\s,;:.!?]+")).filter { it.isNotEmpty() }
        if (cleanWords.size <= 2) {
            val actionVerbs = setOf(
                "open", "launch", "start", "search", "find", "click", "tap", "select", "press",
                "type", "enter", "write", "scroll", "swipe", "go", "close", "stop", "pause",
                "resume", "cancel", "clear", "send", "compose", "show", "switch", "turn", "toggle",
                "help", "what", "how", "why", "who", "where",
                "skip", "play", "maximize", "maximise", "minimize", "minimise", "next", "previous",
                "forward", "rewind", "mute", "unmute", "create", "make", "like", "share",
            )
            val firstWord = cleanWords.firstOrNull()?.replace(Regex("[^a-z0-9]"), "").orEmpty()
            if (firstWord !in actionVerbs) {
                return true
            }
        }
        return false
    }
}
