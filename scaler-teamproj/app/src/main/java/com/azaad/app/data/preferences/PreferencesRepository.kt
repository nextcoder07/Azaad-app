package com.azaad.app.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.azaad.app.data.auth.AuthRepository
import com.azaad.app.data.remote.SupabaseRestApi
import com.azaad.app.data.remote.UserPreferencesDto
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.prefsDataStore: DataStore<Preferences> by preferencesDataStore(name = "azaad_user_preferences")

enum class AppThemeMode(val wireValue: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark"),
    ;

    companion object {
        fun fromWire(value: String?): AppThemeMode =
            entries.firstOrNull { it.wireValue == value } ?: SYSTEM
    }
}

data class UserPreferences(
    val inputLanguage: String = "en",
    val responseLanguage: String = "en",
    val theme: AppThemeMode = AppThemeMode.SYSTEM,
    val ttsSpeed: Float = 1.0f,
    val ttsVoiceName: String? = null,
    val silenceThresholdMs: Int = 1000,
    val spokenFeedback: Boolean = true,
    val chromeEnabled: Boolean = true,
    val settingsEnabled: Boolean = true,
    val filesEnabled: Boolean = true,
    val whatsappEnabled: Boolean = true,
    val allowRemoteSttOnProtected: Boolean = true,
    val hasCompletedIntro: Boolean = false,
    val pendingSync: Boolean = false,
)

interface PreferencesRepository {
    val preferencesFlow: Flow<UserPreferences>
    suspend fun getCurrentPreferences(): UserPreferences
    suspend fun syncOnLogin()
    suspend fun retryPendingSyncIfNeeded()
    suspend fun updatePreferences(transform: (UserPreferences) -> UserPreferences)
    suspend fun markIntroSeen()
    suspend fun clearLocalCache()
}

/**
 * On-device DataStore-backed preferences repository (no Supabase dependency).
 */
class LocalPreferencesRepository(
    private val context: Context,
) : PreferencesRepository {

    private object Keys {
        val THEME = stringPreferencesKey("theme")
        val TTS_SPEED = floatPreferencesKey("tts_speed")
        val TTS_VOICE = stringPreferencesKey("tts_voice_name")
        val SILENCE_THRESHOLD_MS = intPreferencesKey("silence_threshold_ms")
        val SPOKEN_FEEDBACK = booleanPreferencesKey("spoken_feedback")
        val CHROME_ENABLED = booleanPreferencesKey("chrome_enabled")
        val SETTINGS_ENABLED = booleanPreferencesKey("settings_enabled")
        val FILES_ENABLED = booleanPreferencesKey("files_enabled")
        val WHATSAPP_ENABLED = booleanPreferencesKey("whatsapp_enabled")
        val ALLOW_REMOTE_STT_PROTECTED = booleanPreferencesKey("allow_remote_stt_protected")
        val HAS_COMPLETED_INTRO = booleanPreferencesKey("has_completed_intro")
    }

    override val preferencesFlow: Flow<UserPreferences> = context.prefsDataStore.data.map { prefs ->
        UserPreferences(
            inputLanguage = "en",
            responseLanguage = "en",
            theme = AppThemeMode.fromWire(prefs[Keys.THEME]),
            ttsSpeed = (prefs[Keys.TTS_SPEED] ?: 1.0f).coerceIn(0.7f, 1.4f),
            ttsVoiceName = prefs[Keys.TTS_VOICE],
            silenceThresholdMs = (prefs[Keys.SILENCE_THRESHOLD_MS] ?: 1000).coerceIn(500, 5000),
            spokenFeedback = prefs[Keys.SPOKEN_FEEDBACK] ?: true,
            chromeEnabled = prefs[Keys.CHROME_ENABLED] ?: true,
            settingsEnabled = prefs[Keys.SETTINGS_ENABLED] ?: true,
            filesEnabled = prefs[Keys.FILES_ENABLED] ?: true,
            whatsappEnabled = prefs[Keys.WHATSAPP_ENABLED] ?: true,
            allowRemoteSttOnProtected = prefs[Keys.ALLOW_REMOTE_STT_PROTECTED] ?: true,
            hasCompletedIntro = prefs[Keys.HAS_COMPLETED_INTRO] ?: false,
            pendingSync = false,
        )
    }

    override suspend fun getCurrentPreferences(): UserPreferences = preferencesFlow.first()

    override suspend fun syncOnLogin() = Unit

    override suspend fun retryPendingSyncIfNeeded() = Unit

    override suspend fun updatePreferences(transform: (UserPreferences) -> UserPreferences) {
        val updated = transform(getCurrentPreferences()).let {
            it.copy(
                inputLanguage = "en",
                responseLanguage = "en",
                ttsSpeed = it.ttsSpeed.coerceIn(0.7f, 1.4f),
                silenceThresholdMs = it.silenceThresholdMs.coerceIn(500, 5000),
            )
        }
        context.prefsDataStore.edit { store ->
            store[Keys.THEME] = updated.theme.wireValue
            store[Keys.TTS_SPEED] = updated.ttsSpeed
            if (updated.ttsVoiceName != null) {
                store[Keys.TTS_VOICE] = updated.ttsVoiceName
            } else {
                store.remove(Keys.TTS_VOICE)
            }
            store[Keys.SILENCE_THRESHOLD_MS] = updated.silenceThresholdMs
            store[Keys.SPOKEN_FEEDBACK] = updated.spokenFeedback
            store[Keys.CHROME_ENABLED] = updated.chromeEnabled
            store[Keys.SETTINGS_ENABLED] = updated.settingsEnabled
            store[Keys.FILES_ENABLED] = updated.filesEnabled
            store[Keys.WHATSAPP_ENABLED] = updated.whatsappEnabled
            store[Keys.ALLOW_REMOTE_STT_PROTECTED] = updated.allowRemoteSttOnProtected
            store[Keys.HAS_COMPLETED_INTRO] = updated.hasCompletedIntro
        }
    }

    override suspend fun markIntroSeen() {
        context.prefsDataStore.edit { it[Keys.HAS_COMPLETED_INTRO] = true }
    }

    override suspend fun clearLocalCache() {
        context.prefsDataStore.edit { prefs ->
            val intro = prefs[Keys.HAS_COMPLETED_INTRO] ?: false
            prefs.clear()
            prefs[Keys.HAS_COMPLETED_INTRO] = intro
        }
    }
}

class SupabasePreferencesRepository(
    private val context: Context,
    private val authRepository: AuthRepository,
    private val restApi: SupabaseRestApi,
) : PreferencesRepository {

    private object Keys {
        val THEME = stringPreferencesKey("theme")
        val TTS_SPEED = floatPreferencesKey("tts_speed")
        val TTS_VOICE = stringPreferencesKey("tts_voice_name")
        val SILENCE_THRESHOLD_MS = intPreferencesKey("silence_threshold_ms")
        val SPOKEN_FEEDBACK = booleanPreferencesKey("spoken_feedback")
        val CHROME_ENABLED = booleanPreferencesKey("chrome_enabled")
        val SETTINGS_ENABLED = booleanPreferencesKey("settings_enabled")
        val FILES_ENABLED = booleanPreferencesKey("files_enabled")
        val WHATSAPP_ENABLED = booleanPreferencesKey("whatsapp_enabled")
        val HAS_COMPLETED_INTRO = booleanPreferencesKey("has_completed_intro")
        val PENDING_SYNC = booleanPreferencesKey("pending_sync")
    }

    override val preferencesFlow: Flow<UserPreferences> = context.prefsDataStore.data.map { prefs ->
        UserPreferences(
            inputLanguage = "en",
            responseLanguage = "en",
            theme = AppThemeMode.fromWire(prefs[Keys.THEME]),
            ttsSpeed = (prefs[Keys.TTS_SPEED] ?: 1.0f).coerceIn(0.7f, 1.4f),
            ttsVoiceName = prefs[Keys.TTS_VOICE],
            silenceThresholdMs = (prefs[Keys.SILENCE_THRESHOLD_MS] ?: 1000).coerceIn(500, 5000),
            spokenFeedback = prefs[Keys.SPOKEN_FEEDBACK] ?: true,
            chromeEnabled = prefs[Keys.CHROME_ENABLED] ?: true,
            settingsEnabled = prefs[Keys.SETTINGS_ENABLED] ?: true,
            filesEnabled = prefs[Keys.FILES_ENABLED] ?: true,
            whatsappEnabled = prefs[Keys.WHATSAPP_ENABLED] ?: true,
            hasCompletedIntro = prefs[Keys.HAS_COMPLETED_INTRO] ?: false,
            pendingSync = prefs[Keys.PENDING_SYNC] ?: false,
        )
    }

    override suspend fun getCurrentPreferences(): UserPreferences = preferencesFlow.first()

    override suspend fun syncOnLogin() {
        val userId = authRepository.authState.value.userId ?: return
        val token = authRepository.getValidAccessToken() ?: return
        val remoteResult = restApi.getUserPreferences(token, userId)
        remoteResult.onSuccess { existing ->
            if (existing == null) {
                val local = getCurrentPreferences()
                val created = restApi.upsertUserPreferences(token, local.toDto(userId))
                created.onSuccess { saveRemoteIntoDataStore(it, pendingSync = false) }
            } else {
                saveRemoteIntoDataStore(existing, pendingSync = false)
            }
        }
    }

    override suspend fun retryPendingSyncIfNeeded() {
        val current = getCurrentPreferences()
        if (!current.pendingSync) return
        val userId = authRepository.authState.value.userId ?: return
        val token = authRepository.getValidAccessToken() ?: return
        val result = restApi.upsertUserPreferences(token, current.toDto(userId))
        result.onSuccess {
            context.prefsDataStore.edit { it[Keys.PENDING_SYNC] = false }
        }
    }

    override suspend fun updatePreferences(transform: (UserPreferences) -> UserPreferences) {
        val updated = transform(getCurrentPreferences()).let {
            it.copy(
                inputLanguage = "en",
                responseLanguage = "en",
                ttsSpeed = it.ttsSpeed.coerceIn(0.7f, 1.4f),
                silenceThresholdMs = it.silenceThresholdMs.coerceIn(500, 5000),
            )
        }
        saveLocal(updated, pendingSync = true)

        val userId = authRepository.authState.value.userId ?: return
        val token = authRepository.getValidAccessToken() ?: return
        val syncResult = restApi.upsertUserPreferences(token, updated.toDto(userId))
        if (syncResult.isSuccess) {
            context.prefsDataStore.edit { it[Keys.PENDING_SYNC] = false }
        }
    }

    override suspend fun markIntroSeen() {
        context.prefsDataStore.edit { it[Keys.HAS_COMPLETED_INTRO] = true }
    }

    override suspend fun clearLocalCache() {
        context.prefsDataStore.edit { prefs ->
            val intro = prefs[Keys.HAS_COMPLETED_INTRO] ?: false
            prefs.clear()
            prefs[Keys.HAS_COMPLETED_INTRO] = intro
        }
    }

    private suspend fun saveLocal(prefs: UserPreferences, pendingSync: Boolean) {
        context.prefsDataStore.edit { store ->
            store[Keys.THEME] = prefs.theme.wireValue
            store[Keys.TTS_SPEED] = prefs.ttsSpeed
            if (prefs.ttsVoiceName != null) {
                store[Keys.TTS_VOICE] = prefs.ttsVoiceName
            } else {
                store.remove(Keys.TTS_VOICE)
            }
            store[Keys.SILENCE_THRESHOLD_MS] = prefs.silenceThresholdMs
            store[Keys.SPOKEN_FEEDBACK] = prefs.spokenFeedback
            store[Keys.CHROME_ENABLED] = prefs.chromeEnabled
            store[Keys.SETTINGS_ENABLED] = prefs.settingsEnabled
            store[Keys.FILES_ENABLED] = prefs.filesEnabled
            store[Keys.WHATSAPP_ENABLED] = prefs.whatsappEnabled
            store[Keys.HAS_COMPLETED_INTRO] = prefs.hasCompletedIntro
            store[Keys.PENDING_SYNC] = pendingSync
        }
    }

    private suspend fun saveRemoteIntoDataStore(dto: UserPreferencesDto, pendingSync: Boolean) {
        val current = getCurrentPreferences()
        saveLocal(
            current.copy(
                inputLanguage = "en",
                responseLanguage = "en",
                theme = AppThemeMode.fromWire(dto.theme),
                ttsSpeed = dto.ttsSpeed.coerceIn(0.7f, 1.4f),
                silenceThresholdMs = dto.silenceThresholdMs.coerceIn(2500, 5000),
                spokenFeedback = dto.spokenFeedback,
                chromeEnabled = dto.chromeEnabled,
                settingsEnabled = dto.settingsEnabled,
                filesEnabled = dto.filesEnabled,
                whatsappEnabled = dto.whatsappEnabled,
            ),
            pendingSync = pendingSync,
        )
    }

    private fun UserPreferences.toDto(userId: String) = UserPreferencesDto(
        userId = userId,
        inputLanguage = "en",
        responseLanguage = "en",
        theme = theme.wireValue,
        ttsSpeed = ttsSpeed,
        silenceThresholdMs = silenceThresholdMs,
        spokenFeedback = spokenFeedback,
        chromeEnabled = chromeEnabled,
        settingsEnabled = settingsEnabled,
        filesEnabled = filesEnabled,
        whatsappEnabled = whatsappEnabled,
    )
}
