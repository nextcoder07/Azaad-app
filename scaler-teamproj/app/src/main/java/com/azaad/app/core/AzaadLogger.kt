package com.azaad.app.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import java.time.format.DateTimeFormatter

/**
 * Structured diagnostic logger for Azaad.
 *
 * Provides:
 * 1. Categorized Logcat logs (Voice, Route, Screen, Execution, State, AI).
 * 2. In-memory circular log buffer for real-time inspection in ActivityScreen/diagnostics.
 * 3. Safe invocation ensuring standard JVM unit tests never throw "android.util.Log not mocked".
 */
object AzaadLogger {

    const val TAG_VOICE = "AzaadVoice"
    const val TAG_ROUTE = "AzaadRoute"
    const val TAG_SCREEN = "AzaadScreen"
    const val TAG_EXEC = "AzaadExecution"
    const val TAG_STATE = "AzaadState"
    const val TAG_AI = "AzaadAI"

    data class LogEntry(
        val timestampIso: String = Instant.now().toString(),
        val level: Level,
        val tag: String,
        val message: String,
        val details: String? = null,
    ) {
        val formattedTime: String
            get() = timestampIso.substringAfter("T").substringBefore("Z").take(12)
    }

    enum class Level {
        DEBUG,
        INFO,
        WARN,
        ERROR,
    }

    private val _recentLogs = MutableStateFlow<List<LogEntry>>(emptyList())
    val recentLogs: StateFlow<List<LogEntry>> = _recentLogs.asStateFlow()

    private const val MAX_LOGS = 250

    fun d(tag: String, message: String, details: String? = null) {
        record(Level.DEBUG, tag, message, details)
        runCatching { android.util.Log.d(tag, formatMessage(message, details)) }
    }

    fun i(tag: String, message: String, details: String? = null) {
        record(Level.INFO, tag, message, details)
        runCatching { android.util.Log.i(tag, formatMessage(message, details)) }
    }

    fun w(tag: String, message: String, details: String? = null, throwable: Throwable? = null) {
        record(Level.WARN, tag, message, details ?: throwable?.message)
        runCatching { android.util.Log.w(tag, formatMessage(message, details), throwable) }
    }

    fun e(tag: String, message: String, details: String? = null, throwable: Throwable? = null) {
        record(Level.ERROR, tag, message, details ?: throwable?.message)
        runCatching { android.util.Log.e(tag, formatMessage(message, details), throwable) }
    }

    // High-level structured lifecycle log helpers

    fun logSpeechInput(state: String, durationMs: Long? = null) {
        val dur = durationMs?.let { " (${it}ms)" } ?: ""
        i(TAG_VOICE, "Speech capture state: $state$dur")
    }

    fun logTranscript(transcript: String, source: String = "OpenAI_STT") {
        i(TAG_VOICE, "Transcript finalized from $source", "\"$transcript\"")
    }

    fun logInstructionRouting(
        transcript: String,
        route: String,
        activePackage: String?,
        details: String? = null,
    ) {
        i(
            TAG_ROUTE,
            "Instruction routed via [$route]",
            "Package: ${activePackage ?: "NONE"} | Input: \"$transcript\"${details?.let { " | $it" } ?: ""}",
        )
    }

    fun logScreenContext(
        activePackage: String?,
        generation: Long,
        elementCount: Int,
        focusedField: String? = null,
    ) {
        d(
            TAG_SCREEN,
            "Screen observed: ${activePackage ?: "UNKNOWN"} (gen: $generation)",
            "Elements: $elementCount | Focused: ${focusedField ?: "none"}",
        )
    }

    fun logStepExecution(
        workflowId: String,
        operation: String,
        target: String?,
        outcome: OutcomeType,
        durationMs: Long,
        verificationDetails: String? = null,
    ) {
        val level = if (outcome == OutcomeType.SUCCESS) Level.INFO else Level.WARN
        val msg = "Step $workflowId.$operation -> $outcome in ${durationMs}ms"
        val det = "Target: ${target ?: "default"} | Verification: ${verificationDetails ?: outcome.name}"
        if (outcome == OutcomeType.SUCCESS) {
            i(TAG_EXEC, msg, det)
        } else {
            w(TAG_EXEC, msg, det)
        }
    }

    fun logSessionState(oldState: String, newState: String, reason: String? = null) {
        i(TAG_STATE, "SessionState: $oldState -> $newState${reason?.let { " ($it)" } ?: ""}")
    }

    fun clear() {
        _recentLogs.value = emptyList()
    }

    private fun record(level: Level, tag: String, message: String, details: String?) {
        val entry = LogEntry(level = level, tag = tag, message = message, details = details)
        val current = _recentLogs.value
        _recentLogs.value = (listOf(entry) + current).take(MAX_LOGS)
    }

    private fun formatMessage(message: String, details: String?): String =
        if (details.isNullOrBlank()) message else "$message - $details"
}
