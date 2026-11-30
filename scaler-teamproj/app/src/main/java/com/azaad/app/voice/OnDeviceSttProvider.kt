package com.azaad.app.voice

import android.content.Context
import android.os.Build
import android.speech.SpeechRecognizer
import com.azaad.app.core.AzaadErrorCode
import com.azaad.app.core.AzaadFailure

/**
 * Checks platform capability for on-device Android speech recognition.
 * Honest capability boundary: Android's SpeechRecognizer cannot decode arbitrary
 * pre-recorded byte arrays offline below API 33 without dedicated audio-source routing,
 * so this reports true availability cleanly rather than simulating local STT.
 */
class OnDeviceSttProvider(
    private val context: Context,
) : SpeechRecognitionProvider {

    fun isAvailable(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)
        } else {
            false
        }
    }

    override suspend fun transcribeEnglish(wavBytes: ByteArray): SttResult {
        return SttResult.Failure(
            AzaadFailure(
                code = AzaadErrorCode.STT_FAILED,
                message = "On-device PCM buffer transcription is not available on this device.",
                retryAllowed = false,
                stopTask = true,
                canResumePendingTask = false,
            ),
        )
    }
}
