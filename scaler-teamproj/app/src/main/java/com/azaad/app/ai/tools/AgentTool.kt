package com.azaad.app.ai.tools

import kotlinx.serialization.json.JsonObject

/**
 * Common interface for all Azaad Agent Tools.
 * The model proposes tool calls; Kotlin enforces schemas, permissions,
 * executes on real Android APIs, and verifies outcomes.
 */
interface AgentTool {
    val name: String
    val description: String
    val schema: ToolSchema
    val securityLevel: ToolSecurityLevel

    suspend fun execute(
        arguments: JsonObject,
        context: ToolExecutionContext,
    ): ToolResult
}
