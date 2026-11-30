package com.azaad.app.ai.provider

import com.azaad.app.ai.tools.ToolResult
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

data class ProviderCapabilities(
    val supportsToolCalling: Boolean = true,
    val supportsParallelToolCalls: Boolean = true,
    val supportsStructuredOutput: Boolean = true,
    val supportsStreaming: Boolean = false,
    val supportsVision: Boolean = false,
    val supportsCancellation: Boolean = true,
)

data class ToolCall(
    val id: String,
    val name: String,
    val argumentsJson: JsonObject,
)

data class ChatMessage(
    val role: String, // system, user, assistant, tool
    val content: String? = null,
    val toolCallId: String? = null,
    val toolCalls: List<ToolCall>? = null,
)

data class AIRequest(
    val requestId: String,
    val systemPrompt: String,
    val userInstruction: String,
    val contextJson: JsonObject? = null,
    val toolsJson: JsonArray? = null,
    val model: String = "gpt-4o-mini",
    val temperature: Double = 0.1,
    val maxTokens: Int = 1000,
)

data class AIResponse(
    val requestId: String,
    val directAnswer: String? = null,
    val toolCalls: List<ToolCall> = emptyList(),
    val finishReason: String? = null,
    val rawMessages: List<ChatMessage> = emptyList(),
)

data class ToolContinuationRequest(
    val requestId: String,
    val previousMessages: List<ChatMessage>,
    val toolResults: List<Pair<ToolCall, ToolResult>>,
    val toolsJson: JsonArray? = null,
    val model: String = "gpt-4o-mini",
)
