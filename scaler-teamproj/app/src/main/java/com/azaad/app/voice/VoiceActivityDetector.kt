package com.azaad.app.voice

import kotlin.math.sqrt

/**
 * Adaptive energy-based Voice Activity Detector with hysteresis.
 * Never runs a remote VAD model and never terminates the voice session on silence.
 */
class VoiceActivityDetector(
    private val sampleRateHz: Int = 16_000,
    private val preRollMs: Int = 300,
    private val minSpeechDurationMs: Int = 250,
    silenceThresholdMs: Int = 1_000,
    private val maxUtteranceDurationMs: Int = 45_000,
) {
    sealed class Event {
        data class UtteranceFinalized(
            val pcmSamples: ShortArray,
            val hitMaxDuration: Boolean,
        ) : Event()
    }

    @Volatile
    private var endOfUtteranceSilenceMs: Int = silenceThresholdMs.coerceIn(500, 5000)

    private val preRollMaxSamples = (sampleRateHz * preRollMs) / 1000
    private val minSpeechSamples = (sampleRateHz * minSpeechDurationMs) / 1000
    private val maxUtteranceSamples = (sampleRateHz * maxUtteranceDurationMs) / 1000
    private val trailingSilenceKeepSamples = (sampleRateHz * 250) / 1000

    private val preRollRing = ArrayDeque<Short>(preRollMaxSamples + 1024)
    private val utteranceSamples = ArrayList<Short>(sampleRateHz * 8)

    private var noiseFloorRms = 120.0
    private var speechEnvelopeRms = 0.0
    private var inSpeech = false
    private var voicedSampleCount = 0
    private var voicedStreakSamples = 0
    private var silentSampleCount = 0
    private val resumeSpeechSamples = (sampleRateHz * 80) / 1000

    fun updateSilenceThresholdMs(ms: Int) {
        endOfUtteranceSilenceMs = ms.coerceIn(500, 5000)
    }

    @Synchronized
    fun isSpeechActive(): Boolean = inSpeech

    @Synchronized
    fun isConfirmedSpeech(): Boolean = inSpeech && voicedSampleCount >= minSpeechSamples

    @Synchronized
    fun reset() {
        preRollRing.clear()
        utteranceSamples.clear()
        noiseFloorRms = 120.0
        speechEnvelopeRms = 0.0
        inSpeech = false
        voicedSampleCount = 0
        voicedStreakSamples = 0
        silentSampleCount = 0
    }

    /**
     * Manually finalizes the in-progress spoken instruction immediately so the user
     * does not have to wait for the 3500 ms silence timeout.
     */
    @Synchronized
    fun forceFinalizeCurrentUtterance(): Event.UtteranceFinalized? {
        val minManualSamples = (sampleRateHz * 150) / 1000 // at least 150 ms audio
        if (inSpeech && utteranceSamples.size >= minManualSamples) {
            val finalized = utteranceSamples.toShortArray()
            resetAfterUtterance()
            return Event.UtteranceFinalized(finalized, hitMaxDuration = false)
        }
        if (preRollRing.size >= minManualSamples) {
            val finalized = preRollRing.toShortArray()
            preRollRing.clear()
            resetAfterUtterance()
            return Event.UtteranceFinalized(finalized, hitMaxDuration = false)
        }
        return null
    }

    @Synchronized
    fun processFrame(frame: ShortArray, length: Int = frame.size): Event? {
        if (length <= 0) return null
        val rms = computeRms(frame, length)

        val startThreshold = (noiseFloorRms * 2.8).coerceAtLeast(320.0)
        val baseNoiseThreshold = (noiseFloorRms * 1.85).coerceAtLeast(250.0)
        val dynamicSpeechFloor = (speechEnvelopeRms * 0.22).coerceAtMost(1100.0)
        val continueThreshold = maxOf(baseNoiseThreshold, dynamicSpeechFloor)
        val silenceLimitSamples = (sampleRateHz.toLong() * endOfUtteranceSilenceMs) / 1000L

        if (!inSpeech) {
            // Smoothly adapt noise floor only during non-speech frames.
            noiseFloorRms = (noiseFloorRms * 0.94 + rms * 0.06).coerceIn(50.0, 2500.0)
            appendPreRoll(frame, length)

            if (rms >= startThreshold) {
                inSpeech = true
                voicedSampleCount = length
                voicedStreakSamples = length
                silentSampleCount = 0
                speechEnvelopeRms = rms.coerceAtLeast(startThreshold)
                utteranceSamples.clear()
                for (s in preRollRing) {
                    utteranceSamples.add(s)
                }
                preRollRing.clear()
            }
            return null
        }

        for (i in 0 until length) {
            utteranceSamples.add(frame[i])
        }

        if (rms >= continueThreshold) {
            voicedSampleCount += length
            voicedStreakSamples += length
            speechEnvelopeRms = maxOf(speechEnvelopeRms * 0.985, rms)
            if (silentSampleCount == 0 || voicedStreakSamples >= resumeSpeechSamples) {
                silentSampleCount = 0
            }
        } else {
            silentSampleCount += length
            voicedStreakSamples = 0
        }

        if (utteranceSamples.size >= maxUtteranceSamples) {
            val finalized = utteranceSamples.toShortArray()
            val hasEnoughSpeech = voicedSampleCount >= minSpeechSamples
            resetAfterUtterance()
            return if (hasEnoughSpeech) {
                Event.UtteranceFinalized(finalized, hitMaxDuration = true)
            } else {
                null
            }
        }

        if (silentSampleCount >= silenceLimitSamples) {
            val excessSilence = (silentSampleCount - trailingSilenceKeepSamples).coerceAtLeast(0)
            val endIndex = (utteranceSamples.size - excessSilence).coerceAtLeast(1)
            val finalized = utteranceSamples.subList(0, endIndex).toShortArray()
            val hasEnoughSpeech = voicedSampleCount >= minSpeechSamples
            resetAfterUtterance()
            return if (hasEnoughSpeech) {
                Event.UtteranceFinalized(finalized, hitMaxDuration = false)
            } else {
                null
            }
        }

        return null
    }

    private fun resetAfterUtterance() {
        utteranceSamples.clear()
        speechEnvelopeRms = 0.0
        inSpeech = false
        voicedSampleCount = 0
        voicedStreakSamples = 0
        silentSampleCount = 0
    }

    private fun appendPreRoll(frame: ShortArray, length: Int) {
        for (i in 0 until length) {
            if (preRollRing.size >= preRollMaxSamples) {
                preRollRing.removeFirst()
            }
            preRollRing.addLast(frame[i])
        }
    }

    private fun computeRms(frame: ShortArray, length: Int): Double {
        var sumSquares = 0.0
        for (i in 0 until length) {
            val s = frame[i].toDouble()
            sumSquares += s * s
        }
        return sqrt(sumSquares / length.toDouble())
    }
}
