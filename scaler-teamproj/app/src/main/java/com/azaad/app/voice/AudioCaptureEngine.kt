package com.azaad.app.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Manages a single continuous AudioRecord capture session across utterances.
 * Never recreates AudioRecord per utterance; falls back to supported source/sample rate
 * and resamples locally to 16 kHz if required.
 */
class AudioCaptureEngine(
    private val context: Context,
    private val onPcmFrame16k: (ShortArray, Int) -> Unit,
    private val onCaptureInterrupted: (String) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var captureJob: Job? = null
    private var actualSampleRateHz: Int = TARGET_SAMPLE_RATE

    @Volatile
    var isRunning: Boolean = false
        private set

    /** Which audio device is currently being used for capture. */
    @Volatile
    var activeInputDevice: String = "built-in mic"
        private set

    data class StartResult(
        val success: Boolean,
        val errorMessage: String? = null,
    )

    @SuppressLint("MissingPermission")
    fun start(): StartResult {
        if (isRunning && audioRecord != null) {
            return StartResult(true)
        }
        stop()

        val candidates = listOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION to 16_000,
            MediaRecorder.AudioSource.MIC to 16_000,
            MediaRecorder.AudioSource.VOICE_RECOGNITION to 44_100,
            MediaRecorder.AudioSource.MIC to 44_100,
        )

        var initializedRecord: AudioRecord? = null
        var chosenRate = TARGET_SAMPLE_RATE
        var chosenBufferBytes = 0

        for ((source, rate) in candidates) {
            val minBuf = AudioRecord.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuf <= 0) continue

            val bufferBytes = (minBuf * 4).coerceAtLeast(rate / 5 * 2)
            val record = runCatching {
                AudioRecord(
                    source,
                    rate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes,
                )
            }.getOrNull()

            if (record != null && record.state == AudioRecord.STATE_INITIALIZED) {
                initializedRecord = record
                chosenRate = rate
                chosenBufferBytes = bufferBytes
                break
            } else {
                runCatching { record?.release() }
            }
        }

        if (initializedRecord == null) {
            return StartResult(false, "Unable to initialize device microphone audio capture.")
        }

        actualSampleRateHz = chosenRate
        audioRecord = initializedRecord

        // Prefer external headset/earphone mic over built-in mic
        preferHeadsetMic(initializedRecord)

        if (AcousticEchoCanceler.isAvailable()) {
            echoCanceler = runCatching {
                AcousticEchoCanceler.create(initializedRecord.audioSessionId)?.apply {
                    enabled = true
                }
            }.getOrNull()
        }

        return try {
            initializedRecord.startRecording()
            if (initializedRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                stop()
                return StartResult(false, "Microphone recording could not start.")
            }
            isRunning = true
            startReadLoop(initializedRecord, chosenRate, (chosenBufferBytes / 2).coerceAtLeast(1024))
            StartResult(true)
        } catch (e: Exception) {
            stop()
            StartResult(false, "Microphone start failed: ${e.message ?: "unknown error"}")
        }
    }

    private fun startReadLoop(record: AudioRecord, sourceRateHz: Int, frameSizeShorts: Int) {
        captureJob = scope.launch {
            val readBuffer = ShortArray(frameSizeShorts)
            var zeroReads = 0
            while (isActive && isRunning) {
                val readCount = try {
                    record.read(readBuffer, 0, readBuffer.size)
                } catch (_: Exception) {
                    isRunning = false
                    onCaptureInterrupted("Microphone capture was interrupted.")
                    break
                }

                if (readCount < 0) {
                    isRunning = false
                    onCaptureInterrupted("Microphone became unavailable (code $readCount).")
                    break
                }

                if (readCount == 0) {
                    zeroReads++
                    if (zeroReads > 100) {
                        isRunning = false
                        onCaptureInterrupted("Microphone input stream stalled.")
                        break
                    }
                    continue
                }
                zeroReads = 0

                if (sourceRateHz == TARGET_SAMPLE_RATE) {
                    onPcmFrame16k(readBuffer, readCount)
                } else {
                    val resampled = resampleTo16k(readBuffer, readCount, sourceRateHz)
                    onPcmFrame16k(resampled, resampled.size)
                }
            }
        }
    }

    fun stop() {
        isRunning = false
        captureJob?.cancel()
        captureJob = null
        runCatching { echoCanceler?.release() }
        echoCanceler = null
        audioRecord?.let { record ->
            runCatching {
                if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    record.stop()
                }
            }
            runCatching { record.release() }
        }
        audioRecord = null
    }

    private fun resampleTo16k(input: ShortArray, length: Int, sourceRateHz: Int): ShortArray {
        if (length <= 1 || sourceRateHz == TARGET_SAMPLE_RATE) {
            return input.copyOf(length)
        }
        val ratio = sourceRateHz.toDouble() / TARGET_SAMPLE_RATE.toDouble()
        val outputLength = (length / ratio).roundToInt().coerceAtLeast(1)
        val output = ShortArray(outputLength)
        for (i in 0 until outputLength) {
            val srcPos = i * ratio
            val idx = srcPos.toInt().coerceIn(0, length - 1)
            val nextIdx = (idx + 1).coerceIn(0, length - 1)
            val frac = srcPos - idx
            val sample = input[idx] * (1.0 - frac) + input[nextIdx] * frac
            output[i] = sample.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return output
    }

    /**
     * Detects connected headset/earphone mic and routes audio capture through it.
     * Priority: wired headset > USB headset > Bluetooth SCO > built-in mic.
     */
    private fun preferHeadsetMic(record: AudioRecord) {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val inputDevices = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)

        // Priority order for external mics
        val preferredTypes = listOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,       // 3.5mm headset with mic
            AudioDeviceInfo.TYPE_USB_HEADSET,          // USB-C headset with mic
            AudioDeviceInfo.TYPE_USB_DEVICE,           // USB audio device
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,        // Bluetooth headset (call mode)
            AudioDeviceInfo.TYPE_BLE_HEADSET,          // BLE headset
        )

        for (type in preferredTypes) {
            val device = inputDevices.firstOrNull { it.type == type && it.isSource }
            if (device != null) {
                val success = record.setPreferredDevice(device)
                if (success) {
                    activeInputDevice = when (type) {
                        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired headset mic"
                        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> "USB headset mic"
                        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "bluetooth headset mic"
                        AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE headset mic"
                        else -> "external mic"
                    }
                    return
                }
            }
        }

        // No external mic found — use built-in
        activeInputDevice = "built-in mic"
    }

    companion object {
        const val TARGET_SAMPLE_RATE = 16_000
    }
}
