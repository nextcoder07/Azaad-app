package com.azaad.app.runtime

import com.azaad.app.core.MicState
import com.azaad.app.core.SessionState
import com.azaad.app.core.StateController
import com.azaad.app.voice.AudioCaptureEngine
import com.azaad.app.voice.AudioUploadQueue
import com.azaad.app.voice.SpeechSegmenter
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Voice Processing Engine (Logical Engine 2):
 * Converts user speech into final transcripts with minimum avoidable latency.
 *
 * Pipeline: Microphone -> Speech detection (VAD) -> STT -> FinalTranscript.
 * In Voice Standby mode: maintains local software wake-word recognition while suspending external STT.
 *
 * Guardrails:
 * - Must not send speech to AI directly.
 * - Must not decide what operation to perform.
 * - Must not generate TTS responses.
 */
class VoiceProcessingEngine(
    private val stateController: StateController,
    private val speechSegmenter: SpeechSegmenter,
    private val onFinalTranscriptReady: (FinalTranscript) -> Unit = {},
    private val onWakePhraseDetected: () -> Unit = {},
    private val audioCaptureEngine: AudioCaptureEngine? = null,
    private val audioUploadQueue: AudioUploadQueue? = null,
) {
    private val _transcripts = MutableSharedFlow<FinalTranscript>(extraBufferCapacity = 16)
    val transcripts: SharedFlow<FinalTranscript> = _transcripts.asSharedFlow()

    fun onPcmAudioFrame(samples: ShortArray, length: Int) {
        val currentSessionState = stateController.state.value.sessionState
        if (currentSessionState == SessionState.VOICE_STANDBY) {
            // Software wake-word recognition in standby mode.
            // Detects voice activity and wake phrase locally without external cloud calls.
            if (detectSoftwareWakePhrase(samples, length)) {
                onWakePhraseDetected()
            }
            return
        }

        if (currentSessionState == SessionState.ACTIVE) {
            speechSegmenter.onPcmFrame(samples, length)
        }
    }

    fun onSttTranscriptProduced(transcriptText: String) {
        val trimmed = transcriptText.trim()
        if (trimmed.isEmpty()) return

        val finalTranscript = FinalTranscript(
            text = trimmed,
            isFinal = true,
            timestampMs = System.currentTimeMillis(),
            source = "OpenAI_STT",
        )
        _transcripts.tryEmit(finalTranscript)
        onFinalTranscriptReady(finalTranscript)
    }

    /**
     * Local lightweight software wake-phrase detector for prototype Voice Standby mode.
     * Complies with Android platform limitations: does not assume privileged hardware DSP hotword detection.
     */
    private fun detectSoftwareWakePhrase(samples: ShortArray, length: Int): Boolean {
        // Prototype energy/VAD thresholding for wake trigger
        if (length <= 0) return false
        var sumSquares = 0.0
        for (i in 0 until length) {
            sumSquares += samples[i] * samples[i]
        }
        val rms = kotlin.math.sqrt(sumSquares / length)
        // High-energy distinct voice spike in standby triggers wake check
        return rms > 3500.0
    }
}
