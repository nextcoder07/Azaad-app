package com.azaad.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.azaad.app.AppContainer
import com.azaad.app.core.MicState
import com.azaad.app.core.OutcomeType
import com.azaad.app.core.SessionState
import com.azaad.app.core.StepState
import com.azaad.app.ui.components.AzaadCard
import com.azaad.app.ui.components.BadgeTone
import com.azaad.app.ui.components.ReadinessRow
import com.azaad.app.ui.components.StatusBadge
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActiveSessionScreen(
    container: AppContainer,
    onSessionEnded: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val runtime by container.stateController.state.collectAsState()

    val sessionTone = when (runtime.sessionState) {
        SessionState.ACTIVE -> BadgeTone.SUCCESS
        SessionState.PAUSED -> BadgeTone.WARNING
        SessionState.INTERRUPTED, SessionState.ERROR -> BadgeTone.ERROR
        else -> BadgeTone.NEUTRAL
    }
    val micLabel = when (runtime.micState) {
        MicState.CAPTURING -> "Microphone capturing (English)"
        MicState.DISCARDING_TTS_AUDIO -> "Speaking response (mic audio discarded)"
        MicState.INTERRUPTED -> "Microphone interrupted"
        MicState.STARTING -> "Starting microphone"
        MicState.STOPPING -> "Stopping microphone"
        MicState.OFF -> "Microphone off"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        AzaadCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Azaad Session", style = MaterialTheme.typography.titleLarge)
                StatusBadge(runtime.sessionState.name, sessionTone)
            }
            Text(
                text = micLabel,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = "Current application: ${runtime.activeAppName ?: "Azaad"}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Task state: ${runtime.taskState.name}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (runtime.isUploadQueueFull) {
                StatusBadge("Audio queue full (${runtime.waitingUtteranceCount}/3)", BadgeTone.WARNING)
            }
        }

        if (!runtime.lastRecognizedInstruction.isNullOrBlank()) {
            AzaadCard {
                Text("Last recognized instruction", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "\"${runtime.lastRecognizedInstruction}\"",
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }

        runtime.activeFormFillState?.let { formState ->
            if (formState.isActive) {
                AzaadCard {
                    Text("Form Filling", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "Current field: ${formState.currentField?.label ?: "Field"}",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    if (!formState.pendingDictatedValue.isNullOrBlank()) {
                        Text(
                            text = "Captured value: \"${formState.pendingDictatedValue}\"",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    scope.launch {
                                        container.formFillController.onConfirmationAnswer(
                                            confirmed = true,
                                            repeatRequested = false,
                                        )
                                    }
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Confirm")
                            }
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        container.formFillController.onConfirmationAnswer(
                                            confirmed = false,
                                            repeatRequested = true,
                                        )
                                    }
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Repeat")
                            }
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        container.formFillController.onConfirmationAnswer(
                                            confirmed = false,
                                            repeatRequested = false,
                                        )
                                    }
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Cancel")
                            }
                        }
                    }
                }
            }
        }

        runtime.pendingConfirmation?.let { confirmation ->
            AzaadCard {
                StatusBadge("Confirmation required", BadgeTone.WARNING)
                Text(
                    text = confirmation.prompt,
                    style = MaterialTheme.typography.bodyLarge,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { container.taskOrchestrator.resumeAfterConfirmation(true) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Yes, Confirm")
                    }
                    OutlinedButton(
                        onClick = { container.taskOrchestrator.resumeAfterConfirmation(false) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("No, Cancel")
                    }
                }
            }
        }

        runtime.pendingClarification?.let { clarification ->
            AzaadCard {
                StatusBadge("Clarification needed", BadgeTone.WARNING)
                Text(
                    text = clarification.prompt,
                    style = MaterialTheme.typography.bodyLarge,
                )
                if (clarification.options.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        clarification.options.forEach { option ->
                            FilterChip(
                                selected = false,
                                onClick = { container.taskOrchestrator.resumeAfterClarification(option) },
                                label = { Text(option) },
                            )
                        }
                    }
                }
            }
        }

        runtime.currentTaskPlan?.let { plan ->
            AzaadCard {
                Text("Current task: ${plan.goalEnglish}", style = MaterialTheme.typography.titleMedium)
                plan.steps.forEach { step ->
                    val tone = when (step.status) {
                        StepState.SUCCEEDED -> BadgeTone.SUCCESS
                        StepState.EXECUTING, StepState.VERIFYING, StepState.RESOLVING_TARGET -> BadgeTone.INFO
                        StepState.WAITING_FOR_CONFIRMATION -> BadgeTone.WARNING
                        StepState.FAILED, StepState.UNKNOWN -> BadgeTone.ERROR
                        else -> BadgeTone.NEUTRAL
                    }
                    ReadinessRow(
                        title = "${step.sequence}. ${step.expectedOutcome}",
                        statusLabel = step.status.name,
                        tone = tone,
                    )
                }
            }
        }

        if (runtime.lastFailure != null) {
            AzaadCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Error", style = MaterialTheme.typography.titleMedium)
                    StatusBadge(runtime.lastFailure!!.code.name, BadgeTone.ERROR)
                }
                Text(
                    text = runtime.lastFailure!!.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        if (!runtime.latestOutcomeMessage.isNullOrBlank()) {
            val outcomeTone = when (runtime.latestOutcomeType) {
                OutcomeType.SUCCESS -> BadgeTone.SUCCESS
                OutcomeType.FAILED -> BadgeTone.ERROR
                OutcomeType.UNKNOWN -> BadgeTone.WARNING
                else -> BadgeTone.NEUTRAL
            }
            AzaadCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Latest outcome", style = MaterialTheme.typography.titleMedium)
                    runtime.latestOutcomeType?.let { StatusBadge(it.name, outcomeTone) }
                }
                Text(
                    text = runtime.latestOutcomeMessage.orEmpty(),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }

        if (!runtime.statusBanner.isNullOrBlank()) {
            AzaadCard {
                Text(
                    text = runtime.statusBanner.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        if (runtime.sessionState == SessionState.ACTIVE) {
            Button(
                onClick = { container.sessionManager.finalizeCurrentUtteranceNow() },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
            ) {
                Text("Done Speaking (Interpret Now)")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (runtime.sessionState == SessionState.PAUSED || runtime.sessionState == SessionState.INTERRUPTED) {
                Button(
                    onClick = { container.sessionManager.resumeSession() },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 52.dp),
                ) {
                    Text("Resume")
                }
            } else {
                OutlinedButton(
                    onClick = { container.sessionManager.pauseSession() },
                    enabled = runtime.sessionState == SessionState.ACTIVE,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 52.dp),
                ) {
                    Text("Pause")
                }
            }

            OutlinedButton(
                onClick = { container.taskOrchestrator.cancelCurrentTask() },
                enabled = runtime.currentTaskPlan != null || runtime.activeFormFillState?.isActive == true,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 52.dp),
            ) {
                Text("Cancel task")
            }

            Button(
                onClick = {
                    container.sessionManager.endSession()
                    onSessionEnded()
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 52.dp),
            ) {
                Text("End Session")
            }
        }
    }
}
