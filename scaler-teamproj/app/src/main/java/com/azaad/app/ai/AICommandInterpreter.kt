package com.azaad.app.ai

import com.azaad.app.core.AzaadErrorCode
import com.azaad.app.core.AzaadFailure
import com.azaad.app.data.auth.LocalApiKeyStorage
import com.azaad.app.data.remote.OpenAiDirectApi

sealed class InterpretationOutcome {
    data class Success(val response: AIInterpretationResponse) : InterpretationOutcome()
    data class NeedsClarification(val prompt: String) : InterpretationOutcome()
    data class Failure(val failure: AzaadFailure) : InterpretationOutcome()
}

interface AICommandInterpreter {
    suspend fun interpret(
        originalTranscript: String,
        activePackage: String?,
    ): InterpretationOutcome
}

/**
 * Fallback interpreter invoked ONLY when deterministic local CommandParser returns NEEDS_INTERPRETATION.
 * Calls OpenAI Responses API directly using the user's on-device encrypted API key.
 * Never receives accessibility snapshots, node IDs, screenshots, webpage content, or field values.
 */
class DirectOpenAiCommandInterpreter(
    private val localApiKeyStorage: LocalApiKeyStorage,
    private val openAiDirectApi: OpenAiDirectApi,
    private val validator: StructuredOutputValidator,
) : AICommandInterpreter {

    override suspend fun interpret(
        originalTranscript: String,
        activePackage: String?,
    ): InterpretationOutcome {
        val apiKey = localApiKeyStorage.getOpenAiApiKey()
            ?: return InterpretationOutcome.Failure(
                AzaadFailure(
                    code = AzaadErrorCode.OPENAI_CONFIGURATION_MISSING,
                    message = "OpenAI API key is not configured. Add it in Setup or Settings.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )

        val result = openAiDirectApi.interpretCommand(
            apiKey = apiKey,
            transcript = originalTranscript,
            activePackage = activePackage,
        )
        val raw = result.getOrElse { err ->
            return InterpretationOutcome.Failure(
                AzaadFailure(
                    code = AzaadErrorCode.AI_INTERPRETATION_FAILED,
                    message = "Command interpretation failed: ${err.message ?: "provider unavailable"}",
                    retryAllowed = true,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }

        return when (val checked = validator.validate(raw, originalTranscript)) {
            is StructuredOutputValidator.ValidationOutcome.Valid ->
                InterpretationOutcome.Success(checked.response)
            is StructuredOutputValidator.ValidationOutcome.NeedsClarification ->
                InterpretationOutcome.NeedsClarification(checked.prompt)
            is StructuredOutputValidator.ValidationOutcome.Invalid ->
                InterpretationOutcome.Failure(checked.failure)
        }
    }
}
