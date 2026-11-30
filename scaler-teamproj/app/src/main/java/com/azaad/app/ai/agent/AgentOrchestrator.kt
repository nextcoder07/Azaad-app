package com.azaad.app.ai.agent

import com.azaad.app.accessibility.FocusAndScrollController
import com.azaad.app.accessibility.SnapshotManager
import com.azaad.app.ai.AgentProfile
import com.azaad.app.ai.AzaadAiPromptFramework
import com.azaad.app.ai.PromptAssembler
import com.azaad.app.ai.provider.AIProvider
import com.azaad.app.ai.provider.AIRequest
import com.azaad.app.ai.provider.ToolCall
import com.azaad.app.ai.provider.ToolContinuationRequest
import com.azaad.app.ai.tools.AgentToolDispatcher
import com.azaad.app.ai.tools.AgentToolRegistry
import com.azaad.app.ai.tools.ToolExecutionContext
import com.azaad.app.ai.tools.ToolExecutionStatus
import com.azaad.app.ai.tools.ToolResult
import com.azaad.app.ai.tools.ToolVerificationStatus
import com.azaad.app.context.ContextEngine
import com.azaad.app.core.AzaadLogger
import com.azaad.app.runtime.CurrentScreenContext
import com.azaad.app.runtime.ScreenIntelligenceEngine
import com.azaad.app.security.SecurityClassifier
import com.azaad.app.security.SecurityMode
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID

sealed class AgentExecutionResult {
    data class Completed(
        val finalAnswer: String?,
        val executedTools: List<Pair<ToolCall, ToolResult>>,
        val totalTurns: Int,
    ) : AgentExecutionResult()

    data class Blocked(
        val reason: String,
        val securityMode: SecurityMode,
    ) : AgentExecutionResult()

    data class Failed(
        val message: String,
        val executedTools: List<Pair<ToolCall, ToolResult>>,
    ) : AgentExecutionResult()
}

/**
 * The Central Agent Orchestrator:
 * Executes the iterative, tool-calling agent loop.
 *
 * Algorithm:
 * UNDERSTAND -> CONTEXTUALIZE -> REASON -> PROPOSE TOOLS ->
 * VALIDATE (Kotlin) -> EXECUTE (Android) -> VERIFY (Postcondition) ->
 * AI CONTINUATION -> EVALUATE -> RESPOND.
 *
 * Non-negotiables:
 * 1. Uses provider-native tool calling.
 * 2. Kotlin owns the real execution state.
 */
class AgentOrchestrator(
    private val aiProvider: AIProvider,
    private val toolRegistry: AgentToolRegistry,
    private val toolDispatcher: AgentToolDispatcher,
    private val screenIntelligence: ScreenIntelligenceEngine,
    private val maxTurnsPerTask: Int = 5,
    private val snapshotManager: SnapshotManager? = null,
    private val contextEngine: ContextEngine? = null,
    private val promptAssembler: PromptAssembler? = null,
    private val focusAndScrollController: FocusAndScrollController? = null,
) {
    @Volatile
    private var activeTaskId: String? = null

    fun cancelActive() {
        activeTaskId?.let { aiProvider.cancel(it) }
        activeTaskId = null
    }

    suspend fun executeInstruction(
        instruction: String,
        screenContext: CurrentScreenContext,
        sessionId: String? = null,
        onToolExecuted: ((ToolCall, ToolResult) -> Unit)? = null,
    ): AgentExecutionResult {
        val taskId = "task-${UUID.randomUUID().toString().take(8)}"
        activeTaskId = taskId
        AzaadLogger.i(AzaadLogger.TAG_EXEC, "AgentOrchestrator starting task $taskId: \"$instruction\"")

        var snapshot = snapshotManager?.getCurrentOrBuild()
        var classification = SecurityClassifier.classifyScreen(
            packageName = snapshot?.packageName ?: screenContext.packageName,
            snapshot = snapshot,
        )
        contextEngine?.onSecurityOrPackageTransition(classification.packageName, classification)
        if (!SecurityClassifier.isExternalAiAllowed(classification.securityMode)) {
            AzaadLogger.w(
                AzaadLogger.TAG_AI,
                "External AI blocked by security policy: ${classification.securityMode} (${classification.reason})",
            )
            activeTaskId = null
            return AgentExecutionResult.Blocked(
                reason = classification.reason ?: "Screen contains protected content.",
                securityMode = classification.securityMode,
            )
        }

        contextEngine?.beginTask(instruction, classification)

        val toolsJson = toolRegistry.toOpenAiToolsJson(classification.securityMode)
        val initialContext = AzaadAiPromptFramework.buildContextPayload(
            transcript = instruction,
            activePackage = classification.packageName,
            screenGeneration = snapshot?.screenGeneration ?: screenContext.generation,
            previousQuery = contextEngine?.lastSearchQuery,
            taskObjective = instruction,
        )

        val contextJsonString = contextEngine?.buildAgentContextJson(
            latestTranscript = instruction,
            activePackage = classification.packageName,
            securityContext = classification,
            snapshot = snapshot,
            logicalTarget = focusAndScrollController?.lastLogicalTarget,
        ) ?: initialContext.toString()

        val parsedContextJson = runCatching {
            Json.parseToJsonElement(contextJsonString) as? JsonObject
        }.getOrNull() ?: initialContext

        val systemPrompt = promptAssembler?.assemble(
            profile = AgentProfile.GENERAL_ORCHESTRATION,
            securityContext = classification,
            contextJson = contextJsonString,
        )?.systemPrompt ?: AzaadAiPromptFramework.buildCompleteSystemPrompt()

        val initialRequest = AIRequest(
            requestId = taskId,
            systemPrompt = systemPrompt,
            userInstruction = instruction,
            contextJson = parsedContextJson,
            toolsJson = toolsJson,
        )

        val executedToolsHistory = mutableListOf<Pair<ToolCall, ToolResult>>()
        val repeatedCallCounts = mutableMapOf<String, Int>()
        var currentTurns = 0

        try {
            var currentResponse = aiProvider.generate(initialRequest)
            currentTurns++

            while (currentTurns <= maxTurnsPerTask) {
                if (currentResponse.toolCalls.isEmpty()) {
                    contextEngine?.recordCompletedTurn(
                        userText = instruction,
                        outcomeSummary = currentResponse.directAnswer ?: "Action completed.",
                        securityContext = classification,
                    )
                    AzaadLogger.i(
                        AzaadLogger.TAG_EXEC,
                        "AgentOrchestrator completed task $taskId in $currentTurns turns (${executedToolsHistory.size} tools).",
                        currentResponse.directAnswer ?: "No spoken/text answer",
                    )
                    activeTaskId = null
                    return AgentExecutionResult.Completed(
                        finalAnswer = currentResponse.directAnswer,
                        executedTools = executedToolsHistory,
                        totalTurns = currentTurns,
                    )
                }

                // Refresh security before dispatching any tool calls
                snapshot = snapshotManager?.refreshSnapshot() ?: snapshot
                val latestScreen = screenIntelligence.getCurrentContext()
                classification = SecurityClassifier.classifyScreen(
                    packageName = snapshot?.packageName ?: latestScreen.packageName,
                    snapshot = snapshot,
                )
                contextEngine?.onSecurityOrPackageTransition(classification.packageName, classification)
                if (!SecurityClassifier.isExternalAiAllowed(classification.securityMode)) {
                    activeTaskId = null
                    return AgentExecutionResult.Blocked(
                        reason = classification.reason ?: "Entered protected screen; AI stopped.",
                        securityMode = classification.securityMode,
                    )
                }

                val currentTurnResults = mutableListOf<Pair<ToolCall, ToolResult>>()
                for (toolCall in currentResponse.toolCalls) {
                    val sig = "${toolCall.name}:${toolCall.argumentsJson}"
                    val count = (repeatedCallCounts[sig] ?: 0) + 1
                    repeatedCallCounts[sig] = count
                    if (count > MAX_IDENTICAL_REPEATS) {
                        activeTaskId = null
                        return AgentExecutionResult.Failed(
                            message = "Stopped repeated ${toolCall.name} loop.",
                            executedTools = executedToolsHistory,
                        )
                    }

                    val execContext = ToolExecutionContext(
                        sessionId = sessionId,
                        currentGeneration = snapshot?.screenGeneration ?: latestScreen.generation,
                        activePackage = classification.packageName,
                        securityMode = classification.securityMode,
                    )

                    val result = toolDispatcher.dispatch(
                        toolName = toolCall.name,
                        arguments = toolCall.argumentsJson,
                        context = execContext,
                        taskId = taskId,
                        toolCallId = toolCall.id,
                    )
                    AzaadLogger.i(
                        AzaadLogger.TAG_EXEC,
                        "Agent tool ${toolCall.name} -> ${result.status.name} (${result.verificationStatus.name})",
                        result.errorMessage ?: result.resultJson?.toString()?.take(240),
                    )
                    contextEngine?.recordOperation(
                        toolName = toolCall.name,
                        summary = result.errorMessage ?: "Tool ${toolCall.name} ${result.status.name}",
                        verified = result.status == ToolExecutionStatus.SUCCESS,
                        securityContext = classification,
                    )
                    currentTurnResults.add(toolCall to result)
                    executedToolsHistory.add(toolCall to result)
                    onToolExecuted?.invoke(toolCall, result)

                    // If a tool mutates the screen, refresh the snapshot so subsequent tools in the same turn have fresh layout
                    val isMutating = toolCall.name in setOf("scroll_screen", "find_and_tap", "tap_element", "type_text", "press_back", "press_home")
                    val uiChanged = result.resultJson?.get("ui_changed")?.jsonPrimitive?.booleanOrNull == true
                    if (isMutating || uiChanged) {
                        snapshot = snapshotManager?.refreshSnapshot() ?: snapshot
                        screenIntelligence.onScreenObserved(snapshot?.packageName, snapshot)
                    }
                }

                // Fast-complete single-step visual actions: if verified mutating tool succeeded,
                // don't waste 1.5s on an unneeded LLM text-generation turn that will be discarded anyway.
                val isQuestion = looksLikeQuestionOrSummary(instruction)
                val hasVerifiedMutatingTool = currentTurnResults.any { (call, res) ->
                    call.name in setOf("find_and_tap", "tap_element", "type_text", "press_back", "press_home") &&
                        res.status == ToolExecutionStatus.SUCCESS &&
                        res.verificationStatus == ToolVerificationStatus.VERIFIED
                }
                if (hasVerifiedMutatingTool && !isQuestion) {
                    contextEngine?.recordCompletedTurn(
                        userText = instruction,
                        outcomeSummary = "Action completed.",
                        securityContext = classification,
                    )
                    AzaadLogger.i(
                        AzaadLogger.TAG_EXEC,
                        "Fast-completing task $taskId after verified mutating tool: ${currentTurnResults.first().first.name}",
                    )
                    activeTaskId = null
                    return AgentExecutionResult.Completed(
                        finalAnswer = null,
                        executedTools = executedToolsHistory,
                        totalTurns = currentTurns,
                    )
                }

                // Re-verify security before transmitting tool outputs back to AI
                screenIntelligence.refreshFromSnapshot()
                snapshot = snapshotManager?.refreshSnapshot() ?: snapshot
                val afterScreen = screenIntelligence.getCurrentContext()
                classification = SecurityClassifier.classifyScreen(
                    packageName = snapshot?.packageName ?: afterScreen.packageName,
                    snapshot = snapshot,
                )
                if (!SecurityClassifier.isExternalAiAllowed(classification.securityMode)) {
                    contextEngine?.onSecurityOrPackageTransition(classification.packageName, classification)
                    activeTaskId = null
                    return AgentExecutionResult.Blocked(
                        reason = classification.reason ?: "Entered protected screen; AI continuation blocked.",
                        securityMode = classification.securityMode,
                    )
                }

                val continuation = ToolContinuationRequest(
                    requestId = taskId,
                    previousMessages = currentResponse.rawMessages,
                    toolResults = currentTurnResults,
                    toolsJson = toolRegistry.toOpenAiToolsJson(classification.securityMode),
                )

                currentResponse = aiProvider.continueWithToolResults(continuation)
                currentTurns++
            }

            activeTaskId = null
            return AgentExecutionResult.Completed(
                finalAnswer = currentResponse.directAnswer,
                executedTools = executedToolsHistory,
                totalTurns = currentTurns,
            )
        } catch (c: CancellationException) {
            aiProvider.cancel(taskId)
            activeTaskId = null
            AzaadLogger.i(AzaadLogger.TAG_EXEC, "Agent task $taskId was cancelled.")
            throw c
        } catch (e: Exception) {
            activeTaskId = null
            AzaadLogger.e(AzaadLogger.TAG_EXEC, "Agent task $taskId failed: ${e.message}", throwable = e)
            return AgentExecutionResult.Failed(
                message = e.message ?: "Task execution encountered an unexpected error.",
                executedTools = executedToolsHistory,
            )
        }
    }

    private fun looksLikeQuestionOrSummary(transcript: String): Boolean {
        val lower = transcript.lowercase().trim()
        return lower.startsWith("what ") ||
            lower.startsWith("who ") ||
            lower.startsWith("why ") ||
            lower.startsWith("how ") ||
            lower.startsWith("where ") ||
            lower.startsWith("when ") ||
            lower.contains("summarize") ||
            lower.contains("explain") ||
            lower.contains("compare") ||
            lower.contains("tell me") ||
            lower.endsWith("?")
    }

    companion object {
        private const val MAX_IDENTICAL_REPEATS = 2
    }
}
