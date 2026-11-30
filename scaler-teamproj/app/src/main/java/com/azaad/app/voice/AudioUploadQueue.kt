package com.azaad.app.voice

import com.azaad.app.core.AzaadErrorCode
import com.azaad.app.core.AzaadFailure
import com.azaad.app.core.AzaadLogger
import com.azaad.app.core.StateController
import com.azaad.app.core.TaskState
import com.azaad.app.security.DataTransmissionGuard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Bounded queue of at most 3 waiting finalized utterances processed serially.
 * Never drops audio silently when full.
 */
class AudioUploadQueue(
    private val stateController: StateController,
    private val speechRecognitionProvider: SpeechRecognitionProvider,
    private val onTranscriptReady: suspend (String) -> Unit,
    private val onSttFailure: suspend (AzaadFailure) -> Unit,
    private val onQueueFullRejected: () -> Unit,
    private val maxQueueCapacity: Int = 3,
    private val preSttRouteCheck: (() -> DataTransmissionGuard.SttRoute)? = null,
    private val onProtectedAudioBlocked: (() -> Unit)? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queueMutex = Mutex()
    private val pendingSegments = ArrayDeque<ByteArray>(maxQueueCapacity)
    private var workerJob: Job? = null

    @Volatile
    private var acceptUploads: Boolean = true

    fun setAccepting(accept: Boolean) {
        acceptUploads = accept
    }

    fun enqueue(wavBytes: ByteArray): Boolean {
        if (!acceptUploads) {
            wavBytes.fill(0)
            return false
        }

        // P0 Security gate: check at enqueue time before audio bytes enter the queue at all.
        // This prevents protected-screen audio from ever being stored in memory pending upload.
        val preCheck = preSttRouteCheck?.invoke()
        if (preCheck == DataTransmissionGuard.SttRoute.BLOCKED_PROTECTED) {
            AzaadLogger.w(AzaadLogger.TAG_VOICE, "STT blocked at enqueue on protected screen (audio discarded)")
            wavBytes.fill(0)
            stateController.update {
                it.copy(
                    statusBanner = "Protected screen: audio capture blocked.",
                    taskState = if (it.taskState == com.azaad.app.core.TaskState.TRANSCRIBING) com.azaad.app.core.TaskState.IDLE else it.taskState,
                )
            }
            onProtectedAudioBlocked?.invoke()
            return false
        }

        val accepted = synchronized(pendingSegments) {
            if (pendingSegments.size >= maxQueueCapacity) {
                false
            } else {
                pendingSegments.addLast(wavBytes)
                stateController.update {
                    it.copy(
                        waitingUtteranceCount = pendingSegments.size,
                        isUploadQueueFull = pendingSegments.size >= maxQueueCapacity,
                    )
                }
                true
            }
        }
        if (!accepted) {
            wavBytes.fill(0)
            stateController.update { it.copy(isUploadQueueFull = true) }
            onQueueFullRejected()
            return false
        }
        ensureWorkerRunning()
        return true
    }

    fun clearPendingAndCancel() {
        acceptUploads = false
        workerJob?.cancel()
        workerJob = null
        synchronized(pendingSegments) {
            while (pendingSegments.isNotEmpty()) {
                pendingSegments.removeFirst().fill(0)
            }
        }
        stateController.update {
            it.copy(waitingUtteranceCount = 0, isUploadQueueFull = false)
        }
    }

    private fun ensureWorkerRunning() {
        if (workerJob?.isActive == true) return
        workerJob = scope.launch {
            queueMutex.withLock {
                while (acceptUploads) {
                    val nextWav = synchronized(pendingSegments) {
                        val item = if (pendingSegments.isNotEmpty()) pendingSegments.removeFirst() else null
                        stateController.update {
                            it.copy(
                                waitingUtteranceCount = pendingSegments.size,
                                isUploadQueueFull = pendingSegments.size >= maxQueueCapacity,
                            )
                        }
                        item
                    } ?: break

                    try {
                        val route = preSttRouteCheck?.invoke() ?: DataTransmissionGuard.SttRoute.REMOTE_ALLOWED
                        if (route == DataTransmissionGuard.SttRoute.BLOCKED_PROTECTED) {
                            AzaadLogger.w(AzaadLogger.TAG_VOICE, "STT blocked on protected screen (remote audio blocked)")
                            stateController.update {
                                it.copy(
                                    statusBanner = "Protected screen: remote audio upload blocked.",
                                    taskState = if (it.taskState == TaskState.TRANSCRIBING) TaskState.IDLE else it.taskState,
                                )
                            }
                            onProtectedAudioBlocked?.invoke()
                            continue
                        }
                        val sttStartMs = System.currentTimeMillis()
                        AzaadLogger.d(AzaadLogger.TAG_VOICE, "STT upload started (${nextWav.size} bytes)")
                        when (val sttResult = speechRecognitionProvider.transcribeEnglish(nextWav)) {
                            is SttResult.Success -> {
                                val sttMs = System.currentTimeMillis() - sttStartMs
                                AzaadLogger.i(AzaadLogger.TAG_VOICE, "STT succeeded in ${sttMs}ms", "\"${sttResult.transcript}\"")
                                if (acceptUploads) {
                                    onTranscriptReady(sttResult.transcript)
                                }
                            }
                            is SttResult.Empty -> {
                                val sttMs = System.currentTimeMillis() - sttStartMs
                                AzaadLogger.d(AzaadLogger.TAG_VOICE, "STT returned empty transcript (${sttMs}ms)")
                                stateController.update {
                                    it.copy(
                                        statusBanner = null,
                                        taskState = if (it.taskState == TaskState.TRANSCRIBING) TaskState.IDLE else it.taskState,
                                    )
                                }
                            }
                            is SttResult.Failure -> {
                                val sttMs = System.currentTimeMillis() - sttStartMs
                                AzaadLogger.e(AzaadLogger.TAG_VOICE, "STT failed in ${sttMs}ms: ${sttResult.failure.code}", sttResult.failure.message)
                                stateController.update { it.copy(statusBanner = null) }
                                if (acceptUploads) {
                                    onSttFailure(sttResult.failure)
                                }
                            }
                        }
                    } finally {
                        // Clear audio buffer immediately after upload completion or failure.
                        nextWav.fill(0)
                    }
                }
            }
        }
    }
}
