package com.azaad.app.runtime

/**
 * Output of the VoiceProcessingEngine representing finalized user speech.
 */
data class FinalTranscript(
    val text: String,
    val isFinal: Boolean = true,
    val timestampMs: Long = System.currentTimeMillis(),
    val source: String = "STT",
)
