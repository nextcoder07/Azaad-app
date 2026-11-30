package com.azaad.app.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.azaad.app.core.MicState
import com.azaad.app.core.SessionState
import com.azaad.app.core.StateController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.UUID

class TextToSpeechManager(
    context: Context,
    private val stateController: StateController,
) {
    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null

    /**
     * When set, called to check if an external headset mic is active.
     * If true, mic frames are NOT discarded during TTS playback (barge-in enabled).
     */
    var isHeadsetMicActive: () -> Boolean = { false }

    private val _isReady = MutableStateFlow(false)
    val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    private val _availableEnglishVoices = MutableStateFlow<List<String>>(emptyList())
    val availableEnglishVoices: StateFlow<List<String>> = _availableEnglishVoices.asStateFlow()

    private var speechSpeed: Float = 1.0f
    private var selectedVoiceName: String? = null
    private var activeUtteranceId: String? = null

    @Volatile
    private var isSpeakingNow: Boolean = false

    fun initialize() {
        if (tts != null) return
        tts = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val engine = tts ?: return@TextToSpeech
                val langResult = engine.setLanguage(Locale.US)
                val supported = langResult != TextToSpeech.LANG_MISSING_DATA &&
                    langResult != TextToSpeech.LANG_NOT_SUPPORTED

                val englishVoices = runCatching {
                    engine.voices
                        ?.filter { it.locale.language.equals("en", ignoreCase = true) }
                        ?.map { it.name }
                        ?.sorted()
                        .orEmpty()
                }.getOrDefault(emptyList())

                _availableEnglishVoices.value = englishVoices
                _isReady.value = supported || englishVoices.isNotEmpty()
                applyVoiceAndSpeed()
                stateController.updateReadiness {
                    it.copy(
                        ttsReady = _isReady.value,
                        availableEnglishVoices = englishVoices,
                    )
                }
            } else {
                _isReady.value = false
                stateController.updateReadiness { it.copy(ttsReady = false) }
            }
        }

        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                isSpeakingNow = true
                if (stateController.state.value.sessionState == SessionState.ACTIVE && !isHeadsetMicActive()) {
                    stateController.setMicState(MicState.DISCARDING_TTS_AUDIO)
                }
            }

            override fun onDone(utteranceId: String?) {
                finishUtterance(utteranceId)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                finishUtterance(utteranceId)
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                finishUtterance(utteranceId)
            }
        })
    }

    private fun finishUtterance(utteranceId: String?) {
        if (activeUtteranceId == null || activeUtteranceId == utteranceId) {
            activeUtteranceId = null
            isSpeakingNow = false
            val current = stateController.state.value
            if (current.sessionState == SessionState.ACTIVE &&
                current.micState == MicState.DISCARDING_TTS_AUDIO
            ) {
                stateController.setMicState(MicState.CAPTURING)
            }
        }
    }

    fun configure(speed: Float, voiceName: String?) {
        speechSpeed = speed.coerceIn(0.7f, 1.4f)
        selectedVoiceName = voiceName
        applyVoiceAndSpeed()
    }

    private fun applyVoiceAndSpeed() {
        val engine = tts ?: return
        engine.setSpeechRate(speechSpeed)
        val requestedName = selectedVoiceName
        if (!requestedName.isNullOrBlank()) {
            val match: Voice? = runCatching {
                engine.voices?.firstOrNull { it.name == requestedName }
            }.getOrNull()
            if (match != null) {
                engine.voice = match
            }
        }
    }

    fun speak(text: String, flushQueue: Boolean = false) {
        if (!_isReady.value || text.isBlank()) return
        val engine = tts ?: return
        val utteranceId = UUID.randomUUID().toString()
        activeUtteranceId = utteranceId
        if (stateController.state.value.sessionState == SessionState.ACTIVE && !isHeadsetMicActive()) {
            stateController.setMicState(MicState.DISCARDING_TTS_AUDIO)
        }
        val mode = if (flushQueue) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        engine.speak(text, mode, null, utteranceId)
    }

    fun isCurrentlySpeaking(): Boolean = isSpeakingNow || (tts?.isSpeaking == true)

    fun stopSpeaking() {
        activeUtteranceId = null
        isSpeakingNow = false
        tts?.stop()
        val current = stateController.state.value
        if (current.sessionState == SessionState.ACTIVE &&
            current.micState == MicState.DISCARDING_TTS_AUDIO
        ) {
            stateController.setMicState(MicState.CAPTURING)
        }
    }

    fun shutdown() {
        stopSpeaking()
        tts?.shutdown()
        tts = null
    }
}
