package com.azaad.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.azaad.app.AppContainer
import com.azaad.app.core.OutcomeType
import com.azaad.app.core.ServiceCheckStatus
import com.azaad.app.core.SessionState
import com.azaad.app.ui.components.AzaadCard
import com.azaad.app.ui.components.BadgeTone
import com.azaad.app.ui.components.ReadinessRow
import com.azaad.app.ui.components.StatusBadge

@Composable
fun HomeScreen(
    container: AppContainer,
    isWideLayout: Boolean,
    onNavigateToSetup: () -> Unit,
    onNavigateToActiveSession: () -> Unit,
    onNavigateToActivity: () -> Unit,
) {
    val runtime by container.stateController.state.collectAsState()
    val prefs by container.preferencesRepository.preferencesFlow.collectAsState(
        initial = com.azaad.app.data.preferences.UserPreferences(),
    )
    val recentEvents by container.activityRepository.recentEvents.collectAsState()
    val readiness = runtime.readiness
    val apps = container.adapterRegistry.getAvailabilityList(prefs)

    LaunchedEffect(Unit) {
        container.refreshSystemReadiness()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Voice-operated accessibility",
                    style = MaterialTheme.typography.titleLarge,
                )
                Text(
                    text = "Microphone remains off until you start a session.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            StatusBadge(
                text = when {
                    runtime.sessionState == SessionState.ACTIVE -> "Session Active"
                    readiness.canStartVoiceSession -> "Ready to start"
                    else -> "Setup needed"
                },
                tone = when {
                    runtime.sessionState == SessionState.ACTIVE -> BadgeTone.INFO
                    readiness.canStartVoiceSession -> BadgeTone.SUCCESS
                    else -> BadgeTone.WARNING
                },
            )
        }

        AzaadCard {
            Text(
                text = "Start your hands-free session",
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = "Speak naturally in English. Azaad operates supported apps using system accessibility controls.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (runtime.sessionState == SessionState.ACTIVE || runtime.sessionState == SessionState.PAUSED) {
                Button(
                    onClick = onNavigateToActiveSession,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 54.dp),
                ) {
                    Icon(Icons.Default.Mic, contentDescription = null)
                    Text("  Open Active Session")
                }
            } else if (readiness.canStartVoiceSession) {
                Button(
                    onClick = {
                        val started = container.sessionManager.startSessionFromForegroundActivity()
                        if (started.isSuccess) {
                            onNavigateToActiveSession()
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 54.dp),
                ) {
                    Icon(Icons.Default.Mic, contentDescription = null)
                    Text("  START VOICE SESSION")
                }
            } else {
                Button(
                    onClick = onNavigateToSetup,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 54.dp),
                ) {
                    Text("COMPLETE SETUP FIRST")
                }
            }
            if (runtime.lastFailure != null) {
                Text(
                    text = runtime.lastFailure?.message.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        val readinessCard: @Composable (Modifier) -> Unit = { mod ->
            AzaadCard(modifier = mod) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("System readiness", style = MaterialTheme.typography.titleMedium)
                    OutlinedButton(
                        onClick = onNavigateToSetup,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Checklist")
                    }
                }
                ReadinessRow(
                    title = "Microphone",
                    statusLabel = if (readiness.microphoneGranted) "Ready" else "Missing",
                    tone = if (readiness.microphoneGranted) BadgeTone.SUCCESS else BadgeTone.ERROR,
                )
                ReadinessRow(
                    title = "Accessibility Service",
                    statusLabel = if (readiness.accessibilityEnabled) "Enabled" else "Disabled",
                    tone = if (readiness.accessibilityEnabled) BadgeTone.SUCCESS else BadgeTone.ERROR,
                )
                ReadinessRow(
                    title = "Speech recognition",
                    statusLabel = if (readiness.sttConfiguration == ServiceCheckStatus.CONFIGURED) "Configured" else "Check setup",
                    tone = if (readiness.sttConfiguration == ServiceCheckStatus.CONFIGURED) BadgeTone.SUCCESS else BadgeTone.WARNING,
                )
                ReadinessRow(
                    title = "AI interpreter",
                    statusLabel = if (readiness.aiConfiguration == ServiceCheckStatus.CONFIGURED) "Configured" else "Check setup",
                    tone = if (readiness.aiConfiguration == ServiceCheckStatus.CONFIGURED) BadgeTone.SUCCESS else BadgeTone.WARNING,
                )
                ReadinessRow(
                    title = "English TTS",
                    statusLabel = if (readiness.ttsReady) "Ready" else "Unavailable",
                    tone = if (readiness.ttsReady) BadgeTone.SUCCESS else BadgeTone.ERROR,
                )
            }
        }

        val appsCard: @Composable (Modifier) -> Unit = { mod ->
            AzaadCard(modifier = mod) {
                Text("Supported applications", style = MaterialTheme.typography.titleMedium)
                apps.forEach { app ->
                    val label = when {
                        app.isPrimary && app.isInstalled -> "Primary"
                        app.status == com.azaad.app.core.ApplicationStatus.READY -> "Supported"
                        app.status == com.azaad.app.core.ApplicationStatus.PARTIAL -> "Limited"
                        app.status == com.azaad.app.core.ApplicationStatus.NOT_INSTALLED -> "Not installed"
                        else -> "Disabled"
                    }
                    val tone = when (app.status) {
                        com.azaad.app.core.ApplicationStatus.READY -> BadgeTone.SUCCESS
                        com.azaad.app.core.ApplicationStatus.PARTIAL -> BadgeTone.INFO
                        com.azaad.app.core.ApplicationStatus.NOT_INSTALLED -> BadgeTone.WARNING
                        com.azaad.app.core.ApplicationStatus.UNAVAILABLE -> BadgeTone.NEUTRAL
                    }
                    ReadinessRow(
                        title = app.displayName,
                        statusLabel = label,
                        tone = tone,
                    )
                }
            }
        }

        if (isWideLayout) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                readinessCard(Modifier.weight(1f))
                appsCard(Modifier.weight(1f))
            }
        } else {
            readinessCard(Modifier)
            appsCard(Modifier)
        }

        AzaadCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Recent activity", style = MaterialTheme.typography.titleMedium)
                OutlinedButton(
                    onClick = onNavigateToActivity,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("View all")
                }
            }
            val topThree = recentEvents.take(3)
            if (topThree.isEmpty()) {
                Text(
                    text = "No operations recorded yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                topThree.forEach { item ->
                    val tone = when (item.outcome) {
                        OutcomeType.SUCCESS -> BadgeTone.SUCCESS
                        OutcomeType.FAILED -> BadgeTone.ERROR
                        OutcomeType.UNKNOWN -> BadgeTone.WARNING
                        OutcomeType.CANCELLED, OutcomeType.INTERRUPTED -> BadgeTone.NEUTRAL
                    }
                    ReadinessRow(
                        title = "${item.workflowId ?: item.operation}",
                        statusLabel = item.outcome.name,
                        tone = tone,
                    )
                }
            }
        }
    }
}
