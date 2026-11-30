package com.azaad.app.personalization

import com.azaad.app.data.preferences.PreferencesRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

@Serializable
data class UserMemoryItem(
    val id: String,
    val key: String,
    val value: String,
    val category: String, // PROFILE, PREFERENCE, WORKFLOW
    val createdAtMs: Long = System.currentTimeMillis(),
)

data class AuthorizedUserProfile(
    val fullName: String? = null,
    val email: String? = null,
    val city: String? = null,
    val country: String = "India",
    val preferredBrowser: String = "Google Chrome",
    val silentExecutionByDefault: Boolean = true,
)

/**
 * Personalization Engine:
 * Maintains user preferences, communication style, and authorized non-sensitive user profile data.
 * Enforces strict memory rules: NEVER stores passwords, OTPs, or payment credentials.
 */
class PersonalizationEngine(
    private val preferencesRepository: PreferencesRepository,
) {
    private val _userMemories = MutableStateFlow<List<UserMemoryItem>>(emptyList())
    val userMemories: StateFlow<List<UserMemoryItem>> = _userMemories.asStateFlow()

    private val _userProfile = MutableStateFlow(AuthorizedUserProfile())
    val userProfile: StateFlow<AuthorizedUserProfile> = _userProfile.asStateFlow()

    fun updateProfile(profile: AuthorizedUserProfile) {
        _userProfile.value = profile
    }

    fun saveMemory(key: String, value: String, category: String = "PREFERENCE"): Boolean {
        // Enforce security boundary: never store passwords or OTPs in memory
        val lowerKey = key.lowercase()
        val lowerVal = value.lowercase()
        if (lowerKey.contains("password") || lowerKey.contains("otp") || lowerKey.contains("pin") ||
            lowerKey.contains("cvv") || lowerKey.contains("card")
        ) {
            return false
        }

        val item = UserMemoryItem(
            id = "mem-${System.currentTimeMillis()}",
            key = key.trim(),
            value = value.trim(),
            category = category,
        )
        _userMemories.value = (listOf(item) + _userMemories.value.filterNot { it.key.equals(key, ignoreCase = true) })
        return true
    }

    fun getMemory(key: String): String? =
        _userMemories.value.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value

    fun clearAllMemories() {
        _userMemories.value = emptyList()
    }
}
