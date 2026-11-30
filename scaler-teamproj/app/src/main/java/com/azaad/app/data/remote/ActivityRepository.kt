package com.azaad.app.data.remote

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.azaad.app.core.ActivityLogItem
import com.azaad.app.core.AzaadErrorCode
import com.azaad.app.core.OutcomeType
import com.azaad.app.data.auth.AuthRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.time.Instant
import java.util.UUID

private val Context.localActivityDataStore: DataStore<Preferences> by preferencesDataStore(name = "azaad_local_activity")

interface ActivityRepository {
    val recentEvents: StateFlow<List<ActivityLogItem>>
    val isHistoryUnavailable: StateFlow<Boolean>

    suspend fun startSession(appPackage: String? = null): String?
    suspend fun endSession(sessionId: String?, status: String, outcome: OutcomeType)
    suspend fun markUnfinishedSessionsInterrupted()
    suspend fun logEvent(
        sessionId: String?,
        appPackage: String?,
        workflowId: String?,
        operation: String,
        outcome: OutcomeType,
        errorCode: AzaadErrorCode? = null,
        details: String? = null,
        durationMs: Long? = null,
        route: String? = null,
    )

    suspend fun refreshRecentEvents()
    suspend fun clearHistory(): Result<Unit>
}

@Serializable
private data class StoredLocalEvent(
    val id: String,
    val sessionId: String? = null,
    val appPackage: String? = null,
    val workflowId: String? = null,
    val operation: String,
    val outcome: String,
    val errorCode: String? = null,
    val details: String? = null,
    val durationMs: Long? = null,
    val route: String? = null,
    val createdAtIso: String,
)

/**
 * Local-only operational metadata repository backed by DataStore.
 * Stores only operational outcome metadata (never transcripts, queries, form values, or screen text).
 */
class LocalActivityRepository(
    private val context: Context,
    private val json: Json = Json { ignoreUnknownKeys = true },
) : ActivityRepository {
    private val eventsKey = stringPreferencesKey("events_json")

    private val _recentEvents = MutableStateFlow<List<ActivityLogItem>>(emptyList())
    override val recentEvents: StateFlow<List<ActivityLogItem>> = _recentEvents.asStateFlow()

    private val _isHistoryUnavailable = MutableStateFlow(false)
    override val isHistoryUnavailable: StateFlow<Boolean> = _isHistoryUnavailable.asStateFlow()

    override suspend fun startSession(appPackage: String?): String? =
        "local-${UUID.randomUUID()}"

    override suspend fun endSession(sessionId: String?, status: String, outcome: OutcomeType) = Unit

    override suspend fun markUnfinishedSessionsInterrupted() = Unit

    override suspend fun logEvent(
        sessionId: String?,
        appPackage: String?,
        workflowId: String?,
        operation: String,
        outcome: OutcomeType,
        errorCode: AzaadErrorCode?,
        details: String?,
        durationMs: Long?,
        route: String?,
    ) {
        val item = ActivityLogItem(
            id = UUID.randomUUID().toString(),
            sessionId = sessionId,
            appPackage = appPackage,
            workflowId = workflowId,
            operation = operation,
            outcome = outcome,
            errorCode = errorCode?.name,
            details = details,
            durationMs = durationMs,
            route = route,
            createdAtIso = Instant.now().toString(),
        )
        val updated = (listOf(item) + _recentEvents.value).take(200)
        _recentEvents.value = updated
        persistList(updated)
    }

    override suspend fun refreshRecentEvents() {
        val raw = context.localActivityDataStore.data.first()[eventsKey] ?: return
        val parsed = runCatching {
            json.decodeFromString(ListSerializer(StoredLocalEvent.serializer()), raw)
        }.getOrNull() ?: return
        _recentEvents.value = parsed.map { dto ->
            ActivityLogItem(
                id = dto.id,
                sessionId = dto.sessionId,
                appPackage = dto.appPackage,
                workflowId = dto.workflowId,
                operation = dto.operation,
                outcome = runCatching { OutcomeType.valueOf(dto.outcome) }.getOrDefault(OutcomeType.UNKNOWN),
                errorCode = dto.errorCode,
                details = dto.details,
                durationMs = dto.durationMs,
                route = dto.route,
                createdAtIso = dto.createdAtIso,
            )
        }
    }

    override suspend fun clearHistory(): Result<Unit> {
        _recentEvents.value = emptyList()
        context.localActivityDataStore.edit { it.remove(eventsKey) }
        return Result.success(Unit)
    }

    private suspend fun persistList(items: List<ActivityLogItem>) {
        val encoded = json.encodeToString(
            ListSerializer(StoredLocalEvent.serializer()),
            items.map {
                StoredLocalEvent(
                    id = it.id,
                    sessionId = it.sessionId,
                    appPackage = it.appPackage,
                    workflowId = it.workflowId,
                    operation = it.operation,
                    outcome = it.outcome.name,
                    errorCode = it.errorCode,
                    details = it.details,
                    durationMs = it.durationMs,
                    route = it.route,
                    createdAtIso = it.createdAtIso,
                )
            },
        )
        context.localActivityDataStore.edit { it[eventsKey] = encoded }
    }
}

class SupabaseActivityRepository(
    private val authRepository: AuthRepository,
    private val restApi: SupabaseRestApi,
) : ActivityRepository {
    private val _recentEvents = MutableStateFlow<List<ActivityLogItem>>(emptyList())
    override val recentEvents: StateFlow<List<ActivityLogItem>> = _recentEvents.asStateFlow()

    private val _isHistoryUnavailable = MutableStateFlow(false)
    override val isHistoryUnavailable: StateFlow<Boolean> = _isHistoryUnavailable.asStateFlow()

    override suspend fun startSession(appPackage: String?): String? {
        val userId = authRepository.authState.value.userId ?: return null
        val token = authRepository.getValidAccessToken() ?: return null
        val result = restApi.createTaskSession(
            token,
            TaskSessionInsertDto(
                userId = userId,
                appPackage = appPackage,
                status = "ACTIVE",
            ),
        )
        return result.fold(
            onSuccess = {
                _isHistoryUnavailable.value = false
                it.id
            },
            onFailure = {
                _isHistoryUnavailable.value = true
                null
            },
        )
    }

    override suspend fun endSession(sessionId: String?, status: String, outcome: OutcomeType) {
        if (sessionId.isNullOrBlank()) return
        val token = authRepository.getValidAccessToken() ?: return
        val result = restApi.updateTaskSession(
            token,
            sessionId,
            TaskSessionPatchDto(
                status = status,
                finalOutcome = outcome.name,
                endedAt = Instant.now().toString(),
            ),
        )
        if (result.isFailure) {
            _isHistoryUnavailable.value = true
        }
    }

    override suspend fun markUnfinishedSessionsInterrupted() {
        val userId = authRepository.authState.value.userId ?: return
        val token = authRepository.getValidAccessToken() ?: return
        val unfinished = restApi.getUnfinishedSessions(token, userId).getOrNull() ?: return
        val nowIso = Instant.now().toString()
        for (session in unfinished) {
            restApi.updateTaskSession(
                token,
                session.id,
                TaskSessionPatchDto(
                    status = "INTERRUPTED",
                    finalOutcome = OutcomeType.INTERRUPTED.name,
                    endedAt = nowIso,
                ),
            )
        }
    }

    override suspend fun logEvent(
        sessionId: String?,
        appPackage: String?,
        workflowId: String?,
        operation: String,
        outcome: OutcomeType,
        errorCode: AzaadErrorCode?,
        details: String?,
        durationMs: Long?,
        route: String?,
    ) {
        val normalizedOutcome = when (outcome) {
            OutcomeType.INTERRUPTED -> "CANCELLED"
            else -> outcome.name
        }
        val localFallbackItem = ActivityLogItem(
            id = UUID.randomUUID().toString(),
            sessionId = sessionId,
            appPackage = appPackage,
            workflowId = workflowId,
            operation = operation,
            outcome = outcome,
            errorCode = errorCode?.name,
            details = details,
            durationMs = durationMs,
            route = route,
            createdAtIso = Instant.now().toString(),
        )
        _recentEvents.value = (listOf(localFallbackItem) + _recentEvents.value).take(100)

        val userId = authRepository.authState.value.userId ?: return
        val token = authRepository.getValidAccessToken() ?: return
        val result = restApi.insertTaskEvent(
            token,
            TaskEventInsertDto(
                userId = userId,
                sessionId = sessionId,
                appPackage = appPackage,
                workflowId = workflowId,
                operation = operation,
                outcome = normalizedOutcome,
                errorCode = errorCode?.name,
            ),
        )
        result.fold(
            onSuccess = { dto ->
                _isHistoryUnavailable.value = false
                val saved = dto.toDomain()
                _recentEvents.value = (listOf(saved) + _recentEvents.value.filterNot { it.id == localFallbackItem.id }).take(100)
            },
            onFailure = {
                _isHistoryUnavailable.value = true
            },
        )
    }

    override suspend fun refreshRecentEvents() {
        val userId = authRepository.authState.value.userId ?: return
        val token = authRepository.getValidAccessToken() ?: return
        restApi.getRecentTaskEvents(token, userId).fold(
            onSuccess = { list ->
                _isHistoryUnavailable.value = false
                _recentEvents.value = list.map { it.toDomain() }
            },
            onFailure = {
                _isHistoryUnavailable.value = true
            },
        )
    }

    override suspend fun clearHistory(): Result<Unit> {
        val userId = authRepository.authState.value.userId ?: return Result.failure(IllegalStateException("Not signed in"))
        val token = authRepository.getValidAccessToken() ?: return Result.failure(IllegalStateException("Session expired"))
        return restApi.clearTaskEvents(token, userId).onSuccess {
            _recentEvents.value = emptyList()
        }
    }

    private fun TaskEventDto.toDomain(): ActivityLogItem {
        val parsedOutcome = runCatching { OutcomeType.valueOf(outcome) }.getOrDefault(OutcomeType.UNKNOWN)
        return ActivityLogItem(
            id = id,
            sessionId = sessionId,
            appPackage = appPackage,
            workflowId = workflowId,
            operation = operation,
            outcome = parsedOutcome,
            errorCode = errorCode,
            createdAtIso = createdAt,
        )
    }
}
