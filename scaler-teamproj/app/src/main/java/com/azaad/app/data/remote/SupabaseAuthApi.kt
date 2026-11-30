package com.azaad.app.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

@Serializable
data class SupabaseAuthUser(
    val id: String,
    val email: String? = null,
)

@Serializable
data class SupabaseAuthSessionResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String,
    @SerialName("expires_in") val expiresIn: Long = 3600,
    val user: SupabaseAuthUser,
)

@Serializable
private data class PasswordGrantRequest(
    val email: String,
    val password: String,
)

@Serializable
private data class RefreshGrantRequest(
    @SerialName("refresh_token") val refreshToken: String,
)

@Serializable
private data class AuthErrorResponse(
    val error: String? = null,
    @SerialName("error_description") val errorDescription: String? = null,
    val msg: String? = null,
    val message: String? = null,
)

sealed class AuthApiResult {
    data class Success(val session: SupabaseAuthSessionResponse) : AuthApiResult()
    data class Error(val message: String, val isNetworkError: Boolean = false) : AuthApiResult()
}

class SupabaseAuthApi(
    private val client: SupabaseClient,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun signInWithPassword(email: String, password: String): AuthApiResult =
        withContext(Dispatchers.IO) {
            if (!client.config.isConfigured) {
                return@withContext AuthApiResult.Error("Supabase URL or publishable key is not configured.")
            }
            val payload = json.encodeToString(
                PasswordGrantRequest.serializer(),
                PasswordGrantRequest(email.trim(), password),
            )
            val request = client.newRequestBuilder("/auth/v1/token?grant_type=password")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            executeAuthRequest(request)
        }

    suspend fun refreshToken(refreshToken: String): AuthApiResult =
        withContext(Dispatchers.IO) {
            if (!client.config.isConfigured) {
                return@withContext AuthApiResult.Error("Supabase is not configured.")
            }
            val payload = json.encodeToString(
                RefreshGrantRequest.serializer(),
                RefreshGrantRequest(refreshToken),
            )
            val request = client.newRequestBuilder("/auth/v1/token?grant_type=refresh_token")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            executeAuthRequest(request)
        }

    suspend fun signOut(accessToken: String): Result<Unit> = withContext(Dispatchers.IO) {
        if (!client.config.isConfigured) return@withContext Result.success(Unit)
        val request = client.newRequestBuilder("/auth/v1/logout", accessToken)
            .post(ByteArray(0).toRequestBody(jsonMediaType))
            .build()
        try {
            client.httpClient.newCall(request).execute().use { response ->
                if (response.isSuccessful || response.code == 401) {
                    Result.success(Unit)
                } else {
                    Result.failure(IOException("Sign out failed (${response.code})"))
                }
            }
        } catch (e: IOException) {
            Result.failure(e)
        }
    }

    private fun executeAuthRequest(request: okhttp3.Request): AuthApiResult {
        return try {
            client.httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val parsed = json.decodeFromString(SupabaseAuthSessionResponse.serializer(), body)
                    AuthApiResult.Success(parsed)
                } else {
                    val errorMsg = runCatching {
                        val err = json.decodeFromString(AuthErrorResponse.serializer(), body)
                        err.errorDescription ?: err.msg ?: err.message ?: err.error
                    }.getOrNull() ?: "Authentication failed (${response.code})."
                    AuthApiResult.Error(errorMsg)
                }
            }
        } catch (e: IOException) {
            AuthApiResult.Error("Unable to reach Supabase authentication server.", isNetworkError = true)
        } catch (e: Exception) {
            AuthApiResult.Error("Unexpected authentication response.")
        }
    }
}
