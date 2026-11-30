package com.azaad.app.core

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.azaad.app.accessibility.AzaadAccessibilityService
import com.azaad.app.data.auth.AuthRepository
import com.azaad.app.data.auth.LocalApiKeyStorage
import com.azaad.app.data.preferences.PreferencesRepository
import com.azaad.app.data.remote.ActivityRepository
import com.azaad.app.data.remote.OpenAiDirectApi
import com.azaad.app.execution.TaskOrchestrator
import com.azaad.app.security.SessionDataCleaner
import com.azaad.app.services.VoiceCaptureForegroundService
import com.azaad.app.voice.AudioCaptureEngine
import com.azaad.app.voice.AudioUploadQueue
import com.azaad.app.voice.SpeechSegmenter
import com.azaad.app.voice.TextToSpeechManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Central owner of voice session lifecycle: start, pause, resume, interruption, and end.
 * Microphone remains strictly OFF outside ACTIVE sessions.
 */
class SessionManager(
    private val context: Context,
    private val stateController: StateController,
    private val authRepository: AuthRepository,
    private val localApiKeyStorage: LocalApiKeyStorage,
    private val preferencesRepository: PreferencesRepository,
    private val activityRepository: ActivityRepository,
    private val openAiDirectApi: OpenAiDirectApi,
    private val audioCaptureEngine: AudioCaptureEngine,
    private val speechSegmenter: SpeechSegmenter,
    private val audioUploadQueue: AudioUploadQueue,
    private val ttsManager: TextToSpeechManager,
    private val responsePolicy: ResponsePolicyEngine,
    private val taskOrchestrator: TaskOrchestrator,
    private val sessionDataCleaner: SessionDataCleaner,
    private val commandRouter: CommandRouter,
    private val focusAndScrollController: com.azaad.app.accessibility.FocusAndScrollController? = null,
    private val contextEngine: com.azaad.app.context.ContextEngine? = null,
    private val agentOrchestrator: com.azaad.app.ai.agent.AgentOrchestrator? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun refreshLocalReadiness() {
        val micGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        val notificationsGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val accessibilityEnabled = AzaadAccessibilityService.isConnected()
        val isSignedIn = authRepository.authState.value.isSignedIn
        val hasOpenAiKey = runBlocking(Dispatchers.IO) { localApiKeyStorage.hasOpenAiApiKey() }
        val configStatus = if (hasOpenAiKey) ServiceCheckStatus.CONFIGURED else ServiceCheckStatus.UNAVAILABLE

        stateController.updateReadiness { current ->
            current.copy(
                isSignedIn = isSignedIn,
                microphoneGranted = micGranted,
                accessibilityEnabled = accessibilityEnabled,
                notificationsGranted = notificationsGranted,
                openAiKeyConfigured = hasOpenAiKey,
                sttConfiguration = configStatus,
                aiConfiguration = configStatus,
                ttsReady = ttsManager.isReady.value,
                availableEnglishVoices = ttsManager.availableEnglishVoices.value,
            )
        }
    }

    suspend fun checkRemoteHealth(): Result<Unit> {
        refreshLocalReadiness()
        val apiKey = localApiKeyStorage.getOpenAiApiKey()
        if (apiKey.isNullOrBlank()) {
            stateController.updateReadiness {
                it.copy(
                    openAiKeyConfigured = false,
                    sttConfiguration = ServiceCheckStatus.UNAVAILABLE,
                    aiConfiguration = ServiceCheckStatus.UNAVAILABLE,
                )
            }
            return Result.failure(IllegalStateException("OpenAI API key is not set."))
        }

        val check = openAiDirectApi.verifyConnection(apiKey)
        check.fold(
            onSuccess = {
                stateController.updateReadiness {
                    it.copy(
                        openAiKeyConfigured = true,
                        sttConfiguration = ServiceCheckStatus.CONFIGURED,
                        aiConfiguration = ServiceCheckStatus.CONFIGURED,
                    )
                }
            },
            onFailure = {
                stateController.updateReadiness {
                    it.copy(
                        openAiKeyConfigured = true,
                        sttConfiguration = ServiceCheckStatus.INVALID_CONFIGURATION,
                        aiConfiguration = ServiceCheckStatus.INVALID_CONFIGURATION,
                    )
                }
            },
        )
        return check
    }

    /**
     * Must only be invoked from the visible foreground Activity when the user presses Start Voice Session.
     */
    fun startSessionFromForegroundActivity(): Result<Unit> {
        refreshLocalReadiness()
        val readiness = stateController.state.value.readiness

        val blockReason: Pair<AzaadErrorCode, String>? = when {
            !readiness.isSignedIn ->
                AzaadErrorCode.AUTH_REQUIRED to "Please finish local setup before starting a voice session."
            !readiness.microphoneGranted ->
                AzaadErrorCode.MICROPHONE_PERMISSION_MISSING to "Microphone permission is required."
            !readiness.accessibilityEnabled ->
                AzaadErrorCode.ACCESSIBILITY_DISABLED to "Enable Azaad Accessibility Service in Android Settings first."
            !readiness.openAiKeyConfigured ->
                AzaadErrorCode.OPENAI_CONFIGURATION_MISSING to "Enter your OpenAI API key in Setup or Settings first."
            else -> null
        }

        if (blockReason != null) {
            val failure = AzaadFailure(
                code = blockReason.first,
                message = blockReason.second,
                retryAllowed = false,
                stopTask = true,
                canResumePendingTask = false,
            )
            stateController.setLastFailure(failure)
            return Result.failure(IllegalStateException(blockReason.second))
        }

        stateController.setSessionState(SessionState.STARTING)
        stateController.setMicState(MicState.STARTING)

        scope.launch {
            val prefs = preferencesRepository.getCurrentPreferences()
            speechSegmenter.updateSilenceThresholdMs(prefs.silenceThresholdMs)
            speechSegmenter.reset()
            ttsManager.configure(prefs.ttsSpeed, prefs.ttsVoiceName)
            responsePolicy.spokenFeedbackEnabled = prefs.spokenFeedback

            val audioResult = audioCaptureEngine.start()
            if (!audioResult.success) {
                audioCaptureEngine.stop()
                stateController.setSessionState(SessionState.ERROR)
                stateController.setMicState(MicState.OFF)
                stateController.setLastFailure(
                    AzaadFailure(
                        code = AzaadErrorCode.MICROPHONE_START_FAILED,
                        message = audioResult.errorMessage ?: "Failed to start microphone capture.",
                        retryAllowed = true,
                        stopTask = true,
                        canResumePendingTask = false,
                    ),
                )
                return@launch
            }

            val serviceIntent = Intent(context, VoiceCaptureForegroundService::class.java).apply {
                action = VoiceCaptureForegroundService.ACTION_START
            }
            val serviceStarted = runCatching {
                ContextCompat.startForegroundService(context, serviceIntent)
                true
            }.getOrDefault(false)

            if (!serviceStarted) {
                audioCaptureEngine.stop()
                stateController.setSessionState(SessionState.ERROR)
                stateController.setMicState(MicState.OFF)
                stateController.setLastFailure(
                    AzaadFailure(
                        code = AzaadErrorCode.MICROPHONE_START_FAILED,
                        message = "Unable to start microphone foreground service.",
                        retryAllowed = true,
                        stopTask = true,
                        canResumePendingTask = false,
                    ),
                )
                return@launch
            }

            audioUploadQueue.setAccepting(true)
            val localSessionId = activityRepository.startSession(stateController.state.value.activePackage)
            stateController.update {
                it.copy(
                    sessionId = localSessionId,
                    sessionState = SessionState.ACTIVE,
                    micState = MicState.CAPTURING,
                    taskState = TaskState.IDLE,
                    lastFailure = null,
                    latestOutcomeMessage = null,
                )
            }
            responsePolicy.speakSessionStarted()
        }
        return Result.success(Unit)
    }

    fun pauseSession() {
        val current = stateController.state.value.sessionState
        if (current != SessionState.ACTIVE) return

        audioCaptureEngine.stop()
        speechSegmenter.reset()
        stateController.update {
            it.copy(
                sessionState = SessionState.PAUSED,
                micState = MicState.OFF,
            )
        }
        VoiceCaptureForegroundService.updateNotification(context)
        responsePolicy.speakSessionPaused()
    }

    fun resumeSession() {
        val current = stateController.state.value.sessionState
        if (current != SessionState.PAUSED && current != SessionState.INTERRUPTED) return

        refreshLocalReadiness()
        val readiness = stateController.state.value.readiness
        if (!readiness.microphoneGranted || !readiness.accessibilityEnabled) {
            stateController.setLastFailure(
                AzaadFailure(
                    code = if (!readiness.microphoneGranted) {
                        AzaadErrorCode.MICROPHONE_PERMISSION_MISSING
                    } else {
                        AzaadErrorCode.ACCESSIBILITY_DISABLED
                    },
                    message = "Required permissions are no longer enabled. Please check Setup.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
            return
        }

        speechSegmenter.reset()
        val started = audioCaptureEngine.start()
        if (!started.success) {
            stateController.update {
                it.copy(
                    sessionState = SessionState.INTERRUPTED,
                    micState = MicState.INTERRUPTED,
                    lastFailure = AzaadFailure(
                        code = AzaadErrorCode.MICROPHONE_START_FAILED,
                        message = started.errorMessage ?: "Could not resume microphone.",
                        retryAllowed = true,
                        stopTask = false,
                        canResumePendingTask = true,
                    ),
                )
            }
            return
        }

        audioUploadQueue.setAccepting(true)
        stateController.update {
            it.copy(
                sessionState = SessionState.ACTIVE,
                micState = MicState.CAPTURING,
                lastFailure = null,
            )
        }
        VoiceCaptureForegroundService.updateNotification(context)
        responsePolicy.speakSessionResumed()
    }

    fun enterStandby() {
        val current = stateController.state.value.sessionState
        if (current != SessionState.ACTIVE) return

        speechSegmenter.reset()
        stateController.update {
            it.copy(
                sessionState = SessionState.VOICE_STANDBY,
                micState = MicState.CAPTURING,
                taskState = TaskState.IDLE,
                statusBanner = "Voice standby: Say 'Hey Azaad' or tap Wake to resume.",
            )
        }
        VoiceCaptureForegroundService.updateNotification(context)
        responsePolicy.speak("Standby.")
    }

    fun wakeFromStandby() {
        val current = stateController.state.value.sessionState
        if (current != SessionState.VOICE_STANDBY) return

        stateController.update {
            it.copy(
                sessionState = SessionState.ACTIVE,
                micState = MicState.CAPTURING,
                taskState = TaskState.IDLE,
                statusBanner = null,
            )
        }
        VoiceCaptureForegroundService.updateNotification(context)
        responsePolicy.speak("Awake.")
    }

    fun handleMicrophoneInterruption(reason: String) {
        audioCaptureEngine.stop()
        speechSegmenter.reset()
        stateController.update {
            it.copy(
                sessionState = SessionState.INTERRUPTED,
                micState = MicState.INTERRUPTED,
                lastFailure = AzaadFailure(
                    code = AzaadErrorCode.MICROPHONE_INTERRUPTED,
                    message = reason,
                    retryAllowed = true,
                    stopTask = false,
                    canResumePendingTask = true,
                ),
            )
        }
        VoiceCaptureForegroundService.updateNotification(context)
        responsePolicy.speak("Mic interrupted. Tap Resume.")
    }

    fun endSession() {
        val current = stateController.state.value.sessionState
        if (current == SessionState.IDLE || current == SessionState.ENDED) return

        val activeSessionId = stateController.state.value.sessionId
        val lastOutcome = stateController.state.value.latestOutcomeType ?: OutcomeType.SUCCESS

        stateController.setSessionState(SessionState.STOPPING)
        stateController.setMicState(MicState.STOPPING)

        audioCaptureEngine.stop()
        speechSegmenter.reset()
        focusAndScrollController?.stopContinuousScroll()
        agentOrchestrator?.cancelActive()
        contextEngine?.clearAll()
        taskOrchestrator.clearOnSessionEnd()
        sessionDataCleaner.clearAllTransientData()

        runCatching {
            context.stopService(Intent(context, VoiceCaptureForegroundService::class.java))
        }

        stateController.update {
            it.copy(
                sessionState = SessionState.ENDED,
                micState = MicState.OFF,
                taskState = TaskState.IDLE,
            )
        }
        responsePolicy.speakSessionEnded()

        scope.launch(Dispatchers.IO) {
            activityRepository.endSession(
                sessionId = activeSessionId,
                status = "COMPLETED",
                outcome = lastOutcome,
            )
        }
    }

    fun finalizeCurrentUtteranceNow(): Boolean {
        val current = stateController.state.value.sessionState
        if (current != SessionState.ACTIVE) return false
        val flushed = speechSegmenter.flushCurrentUtterance()
        if (flushed) {
            stateController.update {
                it.copy(
                    taskState = TaskState.TRANSCRIBING,
                    statusBanner = "Transcribing your instruction...",
                )
            }
        } else {
            stateController.update {
                it.copy(statusBanner = "No spoken audio buffered yet. Speak first, then tap Done Speaking.")
            }
        }
        return flushed
    }

    suspend fun handleSessionControl(action: SessionControlAction) {
        when (action) {
            SessionControlAction.END_SESSION -> endSession()
            SessionControlAction.PAUSE_SESSION -> pauseSession()
            SessionControlAction.RESUME_SESSION -> resumeSession()
            SessionControlAction.ENTER_STANDBY -> enterStandby()
            SessionControlAction.WAKE_FROM_STANDBY -> wakeFromStandby()
            SessionControlAction.CANCEL_TASK -> taskOrchestrator.cancelCurrentTask()
        }
    }

    suspend fun onTranscriptFromQueue(transcript: String) {
        commandRouter.routeTranscript(transcript)
    }
}
