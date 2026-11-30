package com.azaad.app.data.remote

import com.azaad.app.ai.AIInterpretationResponse
import com.azaad.app.ai.InterpretCommandRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

@Serializable
data class TranscribeAudioResponse(
    val success: Boolean = false,
    val transcript: String? = null,
    val errorCode: String? = null,
    val message: String? = null,
)

@Serializable
data class HealthCheckResponse(
    val supabase: String = "UNAVAILABLE",
    val sttConfiguration: String = "UNAVAILABLE",
    val aiConfiguration: String = "UNAVAILABLE",
)

class SupabaseFunctionsApi(
    private val client: SupabaseClient,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val wavMediaType = "audio/wav".toMediaType()

    suspend fun transcribeAudio(
        accessToken: String,
        wavBytes: ByteArray,
    ): Result<TranscribeAudioResponse> = withContext(Dispatchers.IO) {
        if (!client.config.isConfigured) {
            return@withContext Result.failure(IllegalStateException("Supabase not configured"))
        }
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                "file",
                "speech.wav",
                wavBytes.toRequestBody(wavMediaType),
            )
            .build()
        val request = client.newRequestBuilder("/functions/v1/transcribe-audio", accessToken)
            .post(body)
            .build()
        runCatching {
            client.httpClient.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (raw.isBlank()) {
                    throw IOException("Empty response from transcribe-audio (${response.code})")
                }
                val parsed = json.decodeFromString(TranscribeAudioResponse.serializer(), raw)
                if (!response.isSuccessful && parsed.success) {
                    throw IOException("transcribe-audio returned ${response.code}")
                }
                parsed
            }
        }
    }

    suspend fun interpretCommand(
        accessToken: String,
        payload: InterpretCommandRequest,
    ): Result<AIInterpretationResponse> = withContext(Dispatchers.IO) {
        if (!client.config.isConfigured) {
            return@withContext Result.failure(IllegalStateException("Supabase not configured"))
        }
        val requestBody = json.encodeToString(InterpretCommandRequest.serializer(), payload)
            .toRequestBody(jsonMediaType)
        val request = client.newRequestBuilder("/functions/v1/interpret-command", accessToken)
            .post(requestBody)
            .build()
        runCatching {
            client.httpClient.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IOException("interpret-command failed (${response.code})")
                }
                json.decodeFromString(AIInterpretationResponse.serializer(), raw)
            }
        }
    }

    suspend fun healthCheck(accessToken: String): Result<HealthCheckResponse> =
        withContext(Dispatchers.IO) {
            if (!client.config.isConfigured) {
                return@withContext Result.failure(IllegalStateException("Supabase not configured"))
            }
            val request = client.newRequestBuilder("/functions/v1/health-check", accessToken)
                .get()
                .build()
            runCatching {
                client.httpClient.newCall(request).execute().use { response ->
                    val raw = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throw IOException("health-check failed (${response.code})")
                    }
                    json.decodeFromString(HealthCheckResponse.serializer(), raw)
                }
            }
        }
}
