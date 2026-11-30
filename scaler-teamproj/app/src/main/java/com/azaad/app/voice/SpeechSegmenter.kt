package com.azaad.app.voice

import com.azaad.app.core.AzaadLogger
import com.azaad.app.core.MicState
import com.azaad.app.core.SessionState
import com.azaad.app.core.StateController

/**
 * Routes live 16 kHz PCM frames into VoiceActivityDetector.
 * Discards frames while TTS is speaking (MicState.DISCARDING_TTS_AUDIO) without closing AudioRecord.
 * When a headset mic is active, frames are NOT discarded — if voice is detected during TTS,
 * onBargeIn is invoked to stop TTS and process the user's speech (interrupt).
 */
class SpeechSegmenter(
    private val stateController: StateController,
    private val vad: VoiceActivityDetector,
    private val onSegmentReady: (ByteArray, Boolean) -> Unit,
) {
    /**
     * Called when user speaks while TTS is playing with headset mic active.
     * Should stop TTS playback so user's command takes priority.
     */
    var onBargeIn: (() -> Unit)? = null
    private var bargeInTriggeredForUtterance = false

    fun updateSilenceThresholdMs(ms: Int) {
        vad.updateSilenceThresholdMs(ms)
    }

    fun reset() {
        bargeInTriggeredForUtterance = false
        vad.reset()
    }

    fun onPcmFrame(samples: ShortArray, length: Int) {
        val current = stateController.state.value
        if (current.sessionState != SessionState.ACTIVE) return
        if (current.micState == MicState.DISCARDING_TTS_AUDIO) {
            // Continue consuming frames from AudioRecord while discarding TTS self-audio.
            return
        }
        if (current.micState != MicState.CAPTURING) return

        val event = vad.processFrame(samples, length)
        if (!bargeInTriggeredForUtterance && vad.isConfirmedSpeech()) {
            bargeInTriggeredForUtterance = true
            onBargeIn?.invoke()
        } else if (!vad.isSpeechActive()) {
            bargeInTriggeredForUtterance = false
        }

        if (event is VoiceActivityDetector.Event.UtteranceFinalized) {
            bargeInTriggeredForUtterance = false
            dispatchUtterance(event)
        }
    }

    fun flushCurrentUtterance(): Boolean {
        val current = stateController.state.value
        if (current.sessionState != SessionState.ACTIVE) return false
        val event = vad.forceFinalizeCurrentUtterance() ?: return false
        dispatchUtterance(event)
        return true
    }

    private fun dispatchUtterance(event: VoiceActivityDetector.Event.UtteranceFinalized) {
        val durationMs = (event.pcmSamples.size * 1000L) / 16_000L
        val reason = if (event.hitMaxDuration) "max-duration" else "silence-pause"
        AzaadLogger.logSpeechInput("Utterance finalized ($reason)", durationMs)
        val wavBytes = AudioEncoder.encodePcm16MonoToWav(event.pcmSamples)
        event.pcmSamples.fill(0)
        onSegmentReady(wavBytes, event.hitMaxDuration)
    }
}
