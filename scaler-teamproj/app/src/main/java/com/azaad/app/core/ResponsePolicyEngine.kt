package com.azaad.app.core

import com.azaad.app.voice.TextToSpeechManager

/**
 * Deterministic policy deciding when Azaad speaks aloud.
 * Never speaks on every internal event, transcript, snapshot, or low-level click.
 */
class ResponsePolicyEngine(
    private val ttsManager: TextToSpeechManager,
) {
    @Volatile
    var spokenFeedbackEnabled: Boolean = true

    private var lastProgressAnnouncementMs: Long = 0L

    fun speak(text: String, bypassFeedbackSetting: Boolean = false) {
        if (text.isBlank()) return
        if (!spokenFeedbackEnabled && !bypassFeedbackSetting) {
            AzaadLogger.d(AzaadLogger.TAG_STATE, "TTS suppressed (feedback disabled): \"$text\"")
            return
        }
        AzaadLogger.i(AzaadLogger.TAG_STATE, "Response [TTS]: \"$text\"")
        ttsManager.speak(text)
    }

    fun speakSessionStarted() = speak(SESSION_STARTED, bypassFeedbackSetting = true)
    fun speakSessionPaused() = speak(SESSION_PAUSED, bypassFeedbackSetting = true)
    fun speakSessionResumed() = speak(SESSION_RESUMED, bypassFeedbackSetting = true)
    fun speakSessionEnded() = speak(SESSION_ENDED, bypassFeedbackSetting = true)
    fun speakSttFailed() = speak(STT_FAILED)
    fun speakQueueFull() = speak(QUEUE_FULL)
    fun speakPendingCommandQueued() = speak(PENDING_COMMAND)

    fun maybeSpeakLongRunningProgress(taskStartMs: Long, message: String) {
        val now = System.currentTimeMillis()
        if (now - taskStartMs >= 8_000L && now - lastProgressAnnouncementMs >= 8_000L) {
            lastProgressAnnouncementMs = now
            speak(message)
        }
    }

    fun resetProgressTimer() {
        lastProgressAnnouncementMs = 0L
    }

    companion object {
        const val SESSION_STARTED = "Listening."
        const val SESSION_PAUSED = "Paused."
        const val SESSION_RESUMED = "Listening."
        const val SESSION_ENDED = "Stopped."
        const val STT_FAILED = "Couldn't understand."
        const val TARGET_NOT_FOUND = "Target not found."
        const val TARGET_AMBIGUOUS = "Multiple matches. Which one?"
        const val ACTION_UNSUPPORTED = "Action unavailable."
        const val CONFIRMATION_REQUIRED = "Continue?"
        const val TASK_COMPLETED = "Done."
        const val TASK_FAILED = "Failed."
        const val PENDING_COMMAND = "Queued."
        const val QUEUE_FULL = "Busy. Please repeat."
        const val UNSUPPORTED_CONTENT_READING = "Screen reading isn't supported yet."
    }
}
