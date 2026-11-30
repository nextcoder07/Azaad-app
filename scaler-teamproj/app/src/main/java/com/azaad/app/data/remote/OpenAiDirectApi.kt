package com.azaad.app.data.remote

import android.util.Log
import com.azaad.app.ai.AIInterpretationResponse
import com.azaad.app.ai.TargetApplication
import com.azaad.app.ai.WorkflowId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Direct OpenAI API client using the user-supplied API key stored encrypted on-device.
 * No Supabase Edge Functions or hosted credentials are required in local-only mode.
 */
class OpenAiDirectApi(
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(35, TimeUnit.SECONDS)
        .build(),
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val wavMediaType = "audio/wav".toMediaType()

    suspend fun transcribeAudio(
        apiKey: String,
        wavBytes: ByteArray,
        model: String = STT_MODEL,
    ): Result<TranscribeAudioResponse> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.success(
                TranscribeAudioResponse(
                    success = false,
                    errorCode = "OPENAI_CONFIGURATION_MISSING",
                    message = "Enter your OpenAI API key in Setup or Settings first.",
                ),
            )
        }
        val firstAttempt = executeTranscriptionCall(
            apiKey = apiKey,
            wavBytes = wavBytes,
            model = model,
            usePluralLanguagesField = false,
        )
        firstAttempt.onSuccess { res ->
            if (!res.success &&
                res.errorCode == "STT_FAILED" &&
                res.message?.contains("language", ignoreCase = true) == true
            ) {
                return@withContext executeTranscriptionCall(
                    apiKey = apiKey,
                    wavBytes = wavBytes,
                    model = model,
                    usePluralLanguagesField = true,
                )
            }
        }
        firstAttempt
    }

    private fun executeTranscriptionCall(
        apiKey: String,
        wavBytes: ByteArray,
        model: String,
        usePluralLanguagesField: Boolean,
    ): Result<TranscribeAudioResponse> {
        val bodyBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", "speech.wav", wavBytes.toRequestBody(wavMediaType))
            .addFormDataPart("model", model)
            .addFormDataPart("response_format", "json")

        if (usePluralLanguagesField) {
            bodyBuilder.addFormDataPart("languages[]", "en")
        } else {
            bodyBuilder.addFormDataPart("language", "en")
        }

        val request = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/v1/audio/transcriptions")
            .addHeader("Authorization", "Bearer ${apiKey.trim()}")
            .post(bodyBuilder.build())
            .build()

        return runCatching {
            httpClient.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val apiErr = extractOpenAiErrorMessage(raw)
                    runCatching { Log.e("AzaadOpenAI", "STT HTTP ${response.code}: $apiErr") }
                    val code = if (response.code == 401) "OPENAI_CONFIGURATION_MISSING" else "STT_FAILED"
                    val detail = apiErr?.let { " ($it)" }.orEmpty()
                    return@use TranscribeAudioResponse(
                        success = false,
                        errorCode = code,
                        message = "OpenAI transcription HTTP ${response.code}$detail",
                    )
                }
                val obj = json.parseToJsonElement(raw).jsonObject
                val text = obj["text"]?.jsonPrimitive?.content?.trim().orEmpty()
                if (text.isEmpty()) {
                    TranscribeAudioResponse(
                        success = false,
                        errorCode = "EMPTY_TRANSCRIPT",
                        message = "No speech detected in audio segment.",
                    )
                } else {
                    TranscribeAudioResponse(success = true, transcript = text)
                }
            }
        }.onFailure { err ->
            runCatching { Log.e("AzaadOpenAI", "STT request error: ${err.javaClass.simpleName}: ${err.message}") }
        }
    }

    private fun extractOpenAiErrorMessage(rawBody: String): String? {
        if (rawBody.isBlank()) return null
        return runCatching {
            val root = json.parseToJsonElement(rawBody).jsonObject
            root["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content?.trim()
                ?: root["message"]?.jsonPrimitive?.content?.trim()
        }.getOrNull()
    }

    suspend fun interpretCommand(
        apiKey: String,
        transcript: String,
        activePackage: String?,
        screenGeneration: Long = 0L,
        previousQuery: String? = null,
        lastOperation: String? = null,
        taskObjective: String? = null,
        model: String = TASK_MODEL,
        reasoningEffort: String = REASONING_EFFORT,
    ): Result<AIInterpretationResponse> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("OpenAI API key is not configured."))
        }

        val systemPrompt = com.azaad.app.ai.AzaadAiPromptFramework.buildCompleteSystemPrompt()

        val userPayload = com.azaad.app.ai.AzaadAiPromptFramework.buildContextPayload(
            transcript = transcript,
            activePackage = activePackage,
            screenGeneration = screenGeneration,
            previousQuery = previousQuery,
            lastOperation = lastOperation,
            taskObjective = taskObjective,
        ).toString()

        val requestPayload = buildJsonObject {
            put("model", JsonPrimitive(model))
            put("reasoning", buildJsonObject { put("effort", JsonPrimitive(reasoningEffort)) })
            put(
                "input",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", JsonPrimitive("system"))
                            put("content", JsonPrimitive(systemPrompt))
                        },
                    )
                    add(
                        buildJsonObject {
                            put("role", JsonPrimitive("user"))
                            put("content", JsonPrimitive(userPayload))
                        },
                    )
                },
            )
            put(
                "text",
                buildJsonObject {
                    put(
                        "format",
                        buildJsonObject {
                            put("type", JsonPrimitive("json_schema"))
                            put("name", JsonPrimitive("azaad_command_interpretation"))
                            put("strict", JsonPrimitive(true))
                            put("schema", buildResponseSchema())
                        },
                    )
                },
            )
        }.toString()

        val request = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/v1/responses")
            .addHeader("Authorization", "Bearer ${apiKey.trim()}")
            .addHeader("Content-Type", "application/json")
            .post(requestPayload.toRequestBody(jsonMediaType))
            .build()

        runCatching {
            httpClient.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val apiErr = extractOpenAiErrorMessage(raw)
                    runCatching { Log.e("AzaadOpenAI", "Responses HTTP ${response.code}: $apiErr") }
                    val detail = apiErr?.let { ": $it" }.orEmpty()
                    throw IOException("OpenAI Responses API failed (${response.code}$detail)")
                }
                val root = json.parseToJsonElement(raw).jsonObject
                val outputText = extractOutputText(root)
                    ?: throw IOException("OpenAI Responses API returned empty output.")
                json.decodeFromString(AIInterpretationResponse.serializer(), outputText)
            }
        }
    }

    suspend fun verifyConnection(apiKey: String): Result<Unit> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("OpenAI API key is not set."))
        }
        val request = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/v1/models")
            .addHeader("Authorization", "Bearer ${apiKey.trim()}")
            .get()
            .build()
        runCatching {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("OpenAI verification failed (${response.code})")
                }
            }
        }
    }

    private fun extractOutputText(root: JsonObject): String? {
        val directPrim = root["output_text"] as? JsonPrimitive
        if (directPrim != null && directPrim.isString) {
            val direct = directPrim.content.trim()
            if (direct.isNotEmpty()) return direct
        }
        val outputArr = root["output"] as? JsonArray ?: return null
        for (item in outputArr) {
            val obj = item as? JsonObject ?: continue
            val contentArr = obj["content"] as? JsonArray ?: continue
            for (part in contentArr) {
                val partObj = part as? JsonObject ?: continue
                val textPrim = partObj["text"] as? JsonPrimitive ?: continue
                if (textPrim.isString) {
                    val text = textPrim.content.trim()
                    if (text.isNotEmpty()) return text
                }
            }
        }
        return null
    }

    private fun buildResponseSchema(): JsonObject = buildJsonObject {
        put("type", JsonPrimitive("object"))
        put("additionalProperties", JsonPrimitive(false))
        put(
            "required",
            buildJsonArray {
                add(JsonPrimitive("status"))
                add(JsonPrimitive("workflowRequests"))
                add(JsonPrimitive("clarification"))
            },
        )
        put(
            "properties",
            buildJsonObject {
                put(
                    "status",
                    buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put(
                            "enum",
                            buildJsonArray {
                                add(JsonPrimitive("PARSED"))
                                add(JsonPrimitive("NEEDS_CLARIFICATION"))
                                add(JsonPrimitive("UNSUPPORTED"))
                            },
                        )
                    },
                )
                put(
                    "workflowRequests",
                    buildJsonObject {
                        put("type", JsonPrimitive("array"))
                        put(
                            "items",
                            buildJsonObject {
                                put("type", JsonPrimitive("object"))
                                put("additionalProperties", JsonPrimitive(false))
                                put(
                                    "required",
                                    buildJsonArray {
                                        add(JsonPrimitive("workflowId"))
                                        add(JsonPrimitive("application"))
                                        add(JsonPrimitive("targetName"))
                                        add(JsonPrimitive("literalPayload"))
                                        add(JsonPrimitive("direction"))
                                        add(JsonPrimitive("ordinal"))
                                    },
                                )
                                put(
                                    "properties",
                                    buildJsonObject {
                                        put(
                                            "workflowId",
                                            buildJsonObject {
                                                put("type", JsonPrimitive("string"))
                                                put(
                                                    "enum",
                                                    buildJsonArray {
                                                        WorkflowId.entries.forEach { add(JsonPrimitive(it.name)) }
                                                    },
                                                )
                                            },
                                        )
                                        put(
                                            "application",
                                            buildJsonObject {
                                                put("type", JsonPrimitive("string"))
                                                put(
                                                    "enum",
                                                    buildJsonArray {
                                                        TargetApplication.entries.forEach { add(JsonPrimitive(it.name)) }
                                                    },
                                                )
                                            },
                                        )
                                        put(
                                            "targetName",
                                            buildJsonObject {
                                                put(
                                                    "type",
                                                    buildJsonArray {
                                                        add(JsonPrimitive("string"))
                                                        add(JsonPrimitive("null"))
                                                    },
                                                )
                                            },
                                        )
                                        put(
                                            "literalPayload",
                                            buildJsonObject {
                                                put(
                                                    "type",
                                                    buildJsonArray {
                                                        add(JsonPrimitive("string"))
                                                        add(JsonPrimitive("null"))
                                                    },
                                                )
                                            },
                                        )
                                        put(
                                            "direction",
                                            buildJsonObject {
                                                put(
                                                    "anyOf",
                                                    buildJsonArray {
                                                        add(
                                                            buildJsonObject {
                                                                put("type", JsonPrimitive("string"))
                                                                put(
                                                                    "enum",
                                                                    buildJsonArray {
                                                                        add(JsonPrimitive("UP"))
                                                                        add(JsonPrimitive("DOWN"))
                                                                        add(JsonPrimitive("LEFT"))
                                                                        add(JsonPrimitive("RIGHT"))
                                                                    },
                                                                )
                                                            },
                                                        )
                                                        add(buildJsonObject { put("type", JsonPrimitive("null")) })
                                                    },
                                                )
                                            },
                                        )
                                        put(
                                            "ordinal",
                                            buildJsonObject {
                                                put(
                                                    "type",
                                                    buildJsonArray {
                                                        add(JsonPrimitive("integer"))
                                                        add(JsonPrimitive("null"))
                                                    },
                                                )
                                            },
                                        )
                                    },
                                )
                            },
                        )
                    },
                )
                put(
                    "clarification",
                    buildJsonObject {
                        put(
                            "type",
                            buildJsonArray {
                                add(JsonPrimitive("string"))
                                add(JsonPrimitive("null"))
                            },
                        )
                    },
                )
            },
        )
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.openai.com"
        const val STT_MODEL = "gpt-transcribe"
        const val TASK_MODEL = "gpt-6.2-sol"
        const val REASONING_EFFORT = "low"
    }
}
