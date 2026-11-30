package com.azaad.app.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

@Serializable
data class UserPreferencesDto(
    @SerialName("user_id") val userId: String,
    @SerialName("input_language") val inputLanguage: String = "en",
    @SerialName("response_language") val responseLanguage: String = "en",
    val theme: String = "system",
    @SerialName("tts_speed") val ttsSpeed: Float = 1.0f,
    @SerialName("silence_threshold_ms") val silenceThresholdMs: Int = 3500,
    @SerialName("spoken_feedback") val spokenFeedback: Boolean = true,
    @SerialName("chrome_enabled") val chromeEnabled: Boolean = true,
    @SerialName("settings_enabled") val settingsEnabled: Boolean = true,
    @SerialName("files_enabled") val filesEnabled: Boolean = true,
    @SerialName("whatsapp_enabled") val whatsappEnabled: Boolean = true,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class TaskSessionInsertDto(
    @SerialName("user_id") val userId: String,
    @SerialName("app_package") val appPackage: String? = null,
    val status: String,
)

@Serializable
data class TaskSessionPatchDto(
    val status: String,
    @SerialName("final_outcome") val finalOutcome: String? = null,
    @SerialName("ended_at") val endedAt: String? = null,
    @SerialName("app_package") val appPackage: String? = null,
)

@Serializable
data class TaskSessionDto(
    val id: String,
    @SerialName("user_id") val userId: String,
    @SerialName("app_package") val appPackage: String? = null,
    val status: String,
    @SerialName("final_outcome") val finalOutcome: String? = null,
    @SerialName("started_at") val startedAt: String,
    @SerialName("ended_at") val endedAt: String? = null,
)

@Serializable
data class TaskEventInsertDto(
    @SerialName("user_id") val userId: String,
    @SerialName("session_id") val sessionId: String? = null,
    @SerialName("app_package") val appPackage: String? = null,
    @SerialName("workflow_id") val workflowId: String? = null,
    val operation: String,
    val outcome: String,
    @SerialName("error_code") val errorCode: String? = null,
)

@Serializable
data class TaskEventDto(
    val id: String,
    @SerialName("user_id") val userId: String,
    @SerialName("session_id") val sessionId: String? = null,
    @SerialName("app_package") val appPackage: String? = null,
    @SerialName("workflow_id") val workflowId: String? = null,
    val operation: String,
    val outcome: String,
    @SerialName("error_code") val errorCode: String? = null,
    @SerialName("created_at") val createdAt: String,
)

class SupabaseRestApi(
    private val client: SupabaseClient,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun getUserPreferences(accessToken: String, userId: String): Result<UserPreferencesDto?> =
        withContext(Dispatchers.IO) {
            if (!client.config.isConfigured) {
                return@withContext Result.failure(IllegalStateException("Supabase not configured"))
            }
            val request = client.newRequestBuilder(
                "/rest/v1/user_preferences?user_id=eq.$userId&select=*",
                accessToken,
            ).get().build()
            runCatching {
                client.httpClient.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) throw IOException("Failed to fetch preferences (${response.code})")
                    val list = json.decodeFromString(ListSerializer(UserPreferencesDto.serializer()), body)
                    list.firstOrNull()
                }
            }
        }

    suspend fun upsertUserPreferences(accessToken: String, prefs: UserPreferencesDto): Result<UserPreferencesDto> =
        withContext(Dispatchers.IO) {
            if (!client.config.isConfigured) {
                return@withContext Result.failure(IllegalStateException("Supabase not configured"))
            }
            val payload = json.encodeToString(UserPreferencesDto.serializer(), prefs)
            val request = client.newRequestBuilder("/rest/v1/user_preferences?on_conflict=user_id", accessToken)
                .addHeader("Prefer", "resolution=merge-duplicates,return=representation")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            runCatching {
                client.httpClient.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) throw IOException("Failed to sync preferences (${response.code})")
                    json.decodeFromString(ListSerializer(UserPreferencesDto.serializer()), body).first()
                }
            }
        }

    suspend fun createTaskSession(
        accessToken: String,
        insert: TaskSessionInsertDto,
    ): Result<TaskSessionDto> = withContext(Dispatchers.IO) {
        if (!client.config.isConfigured) {
            return@withContext Result.failure(IllegalStateException("Supabase not configured"))
        }
        val payload = json.encodeToString(TaskSessionInsertDto.serializer(), insert)
        val request = client.newRequestBuilder("/rest/v1/task_sessions", accessToken)
            .addHeader("Prefer", "return=representation")
            .post(payload.toRequestBody(jsonMediaType))
            .build()
        runCatching {
            client.httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) throw IOException("Create session failed (${response.code})")
                json.decodeFromString(ListSerializer(TaskSessionDto.serializer()), body).first()
            }
        }
    }

    suspend fun updateTaskSession(
        accessToken: String,
        sessionId: String,
        patch: TaskSessionPatchDto,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!client.config.isConfigured) {
            return@withContext Result.failure(IllegalStateException("Supabase not configured"))
        }
        val payload = json.encodeToString(TaskSessionPatchDto.serializer(), patch)
        val request = client.newRequestBuilder("/rest/v1/task_sessions?id=eq.$sessionId", accessToken)
            .patch(payload.toRequestBody(jsonMediaType))
            .build()
        runCatching {
            client.httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Update session failed (${response.code})")
            }
        }
    }

    suspend fun getUnfinishedSessions(accessToken: String, userId: String): Result<List<TaskSessionDto>> =
        withContext(Dispatchers.IO) {
            if (!client.config.isConfigured) {
                return@withContext Result.failure(IllegalStateException("Supabase not configured"))
            }
            val request = client.newRequestBuilder(
                "/rest/v1/task_sessions?user_id=eq.$userId&status=in.(ACTIVE,PAUSED)&select=*",
                accessToken,
            ).get().build()
            runCatching {
                client.httpClient.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) throw IOException("Fetch sessions failed (${response.code})")
                    json.decodeFromString(ListSerializer(TaskSessionDto.serializer()), body)
                }
            }
        }

    suspend fun insertTaskEvent(accessToken: String, event: TaskEventInsertDto): Result<TaskEventDto> =
        withContext(Dispatchers.IO) {
            if (!client.config.isConfigured) {
                return@withContext Result.failure(IllegalStateException("Supabase not configured"))
            }
            val payload = json.encodeToString(TaskEventInsertDto.serializer(), event)
            val request = client.newRequestBuilder("/rest/v1/task_events", accessToken)
                .addHeader("Prefer", "return=representation")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            runCatching {
                client.httpClient.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) throw IOException("Insert event failed (${response.code})")
                    json.decodeFromString(ListSerializer(TaskEventDto.serializer()), body).first()
                }
            }
        }

    suspend fun getRecentTaskEvents(
        accessToken: String,
        userId: String,
        limit: Int = 100,
    ): Result<List<TaskEventDto>> = withContext(Dispatchers.IO) {
        if (!client.config.isConfigured) {
            return@withContext Result.failure(IllegalStateException("Supabase not configured"))
        }
        val request = client.newRequestBuilder(
            "/rest/v1/task_events?user_id=eq.$userId&order=created_at.desc&limit=$limit&select=*",
            accessToken,
        ).get().build()
        runCatching {
            client.httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) throw IOException("Fetch events failed (${response.code})")
                json.decodeFromString(ListSerializer(TaskEventDto.serializer()), body)
            }
        }
    }

    suspend fun clearTaskEvents(accessToken: String, userId: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            if (!client.config.isConfigured) {
                return@withContext Result.failure(IllegalStateException("Supabase not configured"))
            }
            val request = client.newRequestBuilder(
                "/rest/v1/task_events?user_id=eq.$userId",
                accessToken,
            ).delete().build()
            runCatching {
                client.httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("Clear events failed (${response.code})")
                }
            }
        }
}
