package com.azaad.app.services

import android.content.Context

/**
 * Backward compatibility alias for [VoiceSessionService].
 * Ensures existing intents, actions, and tests continue to work seamlessly.
 */
class VoiceCaptureForegroundService : VoiceSessionService() {
    companion object {
        const val CHANNEL_ID = VoiceSessionService.CHANNEL_ID
        const val NOTIFICATION_ID = VoiceSessionService.NOTIFICATION_ID

        const val ACTION_START = VoiceSessionService.ACTION_START
        const val ACTION_FLUSH_UTTERANCE = VoiceSessionService.ACTION_FLUSH_UTTERANCE
        const val ACTION_PAUSE = VoiceSessionService.ACTION_PAUSE
        const val ACTION_RESUME = VoiceSessionService.ACTION_RESUME
        const val ACTION_STANDBY = VoiceSessionService.ACTION_STANDBY
        const val ACTION_WAKE = VoiceSessionService.ACTION_WAKE
        const val ACTION_END = VoiceSessionService.ACTION_END

        fun updateNotification(context: Context) {
            VoiceSessionService.updateNotification(context)
        }

        fun buildNotification(context: Context) = VoiceSessionService.buildNotification(context)
    }
}
