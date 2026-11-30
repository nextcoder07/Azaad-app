package com.azaad.app.ai.tools

import com.azaad.app.core.AzaadLogger
import com.azaad.app.security.SecurityMode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap

/**
 * Authoritative registry of Agent Tools.
 * Only tools registered here can be proposed by or executed for the AI.
 */
class AgentToolRegistry(
    tools: List<AgentTool> = emptyList(),
) {
    private val toolMap = ConcurrentHashMap<String, AgentTool>()

    init {
        tools.forEach { register(it) }
    }

    fun register(tool: AgentTool) {
        toolMap[tool.name] = tool
    }

    fun find(name: String): AgentTool? = toolMap[name]

    fun getAll(): List<AgentTool> = toolMap.values.toList()

    /**
     * Serializes all permitted tools into OpenAI provider-native format:
     * [{"type": "function", "function": {"name": "...", "description": "...", "parameters": {...}}}]
     */
    fun toOpenAiToolsJson(securityMode: SecurityMode = SecurityMode.STANDARD): JsonArray =
        buildJsonArray {
            toolMap.values.forEach { tool ->
                if (isToolAllowedInSecurityMode(tool, securityMode)) {
                    add(
                        buildJsonObject {
                            put("type", "function")
                            put(
                                "function",
                                buildJsonObject {
                                    put("name", tool.schema.name)
                                    put("description", tool.schema.description)
                                    put("parameters", tool.schema.parametersJson)
                                },
                            )
                        },
                    )
                }
            }
        }

    private fun isToolAllowedInSecurityMode(tool: AgentTool, mode: SecurityMode): Boolean {
        if (mode.blocksExternalAi) {
            return false
        }
        return true
    }
}

/**
 * Validates model-supplied arguments, checks security boundaries and screen generation,
 * dispatches execution to authorized Kotlin engines, and returns verified ToolResult.
 */
class AgentToolDispatcher(
    private val registry: AgentToolRegistry,
    val executionLedger: com.azaad.app.execution.ExecutionLedger = com.azaad.app.execution.ExecutionLedger(),
) {
    private val readOnlyTools = setOf("get_screen_snapshot", "read_screen_content")

    suspend fun dispatch(
        toolName: String,
        arguments: JsonObject,
        context: ToolExecutionContext,
        taskId: String = context.sessionId ?: "local",
        toolCallId: String? = null,
    ): ToolResult {
        val startedAt = System.currentTimeMillis()
        val idempotencyKey = "$taskId:${context.currentGeneration}:$toolName:$arguments"
        if (context.securityMode.blocksExternalAi) {
            executionLedger.record(
                com.azaad.app.execution.ExecutionLedgerEntry(
                    taskId = taskId,
                    toolCallId = toolCallId,
                    toolName = toolName,
                    argumentsSummary = arguments.toString().take(160),
                    idempotencyKey = idempotencyKey,
                    state = com.azaad.app.execution.LedgerOperationState.BLOCKED,
                    startedAtMs = startedAt,
                    completedAtMs = System.currentTimeMillis(),
                    errorMessage = "Tool execution blocked on protected screen.",
                ),
            )
            return ToolResult(
                toolName = toolName,
                executionId = "err-${System.currentTimeMillis()}",
                status = ToolExecutionStatus.BLOCKED,
                verificationStatus = ToolVerificationStatus.NOT_APPLICABLE,
                errorMessage = "Tool execution blocked on protected screen.",
                startedAtMs = startedAt,
                completedAtMs = System.currentTimeMillis(),
                retrySafe = false,
            )
        }
        val tool = registry.find(toolName)

        if (tool == null) {
            AzaadLogger.w(AzaadLogger.TAG_EXEC, "Agent proposed unregistered tool: $toolName")
            executionLedger.record(
                com.azaad.app.execution.ExecutionLedgerEntry(
                    taskId = taskId,
                    toolCallId = toolCallId,
                    toolName = toolName,
                    argumentsSummary = arguments.toString().take(160),
                    idempotencyKey = idempotencyKey,
                    state = com.azaad.app.execution.LedgerOperationState.BLOCKED,
                    startedAtMs = startedAt,
                    completedAtMs = System.currentTimeMillis(),
                    errorMessage = "Unrecognized or unregistered tool: $toolName",
                ),
            )
            return ToolResult(
                toolName = toolName,
                executionId = "err-${System.currentTimeMillis()}",
                status = ToolExecutionStatus.BLOCKED,
                verificationStatus = ToolVerificationStatus.NOT_APPLICABLE,
                errorMessage = "Unrecognized or unregistered tool: $toolName",
                startedAtMs = startedAt,
                completedAtMs = System.currentTimeMillis(),
                retrySafe = false,
            )
        }

        if (toolName !in readOnlyTools) {
            val dup = executionLedger.findDuplicateVerified(idempotencyKey)
            if (dup != null) {
                AzaadLogger.w(AzaadLogger.TAG_EXEC, "Blocked duplicate verified $toolName on generation ${context.currentGeneration}")
                return ToolResult(
                    toolName = toolName,
                    executionId = "dup-${System.currentTimeMillis()}",
                    status = ToolExecutionStatus.BLOCKED,
                    verificationStatus = ToolVerificationStatus.VERIFIED,
                    errorMessage = "Operation already executed and verified on this screen state.",
                    startedAtMs = startedAt,
                    completedAtMs = System.currentTimeMillis(),
                    retrySafe = false,
                )
            }
        }

        val entry = com.azaad.app.execution.ExecutionLedgerEntry(
            taskId = taskId,
            toolCallId = toolCallId,
            toolName = toolName,
            argumentsSummary = arguments.toString().take(160),
            idempotencyKey = idempotencyKey,
            state = com.azaad.app.execution.LedgerOperationState.EXECUTING,
            startedAtMs = startedAt,
        )
        executionLedger.record(entry)

        AzaadLogger.i(AzaadLogger.TAG_EXEC, "Executing tool: $toolName")
        return try {
            val result = if (toolName in readOnlyTools) {
                tool.execute(arguments, context)
            } else {
                com.azaad.app.execution.UiMutationSerializer.withUiLock {
                    tool.execute(arguments, context)
                }
            }
            val finalState = when (result.status) {
                ToolExecutionStatus.SUCCESS ->
                    if (result.verificationStatus == ToolVerificationStatus.VERIFIED) {
                        com.azaad.app.execution.LedgerOperationState.VERIFIED
                    } else {
                        com.azaad.app.execution.LedgerOperationState.EXECUTING
                    }
                ToolExecutionStatus.UNCERTAIN,
                ToolExecutionStatus.TIMEOUT,
                -> com.azaad.app.execution.LedgerOperationState.UNCERTAIN
                ToolExecutionStatus.BLOCKED,
                ToolExecutionStatus.NEEDS_USER,
                -> com.azaad.app.execution.LedgerOperationState.BLOCKED
                ToolExecutionStatus.CANCELLED -> com.azaad.app.execution.LedgerOperationState.CANCELLED
                ToolExecutionStatus.FAILED -> com.azaad.app.execution.LedgerOperationState.FAILED
                else -> com.azaad.app.execution.LedgerOperationState.FAILED
            }
            executionLedger.record(
                entry.copy(
                    state = finalState,
                    completedAtMs = System.currentTimeMillis(),
                    verificationNote = result.verificationStatus.name,
                    errorMessage = result.errorMessage,
                ),
            )
            AzaadLogger.i(
                AzaadLogger.TAG_EXEC,
                "Tool $toolName completed with status: ${result.status} in ${result.durationMs}ms",
            )
            result
        } catch (e: Exception) {
            executionLedger.record(
                entry.copy(
                    state = com.azaad.app.execution.LedgerOperationState.FAILED,
                    completedAtMs = System.currentTimeMillis(),
                    errorMessage = e.message,
                ),
            )
            AzaadLogger.e(AzaadLogger.TAG_EXEC, "Tool execution threw exception: ${e.message}", throwable = e)
            ToolResult(
                toolName = toolName,
                executionId = "err-${System.currentTimeMillis()}",
                status = ToolExecutionStatus.FAILED,
                verificationStatus = ToolVerificationStatus.UNVERIFIED,
                errorMessage = "Execution failed: ${e.message ?: "Unknown error"}",
                startedAtMs = startedAt,
                completedAtMs = System.currentTimeMillis(),
                retrySafe = true,
            )
        }
    }
}
