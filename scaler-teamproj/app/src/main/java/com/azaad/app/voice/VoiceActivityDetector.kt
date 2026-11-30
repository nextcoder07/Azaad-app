package com.azaad.app.voice

import kotlin.math.sqrt

/**
 * High-performance adaptive energy-based Voice Activity Detector with zero primitive boxing.
 * Operates entirely on primitive ShortArray buffers using System.arraycopy to eliminate
 * GC allocation pressure in the audio streaming loop (16,000 samples/sec).
 */
class VoiceActivityDetector(
    private val sampleRateHz: Int = 16_000,
    private val preRollMs: Int = 300,
    private val minSpeechDurationMs: Int = 250,
    silenceThresholdMs: Int = 600,
    private val maxUtteranceDurationMs: Int = 45_000,
) {
    sealed class Event {
        data class UtteranceFinalized(
            val pcmSamples: ShortArray,
            val hitMaxDuration: Boolean,
        ) : Event()
    }

    @Volatile
    private var endOfUtteranceSilenceMs: Int = silenceThresholdMs.coerceIn(350, 3000)

    private val preRollMaxSamples = (sampleRateHz * preRollMs) / 1000
    private val minSpeechSamples = (sampleRateHz * minSpeechDurationMs) / 1000
    private val maxUtteranceSamples = (sampleRateHz * maxUtteranceDurationMs) / 1000
    private val trailingSilenceKeepSamples = (sampleRateHz * 200) / 1000

    // Circular pre-roll buffer without object allocations
    private val preRollBuffer = ShortArray(preRollMaxSamples)
    private var preRollHead = 0
    private var preRollCount = 0

    // Dynamic primitive buffer for in-progress utterance
    private var utteranceBuffer = ShortArray(sampleRateHz * 8)
    private var utteranceCount = 0

    private var noiseFloorRms = 120.0
    private var speechEnvelopeRms = 0.0
    private var inSpeech = false
    private var voicedSampleCount = 0
    private var voicedStreakSamples = 0
    private var silentSampleCount = 0
    private val resumeSpeechSamples = (sampleRateHz * 80) / 1000

    fun updateSilenceThresholdMs(ms: Int) {
        endOfUtteranceSilenceMs = ms.coerceIn(350, 3000)
    }

    @Synchronized
    fun isSpeechActive(): Boolean = inSpeech

    @Synchronized
    fun isConfirmedSpeech(): Boolean = inSpeech && voicedSampleCount >= minSpeechSamples

    @Synchronized
    fun reset() {
        preRollHead = 0
        preRollCount = 0
        utteranceCount = 0
        noiseFloorRms = 120.0
        speechEnvelopeRms = 0.0
        inSpeech = false
        voicedSampleCount = 0
        voicedStreakSamples = 0
        silentSampleCount = 0
    }

    /**
     * Manually finalizes the in-progress spoken instruction immediately so the user
     * does not have to wait for the silence timeout.
     */
    @Synchronized
    fun forceFinalizeCurrentUtterance(): Event.UtteranceFinalized? {
        val minManualSamples = (sampleRateHz * 150) / 1000 // at least 150 ms audio
        if (inSpeech && utteranceCount >= minManualSamples) {
            val finalized = utteranceBuffer.copyOf(utteranceCount)
            resetAfterUtterance()
            return Event.UtteranceFinalized(finalized, hitMaxDuration = false)
        }
        if (preRollCount >= minManualSamples) {
            val finalized = extractPreRoll()
            preRollHead = 0
            preRollCount = 0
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

        // Adaptive early completion: if user finished a solid phrase (>500ms voiced) and dropped cleanly into noise,
        // reduce silence wait to 450ms for instantaneous command trigger.
        val effectiveSilenceMs = if (voicedSampleCount >= minSpeechSamples * 2 && rms < baseNoiseThreshold * 0.95) {
            minOf(endOfUtteranceSilenceMs, 450)
        } else {
            endOfUtteranceSilenceMs
        }
        val silenceLimitSamples = (sampleRateHz.toLong() * effectiveSilenceMs) / 1000L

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

                // Copy pre-roll samples into start of utterance buffer with zero boxing
                val preRollSamples = extractPreRoll()
                ensureUtteranceCapacity(preRollSamples.size + length)
                System.arraycopy(preRollSamples, 0, utteranceBuffer, 0, preRollSamples.size)
                utteranceCount = preRollSamples.size

                preRollHead = 0
                preRollCount = 0
            }
            return null
        }

        // Fast append frame without object allocation
        ensureUtteranceCapacity(utteranceCount + length)
        System.arraycopy(frame, 0, utteranceBuffer, utteranceCount, length)
        utteranceCount += length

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

        if (utteranceCount >= maxUtteranceSamples) {
            val finalized = utteranceBuffer.copyOf(utteranceCount)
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
            val endIndex = (utteranceCount - excessSilence).coerceAtLeast(1)
            val finalized = utteranceBuffer.copyOf(endIndex)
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

    private fun ensureUtteranceCapacity(requiredCapacity: Int) {
        if (requiredCapacity > utteranceBuffer.size) {
            var newCap = utteranceBuffer.size * 2
            while (newCap < requiredCapacity) {
                newCap *= 2
            }
            val newBuf = ShortArray(newCap)
            System.arraycopy(utteranceBuffer, 0, newBuf, 0, utteranceCount)
            utteranceBuffer = newBuf
        }
    }

    private fun resetAfterUtterance() {
        utteranceCount = 0
        speechEnvelopeRms = 0.0
        inSpeech = false
        voicedSampleCount = 0
        voicedStreakSamples = 0
        silentSampleCount = 0
    }

    private fun appendPreRoll(frame: ShortArray, length: Int) {
        for (i in 0 until length) {
            preRollBuffer[preRollHead] = frame[i]
            preRollHead = (preRollHead + 1) % preRollMaxSamples
            if (preRollCount < preRollMaxSamples) {
                preRollCount++
            }
        }
    }

    private fun extractPreRoll(): ShortArray {
        if (preRollCount == 0) return ShortArray(0)
        val result = ShortArray(preRollCount)
        val start = if (preRollCount < preRollMaxSamples) 0 else preRollHead
        for (i in 0 until preRollCount) {
            val idx = (start + i) % preRollMaxSamples
            result[i] = preRollBuffer[idx]
        }
        return result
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
