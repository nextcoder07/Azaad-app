package com.azaad.app.ui.components

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.azaad.app.AppContainer
import com.azaad.app.voice.AudioEncoder
import com.azaad.app.voice.SttResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Records a short English sample via AudioRecord and calls OpenAI STT directly
 * so the user can verify their API key and microphone transcription in one tap.
 */
@SuppressLint("MissingPermission")
suspend fun recordSampleAndTranscribe(
    context: Context,
    container: AppContainer,
    durationSeconds: Int = 3,
): String = withContext(Dispatchers.IO) {
    val hasMic = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.RECORD_AUDIO,
    ) == PackageManager.PERMISSION_GRANTED
    if (!hasMic) {
        return@withContext "Microphone permission is not granted yet. Grant it in Setup first."
    }

    val rate = 16_000
    val minBuf = AudioRecord.getMinBufferSize(
        rate,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
    )
    if (minBuf <= 0) return@withContext "AudioRecord is unsupported at 16 kHz on this device."

    val record = AudioRecord(
        MediaRecorder.AudioSource.VOICE_RECOGNITION,
        rate,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
        minBuf * 4,
    )
    if (record.state != AudioRecord.STATE_INITIALIZED) {
        record.release()
        return@withContext "Could not initialize microphone for speech test."
    }

    val totalSamples = rate * durationSeconds
    val buffer = ShortArray(totalSamples)
    var offset = 0
    try {
        record.startRecording()
        while (offset < totalSamples) {
            val read = record.read(buffer, offset, minOf(1024, totalSamples - offset))
            if (read <= 0) break
            offset += read
        }
    } finally {
        runCatching { record.stop() }
        runCatching { record.release() }
    }

    if (offset == 0) return@withContext "No microphone audio captured."
    val wav = AudioEncoder.encodePcm16MonoToWav(buffer.copyOf(offset), rate)
    when (val res = container.sttProvider.transcribeEnglish(wav)) {
        is SttResult.Success -> "Speech recognized: \"${res.transcript}\""
        is SttResult.Empty -> "OpenAI API key works, but no speech was detected in the $durationSeconds-second sample."
        is SttResult.Failure -> "Speech test failed (${res.failure.code}): ${res.failure.message}"
    }
}
