package com.azaad.app.core

import com.azaad.app.execution.TaskPlan
import com.azaad.app.formfill.FormFillState

enum class SessionState {
    INACTIVE,
    IDLE,
    STARTING,
    ACTIVE,
    PAUSED,
    VOICE_STANDBY,
    INTERRUPTED,
    STOPPING,
    ENDED,
    ERROR;

    val isInactive: Boolean
        get() = this == INACTIVE || this == IDLE
}

enum class MicState {
    OFF,
    STARTING,
    CAPTURING,
    DISCARDING_TTS_AUDIO,
    INTERRUPTED,
    STOPPING,
}

enum class TaskState {
    IDLE,
    TRANSCRIBING,
    CLASSIFYING,
    INTERPRETING,
    PLANNING,
    WAITING_FOR_TARGET,
    WAITING_FOR_CLARIFICATION,
    WAITING_FOR_CONFIRMATION,
    EXECUTING,
    VERIFYING,
    COMPLETED,
    FAILED,
    CANCELLED,
    UNKNOWN,
}

enum class StepState {
    QUEUED,
    READY,
    RESOLVING_TARGET,
    WAITING_FOR_CONFIRMATION,
    EXECUTING,
    VERIFYING,
    SUCCEEDED,
    FAILED,
    SKIPPED,
    CANCELLED,
    UNKNOWN,
}

enum class OutcomeType {
    SUCCESS,
    FAILED,
    UNKNOWN,
    CANCELLED,
    INTERRUPTED,
}

enum class AzaadErrorCode {
    AUTH_REQUIRED,
    SUPABASE_UNAVAILABLE,
    OPENAI_CONFIGURATION_MISSING,
    STT_FAILED,
    EMPTY_TRANSCRIPT,
    MICROPHONE_PERMISSION_MISSING,
    MICROPHONE_START_FAILED,
    MICROPHONE_INTERRUPTED,
    ACCESSIBILITY_DISABLED,
    UNSUPPORTED_APPLICATION,
    TARGET_NOT_FOUND,
    TARGET_AMBIGUOUS,
    TARGET_DISABLED,
    STALE_SNAPSHOT,
    UNSUPPORTED_ACTION,
    ACTION_REJECTED,
    POSTCONDITION_FAILED,
    POSTCONDITION_UNKNOWN,
    AI_INTERPRETATION_FAILED,
    INVALID_WORKFLOW_REQUEST,
    TASK_CANCELLED,
    TASK_INTERRUPTED,
    BACKGROUND_LAUNCH_RESTRICTED,
    DATABASE_UNAVAILABLE,
}

data class AzaadFailure(
    val code: AzaadErrorCode,
    val message: String,
    val retryAllowed: Boolean,
    val stopTask: Boolean,
    val canResumePendingTask: Boolean,
)

enum class ServiceCheckStatus {
    CHECKING,
    CONFIGURED,
    UNAVAILABLE,
    INVALID_CONFIGURATION,
}

data class SessionReadiness(
    val isSignedIn: Boolean = true,
    val microphoneGranted: Boolean = false,
    val accessibilityEnabled: Boolean = false,
    val notificationsGranted: Boolean = true,
    val openAiKeyConfigured: Boolean = false,
    val sttConfiguration: ServiceCheckStatus = ServiceCheckStatus.CHECKING,
    val aiConfiguration: ServiceCheckStatus = ServiceCheckStatus.CHECKING,
    val ttsReady: Boolean = false,
    val availableEnglishVoices: List<String> = emptyList(),
) {
    val canStartVoiceSession: Boolean
        get() = isSignedIn &&
            microphoneGranted &&
            accessibilityEnabled &&
            openAiKeyConfigured &&
            sttConfiguration == ServiceCheckStatus.CONFIGURED

    val isFullyReady: Boolean
        get() = canStartVoiceSession &&
            notificationsGranted &&
            aiConfiguration == ServiceCheckStatus.CONFIGURED &&
            ttsReady
}

enum class ApplicationStatus {
    READY,
    PARTIAL,
    NOT_INSTALLED,
    UNAVAILABLE,
}

data class ApplicationAvailability(
    val adapterId: String,
    val displayName: String,
    val packageName: String,
    val isPrimary: Boolean,
    val isEnabled: Boolean,
    val isInstalled: Boolean,
    val status: ApplicationStatus,
    val supportedOperations: List<String>,
    val knownLimitations: List<String>,
)

data class PendingConfirmation(
    val id: String,
    val prompt: String,
    val actionDescription: String,
    val stepId: String,
    val isFormDictationConfirmation: Boolean = false,
)

data class PendingClarification(
    val id: String,
    val prompt: String,
    val options: List<String>,
    val targetDescription: String?,
    val stepId: String?,
)

data class ActivityLogItem(
    val id: String,
    val sessionId: String?,
    val appPackage: String?,
    val workflowId: String?,
    val operation: String,
    val outcome: OutcomeType,
    val errorCode: String?,
    val details: String? = null,
    val durationMs: Long? = null,
    val route: String? = null,
    val createdAtIso: String,
)
