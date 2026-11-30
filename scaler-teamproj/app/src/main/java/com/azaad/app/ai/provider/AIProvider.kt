package com.azaad.app.ai.provider

/**
 * Provider-independent interface for LLM integrations.
 * Supports native tool calling, multi-turn tool continuation, and cancellation.
 */
interface AIProvider {
    val providerId: String
    val capabilities: ProviderCapabilities

    suspend fun generate(request: AIRequest): AIResponse

    suspend fun continueWithToolResults(request: ToolContinuationRequest): AIResponse

    fun cancel(requestId: String)
}
