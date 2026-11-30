package com.azaad.app.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.azaad.app.AzaadApplication
import com.azaad.app.MainActivity
import com.azaad.app.R
import com.azaad.app.core.MicState
import com.azaad.app.core.SessionState

/**
 * VoiceSessionService (Android Component 2):
 * Owns microphone capture, VAD, STT connection, session notification, and voice lifecycle.
 * Runs independently of MainActivity: MainActivity can close without owning or terminating the voice session.
 *
 * Runs as a foreground service with FOREGROUND_SERVICE_TYPE_MICROPHONE.
 */
open class VoiceSessionService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as? AzaadApplication)?.container
        when (intent?.action) {
            ACTION_FLUSH_UTTERANCE -> {
                container?.sessionManager?.finalizeCurrentUtteranceNow()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                container?.sessionManager?.pauseSession()
                return START_NOT_STICKY
            }
            ACTION_RESUME -> {
                container?.sessionManager?.resumeSession()
                return START_NOT_STICKY
            }
            ACTION_STANDBY -> {
                container?.sessionManager?.enterStandby()
                return START_NOT_STICKY
            }
            ACTION_WAKE -> {
                container?.sessionManager?.wakeFromStandby()
                return START_NOT_STICKY
            }
            ACTION_END -> {
                container?.sessionManager?.endSession()
                stopSelf()
                return START_NOT_STICKY
            }
        }

        ensureNotificationChannel()
        val notification = buildNotification(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        container?.runtime?.interactionCoordinator?.reportVoiceServiceStatus(
            running = true,
            micState = container.stateController.state.value.micState,
        )
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        val container = (application as? AzaadApplication)?.container
        container?.runtime?.interactionCoordinator?.reportVoiceServiceStatus(
            running = false,
            micState = MicState.OFF,
        )
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val existing = manager.getNotificationChannel(CHANNEL_ID)
            if (existing == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.notification_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = getString(R.string.notification_channel_description)
                    setShowBadge(false)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    companion object {
        const val CHANNEL_ID = "azaad_voice_session_channel"
        const val NOTIFICATION_ID = 4102

        const val ACTION_START = "com.azaad.app.action.START_VOICE_SESSION"
        const val ACTION_FLUSH_UTTERANCE = "com.azaad.app.action.FLUSH_UTTERANCE"
        const val ACTION_PAUSE = "com.azaad.app.action.PAUSE_VOICE_SESSION"
        const val ACTION_RESUME = "com.azaad.app.action.RESUME_VOICE_SESSION"
        const val ACTION_STANDBY = "com.azaad.app.action.STANDBY_VOICE_SESSION"
        const val ACTION_WAKE = "com.azaad.app.action.WAKE_VOICE_SESSION"
        const val ACTION_END = "com.azaad.app.action.END_VOICE_SESSION"

        fun updateNotification(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.notify(NOTIFICATION_ID, buildNotification(context))
        }

        fun buildNotification(context: Context): Notification {
            val app = context.applicationContext as? AzaadApplication
            val runtime = app?.container?.stateController?.state?.value
            val sessionState = runtime?.sessionState ?: SessionState.ACTIVE
            val micState = runtime?.micState ?: MicState.CAPTURING

            val title = when (sessionState) {
                SessionState.VOICE_STANDBY -> "Azaad in standby"
                SessionState.PAUSED -> "Azaad listening paused"
                SessionState.INTERRUPTED -> "Azaad microphone interrupted"
                else -> "Azaad voice session active"
            }
            val subtitle = buildString {
                append(
                    when {
                        sessionState == SessionState.VOICE_STANDBY -> "Listening for 'Hey Azaad'"
                        micState == MicState.CAPTURING -> "Listening in English"
                        micState == MicState.DISCARDING_TTS_AUDIO -> "Speaking response"
                        micState == MicState.INTERRUPTED -> "Microphone interrupted"
                        else -> "Microphone off"
                    },
                )
                runtime?.activeAppName?.let {
                    append(" • ")
                    append(it)
                }
            }

            val openAppIntent = PendingIntent.getActivity(
                context,
                100,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_mic_notification)
                .setContentTitle(title)
                .setContentText(subtitle)
                .setContentIntent(openAppIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)

            when (sessionState) {
                SessionState.VOICE_STANDBY -> {
                    val wakeIntent = PendingIntent.getService(
                        context,
                        105,
                        Intent(context, VoiceSessionService::class.java).apply {
                            action = ACTION_WAKE
                        },
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    )
                    builder.addAction(0, "Wake", wakeIntent)
                }
                SessionState.PAUSED, SessionState.INTERRUPTED -> {
                    val resumeIntent = PendingIntent.getService(
                        context,
                        101,
                        Intent(context, VoiceSessionService::class.java).apply {
                            action = ACTION_RESUME
                        },
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    )
                    builder.addAction(0, "Resume", resumeIntent)
                }
                else -> {
                    val pauseIntent = PendingIntent.getService(
                        context,
                        102,
                        Intent(context, VoiceSessionService::class.java).apply {
                            action = ACTION_PAUSE
                        },
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    )
                    builder.addAction(0, "Pause", pauseIntent)

                    val standbyIntent = PendingIntent.getService(
                        context,
                        106,
                        Intent(context, VoiceSessionService::class.java).apply {
                            action = ACTION_STANDBY
                        },
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    )
                    builder.addAction(0, "Standby", standbyIntent)

                    val flushIntent = PendingIntent.getService(
                        context,
                        104,
                        Intent(context, VoiceSessionService::class.java).apply {
                            action = ACTION_FLUSH_UTTERANCE
                        },
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    )
                    builder.addAction(0, "Done Speaking", flushIntent)
                }
            }

            val endIntent = PendingIntent.getService(
                context,
                103,
                Intent(context, VoiceSessionService::class.java).apply {
                    action = ACTION_END
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(0, "End Session", endIntent)

            return builder.build()
        }
    }
}
