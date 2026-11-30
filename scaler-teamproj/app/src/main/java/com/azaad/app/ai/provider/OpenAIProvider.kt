package com.azaad.app.ai.provider

import com.azaad.app.ai.tools.ToolResult
import com.azaad.app.core.AzaadLogger
import com.azaad.app.data.auth.LocalApiKeyStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class OpenAIProvider(
    private val localApiKeyStorage: LocalApiKeyStorage,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build(),
    private val baseUrl: String = "https://api.openai.com",
    private val json: Json = Json { ignoreUnknownKeys = true },
) : AIProvider {

    override val providerId: String = "openai"
    override val capabilities: ProviderCapabilities = ProviderCapabilities(
        supportsToolCalling = true,
        supportsParallelToolCalls = true,
        supportsStructuredOutput = true,
    )

    private val activeCalls = ConcurrentHashMap<String, okhttp3.Call>()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    override suspend fun generate(request: AIRequest): AIResponse = withContext(Dispatchers.IO) {
        val apiKey = localApiKeyStorage.getOpenAiApiKey()
            ?: throw IllegalStateException("OpenAI API key is missing. Add it in Settings.")

        val messages = buildJsonArray {
            add(
                buildJsonObject {
                    put("role", "system")
                    put("content", request.systemPrompt)
                },
            )
            val userContent = if (request.contextJson != null) {
                buildJsonObject {
                    put("instruction", request.userInstruction)
                    put("context", request.contextJson)
                }.toString()
            } else {
                request.userInstruction
            }
            add(
                buildJsonObject {
                    put("role", "user")
                    put("content", userContent)
                },
            )
        }

        executeChatCompletion(
            requestId = request.requestId,
            apiKey = apiKey,
            messagesJson = messages,
            toolsJson = request.toolsJson,
            model = request.model,
            temperature = request.temperature,
            history = listOf(
                ChatMessage("system", request.systemPrompt),
                ChatMessage("user", request.userInstruction),
            ),
        )
    }

    override suspend fun continueWithToolResults(
        request: ToolContinuationRequest,
    ): AIResponse = withContext(Dispatchers.IO) {
        val apiKey = localApiKeyStorage.getOpenAiApiKey()
            ?: throw IllegalStateException("OpenAI API key is missing.")

        val updatedHistory = request.previousMessages.toMutableList()

        // Append tool execution results in OpenAI native role: "tool" format
        request.toolResults.forEach { (call, result) ->
            val resultContent = buildJsonObject {
                put("status", result.status.name)
                put("verification", result.verificationStatus.name)
                result.resultJson?.let { put("data", it) }
                result.errorMessage?.let { put("error", it) }
            }.toString()

            updatedHistory.add(
                ChatMessage(
                    role = "tool",
                    toolCallId = call.id,
                    content = resultContent,
                ),
            )
        }

        val messagesJson = buildJsonArray {
            updatedHistory.forEach { msg ->
                add(
                    buildJsonObject {
                        put("role", msg.role)
                        msg.content?.let { put("content", it) }
                        msg.toolCallId?.let { put("tool_call_id", it) }
                        if (!msg.toolCalls.isNullOrEmpty()) {
                            put(
                                "tool_calls",
                                buildJsonArray {
                                    msg.toolCalls.forEach { tc ->
                                        add(
                                            buildJsonObject {
                                                put("id", tc.id)
                                                put("type", "function")
                                                put(
                                                    "function",
                                                    buildJsonObject {
                                                        put("name", tc.name)
                                                        put("arguments", tc.argumentsJson.toString())
                                                    },
                                                )
                                            },
                                        )
                                    }
                                },
                            )
                        }
                    },
                )
            }
        }

        executeChatCompletion(
            requestId = request.requestId,
            apiKey = apiKey,
            messagesJson = messagesJson,
            toolsJson = request.toolsJson,
            model = request.model,
            temperature = 0.1,
            history = updatedHistory,
        )
    }

    override fun cancel(requestId: String) {
        activeCalls.remove(requestId)?.cancel()
    }

    private fun executeChatCompletion(
        requestId: String,
        apiKey: String,
        messagesJson: JsonArray,
        toolsJson: JsonArray?,
        model: String,
        temperature: Double,
        history: List<ChatMessage>,
    ): AIResponse {
        val requestPayload = buildJsonObject {
            put("model", model)
            put("messages", messagesJson)
            put("temperature", temperature)
            if (toolsJson != null && toolsJson.isNotEmpty()) {
                put("tools", toolsJson)
                put("tool_choice", "auto")
            }
        }.toString()

        val httpRequest = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/v1/chat/completions")
            .addHeader("Authorization", "Bearer ${apiKey.trim()}")
            .addHeader("Content-Type", "application/json")
            .post(requestPayload.toRequestBody(jsonMediaType))
            .build()

        val call = httpClient.newCall(httpRequest)
        activeCalls[requestId] = call
        val reqStartMs = System.currentTimeMillis()
        AzaadLogger.i(AzaadLogger.TAG_AI, "AI request ($model, tools=${toolsJson?.size ?: 0}) started")

        try {
            call.execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    AzaadLogger.e(AzaadLogger.TAG_AI, "OpenAI API HTTP ${response.code}: $body")
                    throw IOException("OpenAI Chat Completion failed (${response.code})")
                }

                val root = json.parseToJsonElement(body).jsonObject
                val choices = root["choices"]?.jsonArray
                val firstChoice = choices?.firstOrNull()?.jsonObject
                    ?: throw IOException("Empty choices in OpenAI response.")

                val messageObj = firstChoice["message"]?.jsonObject
                    ?: throw IOException("Missing message object in choice.")

                val finishReason = firstChoice["finish_reason"]?.jsonPrimitive?.contentOrNull
                val directAnswer = messageObj["content"]?.jsonPrimitive?.contentOrNull

                val toolCallsList = mutableListOf<ToolCall>()
                val rawToolCalls = messageObj["tool_calls"]?.jsonArray
                if (rawToolCalls != null) {
                    for (item in rawToolCalls) {
                        val tcObj = item.jsonObject
                        val id = tcObj["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val funcObj = tcObj["function"]?.jsonObject ?: continue
                        val name = funcObj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val argsRaw = funcObj["arguments"]?.jsonPrimitive?.contentOrNull ?: "{}"
                        val argsParsed = runCatching { json.parseToJsonElement(argsRaw).jsonObject }.getOrDefault(buildJsonObject {})

                        toolCallsList.add(ToolCall(id = id, name = name, argumentsJson = argsParsed))
                    }
                }

                val currentTurnMessage = ChatMessage(
                    role = "assistant",
                    content = directAnswer,
                    toolCalls = if (toolCallsList.isNotEmpty()) toolCallsList else null,
                )

                val elapsedMs = System.currentTimeMillis() - reqStartMs
                val summary = if (toolCallsList.isNotEmpty()) {
                    "tool_calls=${toolCallsList.joinToString(",") { it.name }}"
                } else {
                    "answer=\"${directAnswer?.take(160).orEmpty()}\""
                }
                AzaadLogger.i(AzaadLogger.TAG_AI, "AI response in ${elapsedMs}ms ($finishReason)", summary)

                return AIResponse(
                    requestId = requestId,
                    directAnswer = directAnswer,
                    toolCalls = toolCallsList,
                    finishReason = finishReason,
                    rawMessages = history + currentTurnMessage,
                )
            }
        } finally {
            activeCalls.remove(requestId)
        }
    }
}
