package com.azaad.app.voice

import com.azaad.app.ai.InterpretationStatus
import com.azaad.app.ai.WorkflowId
import com.azaad.app.core.ResponsePolicyEngine
import com.azaad.app.data.remote.OpenAiDirectApi
import com.azaad.app.data.remote.SupabaseClient
import com.azaad.app.data.remote.SupabaseConfig
import com.azaad.app.data.remote.SupabaseFunctionsApi
import com.azaad.app.data.remote.SupabaseRestApi
import com.azaad.app.data.remote.UserPreferencesDto
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class VoiceAndSupabaseTest {
    @Test
    fun `wav encoder writes valid RIFF WAVE PCM header`() {
        val samples = ShortArray(160) { 1000 }
        val wav = AudioEncoder.encodePcm16MonoToWav(samples, 16_000)
        assertEquals("RIFF", String(wav.copyOfRange(0, 4), Charsets.US_ASCII))
        assertEquals("WAVE", String(wav.copyOfRange(8, 12), Charsets.US_ASCII))
        assertEquals(44 + samples.size * 2, wav.size)
    }

    @Test
    fun `vad finalizes utterance after configured 1s silence duration and trims excess silence`() {
        val vad = VoiceActivityDetector(
            sampleRateHz = 16_000,
            preRollMs = 300,
            minSpeechDurationMs = 250,
            silenceThresholdMs = 1_000,
        )
        val frameSize = 1600 // 100 ms per frame
        val loudFrame = ShortArray(frameSize) { idx ->
            (8000.0 * sin(2.0 * Math.PI * 440.0 * idx / 16_000.0)).toInt().toShort()
        }
        val silentFrame = ShortArray(frameSize) { 0 }

        repeat(5) {
            vad.processFrame(loudFrame)
        }
        var finalized: VoiceActivityDetector.Event.UtteranceFinalized? = null
        repeat(12) {
            val ev = vad.processFrame(silentFrame)
            if (ev is VoiceActivityDetector.Event.UtteranceFinalized) {
                finalized = ev
            }
        }
        assertNotNull(finalized)
        // 500 ms speech + ~250 ms kept trailing silence (excess trailing silence trimmed)
        assertTrue(finalized!!.pcmSamples.size <= 16_000 * 1)
    }

    @Test
    fun `vad manual flush finalizes active speech without waiting for silence`() {
        val vad = VoiceActivityDetector(
            sampleRateHz = 16_000,
            preRollMs = 300,
            minSpeechDurationMs = 250,
            silenceThresholdMs = 3_500,
        )
        val frameSize = 1600 // 100 ms
        val loudFrame = ShortArray(frameSize) { idx ->
            (8000.0 * sin(2.0 * Math.PI * 440.0 * idx / 16_000.0)).toInt().toShort()
        }
        repeat(4) { vad.processFrame(loudFrame) }
        val manual = vad.forceFinalizeCurrentUtterance()
        assertNotNull(manual)
        assertTrue(manual!!.pcmSamples.size >= 1600 * 4)
    }

    @Test
    fun `vad auto-finalizes after 1s pause despite moderate speaker noise and brief click`() {
        val vad = VoiceActivityDetector(
            sampleRateHz = 16_000,
            preRollMs = 300,
            minSpeechDurationMs = 250,
            silenceThresholdMs = 1_000,
        )
        val frameSize = 1600 // 100 ms
        val loudSpeech = ShortArray(frameSize) { idx ->
            (8000.0 * sin(2.0 * Math.PI * 440.0 * idx / 16_000.0)).toInt().toShort()
        }
        // ~420 RMS steady background speaker / room noise
        val backgroundNoise = ShortArray(frameSize) { idx ->
            (600.0 * sin(2.0 * Math.PI * 220.0 * idx / 16_000.0)).toInt().toShort()
        }
        // Short 20 ms transient spike (< 80 ms hysteresis) should not reset pause timer
        val shortClick = ShortArray(320) { idx ->
            (3000.0 * sin(2.0 * Math.PI * 800.0 * idx / 16_000.0)).toInt().toShort()
        }

        repeat(5) { vad.processFrame(loudSpeech) }

        var finalized: VoiceActivityDetector.Event.UtteranceFinalized? = null
        repeat(4) {
            vad.processFrame(backgroundNoise)?.let { finalized = it as VoiceActivityDetector.Event.UtteranceFinalized }
        }
        vad.processFrame(shortClick)?.let { finalized = it as VoiceActivityDetector.Event.UtteranceFinalized }
        repeat(8) {
            vad.processFrame(backgroundNoise)?.let { finalized = it as VoiceActivityDetector.Event.UtteranceFinalized }
        }

        assertNotNull(finalized)
    }

    @Test
    fun `response policy respects spoken feedback setting unless lifecycle critical`() {
        val tts = mockk<TextToSpeechManager>(relaxed = true)
        val engine = ResponsePolicyEngine(tts)
        engine.spokenFeedbackEnabled = false

        engine.speak("Normal status update")
        verify(exactly = 0) { tts.speak("Normal status update") }

        engine.speakSessionStarted()
        verify(exactly = 1) { tts.speak(ResponsePolicyEngine.SESSION_STARTED) }
    }

    @Test
    fun `direct openai client transcribes audio and interprets commands`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val api = OpenAiDirectApi(baseUrl = server.url("/").toString().trimEnd('/'))

            // Missing key returns typed config error without network call
            val missing = api.transcribeAudio("", ByteArray(44))
            assertTrue(missing.isSuccess)
            assertFalse(missing.getOrNull()!!.success)
            assertEquals("OPENAI_CONFIGURATION_MISSING", missing.getOrNull()!!.errorCode)

            // Valid transcription response
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"text":"Open Chrome and search for React documentation."}"""),
            )
            val wav = AudioEncoder.encodePcm16MonoToWav(ShortArray(160) { 100 }, 16_000)
            val stt = api.transcribeAudio("sk-test", wav)
            assertTrue(stt.isSuccess)
            assertTrue(stt.getOrNull()!!.success)
            assertEquals("Open Chrome and search for React documentation.", stt.getOrNull()!!.transcript)

            // Fallback retry when OpenAI rejects singular 'language' for gpt-transcribe
            server.enqueue(
                MockResponse()
                    .setResponseCode(400)
                    .setBody("""{"error":{"message":"Unknown parameter: 'language'. Use 'languages' instead."}}"""),
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"text":"Open Chrome"}"""),
            )
            val fallbackStt = api.transcribeAudio("sk-test", wav)
            assertTrue(fallbackStt.isSuccess)
            assertTrue(fallbackStt.getOrNull()!!.success)
            assertEquals("Open Chrome", fallbackStt.getOrNull()!!.transcript)

            // Valid Responses API JSON schema output
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """{"output_text":"{\"status\":\"PARSED\",\"workflowRequests\":[{\"workflowId\":\"OPEN_APP\",\"application\":\"CHROME\",\"targetName\":null,\"literalPayload\":null,\"direction\":null,\"ordinal\":null}],\"clarification\":null}"}""",
                    ),
            )
            val interp = api.interpretCommand("sk-test", "Open my browser", null)
            assertTrue(interp.isSuccess)
            assertEquals(InterpretationStatus.PARSED, interp.getOrNull()!!.status)
            assertEquals(WorkflowId.OPEN_APP, interp.getOrNull()!!.workflowRequests.single().workflowId)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `supabase rest and functions apis map responses and handle errors`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val client = SupabaseClient(
                SupabaseConfig(
                    url = server.url("/").toString().trimEnd('/'),
                    publishableKey = "test-publishable-key",
                ),
            )
            val restApi = SupabaseRestApi(client)
            val functionsApi = SupabaseFunctionsApi(client)

            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""[{"user_id":"u1","input_language":"en","response_language":"en","theme":"dark","tts_speed":1.1,"silence_threshold_ms":3500,"spoken_feedback":true,"chrome_enabled":true,"settings_enabled":true,"files_enabled":true,"whatsapp_enabled":true}]"""),
            )
            val prefs = restApi.getUserPreferences("jwt-token", "u1")
            assertTrue(prefs.isSuccess)
            assertEquals("dark", prefs.getOrNull()?.theme)

            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"supabase":"REACHABLE","sttConfiguration":"CONFIGURED","aiConfiguration":"CONFIGURED"}"""),
            )
            val health = functionsApi.healthCheck("jwt-token")
            assertTrue(health.isSuccess)
            assertEquals("CONFIGURED", health.getOrNull()?.sttConfiguration)

            server.enqueue(MockResponse().setResponseCode(500).setBody("""{"message":"error"}"""))
            val failedUpsert = restApi.upsertUserPreferences(
                "jwt-token",
                UserPreferencesDto(userId = "u1"),
            )
            assertTrue(failedUpsert.isFailure)
        } finally {
            server.shutdown()
        }
    }
}
