package com.azaad.app.data.auth

import com.azaad.app.data.remote.AuthApiResult
import com.azaad.app.data.remote.SupabaseAuthApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AuthState(
    val isSignedIn: Boolean = false,
    val userId: String? = null,
    val userEmail: String? = null,
    val isRestoring: Boolean = true,
)

interface AuthRepository {
    val authState: StateFlow<AuthState>
    suspend fun restoreSession(): Boolean
    suspend fun signIn(email: String, password: String): Result<AuthState>
    suspend fun getValidAccessToken(): String?
    suspend fun refreshAccessToken(): String?
    suspend fun signOut()
}

/**
 * Local-only single-owner session repository (no external Supabase auth server required).
 */
class LocalAuthRepository(
    private val localApiKeyStorage: LocalApiKeyStorage,
) : AuthRepository {
    private val _authState = MutableStateFlow(
        AuthState(
            isSignedIn = true,
            userId = "local-owner",
            userEmail = "Local Owner (On-Device)",
            isRestoring = false,
        ),
    )
    override val authState: StateFlow<AuthState> = _authState.asStateFlow()

    override suspend fun restoreSession(): Boolean {
        val hasKey = localApiKeyStorage.hasOpenAiApiKey()
        _authState.value = AuthState(
            isSignedIn = true,
            userId = "local-owner",
            userEmail = if (hasKey) "Local Owner (Key configured)" else "Local Owner (Key not set)",
            isRestoring = false,
        )
        return true
    }

    override suspend fun signIn(email: String, password: String): Result<AuthState> {
        val trimmedKey = password.trim()
        if (trimmedKey.isNotEmpty()) {
            localApiKeyStorage.saveOpenAiApiKey(trimmedKey)
        }
        val state = AuthState(
            isSignedIn = true,
            userId = "local-owner",
            userEmail = email.trim().ifEmpty { "Local Owner (On-Device)" },
            isRestoring = false,
        )
        _authState.value = state
        return Result.success(state)
    }

    override suspend fun getValidAccessToken(): String? = "local-owner"

    override suspend fun refreshAccessToken(): String? = "local-owner"

    override suspend fun signOut() {
        localApiKeyStorage.clearOpenAiApiKey()
        _authState.value = AuthState(
            isSignedIn = false,
            userId = null,
            userEmail = null,
            isRestoring = false,
        )
    }
}

class SupabaseAuthRepository(
    private val authApi: SupabaseAuthApi,
    private val tokenStorage: TokenStorage,
) : AuthRepository {
    private val _authState = MutableStateFlow(AuthState())
    override val authState: StateFlow<AuthState> = _authState.asStateFlow()

    override suspend fun restoreSession(): Boolean {
        val refreshToken = tokenStorage.getRefreshToken()
        if (refreshToken.isNullOrBlank()) {
            _authState.value = AuthState(isSignedIn = false, isRestoring = false)
            return false
        }
        return when (val result = authApi.refreshToken(refreshToken)) {
            is AuthApiResult.Success -> {
                val expiresAt = (System.currentTimeMillis() / 1000L) + result.session.expiresIn
                tokenStorage.saveSession(
                    accessToken = result.session.accessToken,
                    refreshToken = result.session.refreshToken,
                    userId = result.session.user.id,
                    userEmail = result.session.user.email,
                    expiresAtEpochSec = expiresAt,
                )
                _authState.value = AuthState(
                    isSignedIn = true,
                    userId = result.session.user.id,
                    userEmail = result.session.user.email,
                    isRestoring = false,
                )
                true
            }
            is AuthApiResult.Error -> {
                if (!result.isNetworkError) {
                    tokenStorage.clear()
                    _authState.value = AuthState(isSignedIn = false, isRestoring = false)
                } else {
                    val cachedUid = tokenStorage.getUserId()
                    val cachedEmail = tokenStorage.getUserEmail()
                    _authState.value = AuthState(
                        isSignedIn = !cachedUid.isNullOrBlank(),
                        userId = cachedUid,
                        userEmail = cachedEmail,
                        isRestoring = false,
                    )
                }
                false
            }
        }
    }

    override suspend fun signIn(email: String, password: String): Result<AuthState> {
        return when (val result = authApi.signInWithPassword(email, password)) {
            is AuthApiResult.Success -> {
                val expiresAt = (System.currentTimeMillis() / 1000L) + result.session.expiresIn
                tokenStorage.saveSession(
                    accessToken = result.session.accessToken,
                    refreshToken = result.session.refreshToken,
                    userId = result.session.user.id,
                    userEmail = result.session.user.email,
                    expiresAtEpochSec = expiresAt,
                )
                val newState = AuthState(
                    isSignedIn = true,
                    userId = result.session.user.id,
                    userEmail = result.session.user.email,
                    isRestoring = false,
                )
                _authState.value = newState
                Result.success(newState)
            }
            is AuthApiResult.Error -> {
                Result.failure(IllegalStateException(result.message))
            }
        }
    }

    override suspend fun getValidAccessToken(): String? {
        val current = tokenStorage.getAccessToken()
        val nowSec = System.currentTimeMillis() / 1000L
        if (!current.isNullOrBlank() && tokenStorage.getExpiresAtEpochSec() - nowSec > 45L) {
            return current
        }
        return refreshAccessToken()
    }

    override suspend fun refreshAccessToken(): String? {
        val refreshToken = tokenStorage.getRefreshToken() ?: return null
        return when (val result = authApi.refreshToken(refreshToken)) {
            is AuthApiResult.Success -> {
                val expiresAt = (System.currentTimeMillis() / 1000L) + result.session.expiresIn
                tokenStorage.saveSession(
                    accessToken = result.session.accessToken,
                    refreshToken = result.session.refreshToken,
                    userId = result.session.user.id,
                    userEmail = result.session.user.email,
                    expiresAtEpochSec = expiresAt,
                )
                _authState.value = AuthState(
                    isSignedIn = true,
                    userId = result.session.user.id,
                    userEmail = result.session.user.email,
                    isRestoring = false,
                )
                result.session.accessToken
            }
            is AuthApiResult.Error -> {
                if (!result.isNetworkError) {
                    tokenStorage.clear()
                    _authState.value = AuthState(isSignedIn = false, isRestoring = false)
                }
                null
            }
        }
    }

    override suspend fun signOut() {
        val token = tokenStorage.getAccessToken()
        if (!token.isNullOrBlank()) {
            authApi.signOut(token)
        }
        tokenStorage.clear()
        _authState.value = AuthState(isSignedIn = false, isRestoring = false)
    }
}
