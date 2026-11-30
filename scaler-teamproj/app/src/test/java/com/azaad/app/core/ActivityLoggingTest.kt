package com.azaad.app.core

import com.azaad.app.data.remote.ActivityRepository
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID

/**
 * Validates the enhanced logging and activity record tracking:
 * - ActivityLogItem with details, durationMs, and route
 * - AzaadLogger structured in-memory diagnostic buffer
 * - Tagged logs across lifecycle without JVM crash
 */
class ActivityLoggingTest {

    private lateinit var fakeActivityRepository: FakeTestActivityRepository

    @Before
    fun setUp() {
        fakeActivityRepository = FakeTestActivityRepository()
        AzaadLogger.clear()
    }

    @Test
    fun `logEvent preserves details duration and route`() = runTest {
        fakeActivityRepository.logEvent(
            sessionId = "session-123",
            appPackage = "com.android.chrome",
            workflowId = "CHROME_SEARCH",
            operation = "Search Chrome for CNC shops",
            outcome = OutcomeType.SUCCESS,
            errorCode = null,
            details = "Input: \"Search CNC shops\" -> Fast deterministic path",
            durationMs = 285L,
            route = "FAST_LOCAL",
        )

        val events = fakeActivityRepository.recentEvents.value
        assertEquals(1, events.size)

        val item = events[0]
        assertEquals("session-123", item.sessionId)
        assertEquals("com.android.chrome", item.appPackage)
        assertEquals("CHROME_SEARCH", item.workflowId)
        assertEquals("Search Chrome for CNC shops", item.operation)
        assertEquals(OutcomeType.SUCCESS, item.outcome)
        assertEquals("FAST_LOCAL", item.route)
        assertEquals(285L, item.durationMs)
        assertEquals("Input: \"Search CNC shops\" -> Fast deterministic path", item.details)
    }

    @Test
    fun `AzaadLogger records structured logs into circular buffer`() {
        AzaadLogger.i(AzaadLogger.TAG_VOICE, "Speech detected", "Duration: 500ms")
        AzaadLogger.logInstructionRouting("Open Chrome", "FAST_LOCAL", "com.android.chrome")
        AzaadLogger.logStepExecution("OPEN_APP", "LAUNCH", "Chrome", OutcomeType.SUCCESS, 420L, "Launched")
        AzaadLogger.w(AzaadLogger.TAG_EXEC, "Verification delayed", "Retrying postcondition")

        val logs = AzaadLogger.recentLogs.value
        assertEquals(4, logs.size)

        // Most recent first
        assertEquals(AzaadLogger.Level.WARN, logs[0].level)
        assertEquals(AzaadLogger.TAG_EXEC, logs[0].tag)
        assertTrue(logs[0].message.contains("Verification delayed"))

        assertEquals(AzaadLogger.Level.INFO, logs[1].level)
        assertEquals(AzaadLogger.TAG_EXEC, logs[1].tag)

        assertEquals(AzaadLogger.Level.INFO, logs[2].level)
        assertEquals(AzaadLogger.TAG_ROUTE, logs[2].tag)

        assertEquals(AzaadLogger.Level.INFO, logs[3].level)
        assertEquals(AzaadLogger.TAG_VOICE, logs[3].tag)
    }

    @Test
    fun `AzaadLogger clear removes all entries`() {
        AzaadLogger.d(AzaadLogger.TAG_SCREEN, "Screen observed")
        assertTrue(AzaadLogger.recentLogs.value.isNotEmpty())

        AzaadLogger.clear()
        assertTrue(AzaadLogger.recentLogs.value.isEmpty())
    }

    private class FakeTestActivityRepository : ActivityRepository {
        private val _events = MutableStateFlow<List<ActivityLogItem>>(emptyList())
        override val recentEvents: StateFlow<List<ActivityLogItem>> = _events.asStateFlow()
        override val isHistoryUnavailable: StateFlow<Boolean> = MutableStateFlow(false)

        override suspend fun startSession(appPackage: String?): String? = "test-session"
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
                createdAtIso = "2026-11-30T10:00:00Z",
            )
            _events.value = listOf(item) + _events.value
        }

        override suspend fun refreshRecentEvents() = Unit
        override suspend fun clearHistory(): Result<Unit> {
            _events.value = emptyList()
            return Result.success(Unit)
        }
    }
}
