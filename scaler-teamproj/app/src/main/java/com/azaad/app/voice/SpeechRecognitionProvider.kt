package com.azaad.app.voice

import com.azaad.app.core.AzaadErrorCode
import com.azaad.app.core.AzaadFailure
import com.azaad.app.data.auth.LocalApiKeyStorage
import com.azaad.app.data.remote.OpenAiDirectApi

sealed class SttResult {
    data class Success(val transcript: String) : SttResult()
    data object Empty : SttResult()
    data class Failure(val failure: AzaadFailure) : SttResult()
}

interface SpeechRecognitionProvider {
    suspend fun transcribeEnglish(wavBytes: ByteArray): SttResult
}

/**
 * Direct OpenAI speech-to-text provider using the user's on-device encrypted OpenAI API key.
 */
class OpenAiSttProvider(
    private val localApiKeyStorage: LocalApiKeyStorage,
    private val openAiDirectApi: OpenAiDirectApi,
) : SpeechRecognitionProvider {

    override suspend fun transcribeEnglish(wavBytes: ByteArray): SttResult {
        if (wavBytes.isEmpty()) return SttResult.Empty
        val apiKey = localApiKeyStorage.getOpenAiApiKey()
            ?: return SttResult.Failure(
                AzaadFailure(
                    code = AzaadErrorCode.OPENAI_CONFIGURATION_MISSING,
                    message = "OpenAI API key is not configured. Add it in Setup or Settings.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )

        val response = openAiDirectApi.transcribeAudio(apiKey, wavBytes)
        return response.fold(
            onSuccess = { body ->
                if (body.success && !body.transcript.isNullOrBlank()) {
                    SttResult.Success(body.transcript.trim())
                } else if (body.errorCode == "EMPTY_TRANSCRIPT") {
                    SttResult.Empty
                } else if (body.errorCode == "OPENAI_CONFIGURATION_MISSING") {
                    SttResult.Failure(
                        AzaadFailure(
                            code = AzaadErrorCode.OPENAI_CONFIGURATION_MISSING,
                            message = body.message ?: "OpenAI API key is missing or invalid.",
                            retryAllowed = false,
                            stopTask = true,
                            canResumePendingTask = false,
                        ),
                    )
                } else {
                    SttResult.Failure(
                        AzaadFailure(
                            code = AzaadErrorCode.STT_FAILED,
                            message = body.message ?: "I couldn't understand that. Please repeat.",
                            retryAllowed = true,
                            stopTask = false,
                            canResumePendingTask = true,
                        ),
                    )
                }
            },
            onFailure = { err ->
                SttResult.Failure(
                    AzaadFailure(
                        code = AzaadErrorCode.STT_FAILED,
                        message = "Speech recognition unavailable: ${err.message ?: "network error"}",
                        retryAllowed = true,
                        stopTask = false,
                        canResumePendingTask = true,
                    ),
                )
            },
        )
    }
}
