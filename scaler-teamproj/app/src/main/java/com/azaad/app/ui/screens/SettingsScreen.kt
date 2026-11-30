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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.azaad.app.AppContainer
import com.azaad.app.BuildConfig
import com.azaad.app.core.HelpCatalogue
import com.azaad.app.core.ServiceCheckStatus
import com.azaad.app.data.preferences.AppThemeMode
import com.azaad.app.data.preferences.UserPreferences
import com.azaad.app.ui.components.AzaadCard
import com.azaad.app.ui.components.BadgeTone
import com.azaad.app.ui.components.ReadinessRow
import com.azaad.app.ui.components.recordSampleAndTranscribe
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    container: AppContainer,
    onSignedOut: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val prefs by container.preferencesRepository.preferencesFlow.collectAsState(initial = UserPreferences())
    val authState by container.authRepository.authState.collectAsState()
    val runtime by container.stateController.state.collectAsState()
    val readiness = runtime.readiness

    var statusNote by remember { mutableStateOf<String?>(null) }
    var speechTestResult by remember { mutableStateOf<String?>(null) }
    var isTestingApi by remember { mutableStateOf(false) }
    var openAiKeyInput by remember { mutableStateOf("") }
    var openAiKeyVisible by remember { mutableStateOf(false) }
    var showHelpDialog by remember { mutableStateOf(false) }
    var showTroubleshootingDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall)

        // 1. Voice
        AzaadCard {
            Text("Voice", style = MaterialTheme.typography.titleMedium)
            ReadinessRow("Input language", "English only", BadgeTone.INFO)
            ReadinessRow("Response language", "English only", BadgeTone.INFO)
            ReadinessRow("Auto language detection", "Disabled", BadgeTone.NEUTRAL)

            Text(
                text = "Speech speed: ${"%.1f".format(prefs.ttsSpeed)}x",
                style = MaterialTheme.typography.bodyMedium,
            )
            Slider(
                value = prefs.ttsSpeed,
                onValueChange = { speed ->
                    container.ttsManager.configure(speed, prefs.ttsVoiceName)
                    scope.launch {
                        container.preferencesRepository.updatePreferences { it.copy(ttsSpeed = speed) }
                    }
                },
                valueRange = 0.7f..1.4f,
            )

            Text(
                text = "End-of-utterance silence threshold: ${prefs.silenceThresholdMs} ms",
                style = MaterialTheme.typography.bodyMedium,
            )
            Slider(
                value = prefs.silenceThresholdMs.toFloat(),
                onValueChange = { ms ->
                    val rounded = (ms / 250f).roundToInt() * 250
                    container.speechSegmenter.updateSilenceThresholdMs(rounded)
                    scope.launch {
                        container.preferencesRepository.updatePreferences { it.copy(silenceThresholdMs = rounded) }
                    }
                },
                valueRange = 500f..5000f,
            )

            SettingsToggleRow(
                label = "Spoken feedback",
                checked = prefs.spokenFeedback,
                onCheckedChange = { enabled ->
                    container.responsePolicy.spokenFeedbackEnabled = enabled
                    scope.launch {
                        container.preferencesRepository.updatePreferences { it.copy(spokenFeedback = enabled) }
                    }
                },
            )
            SettingsToggleRow(
                label = "Block remote STT on protected pages",
                checked = !prefs.allowRemoteSttOnProtected,
                onCheckedChange = { blockRemote ->
                    scope.launch {
                        container.preferencesRepository.updatePreferences {
                            it.copy(allowRemoteSttOnProtected = !blockRemote)
                        }
                    }
                },
            )

            if (readiness.availableEnglishVoices.isNotEmpty()) {
                Text("English TTS voice", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    readiness.availableEnglishVoices.take(6).forEach { voiceName ->
                        FilterChip(
                            selected = prefs.ttsVoiceName == voiceName,
                            onClick = {
                                container.ttsManager.configure(prefs.ttsSpeed, voiceName)
                                scope.launch {
                                    container.preferencesRepository.updatePreferences {
                                        it.copy(ttsVoiceName = voiceName)
                                    }
                                }
                            },
                            label = { Text(voiceName.take(22)) },
                        )
                    }
                }
            }
        }

        // 2. Applications
        AzaadCard {
            Text("Applications", style = MaterialTheme.typography.titleMedium)
            SettingsToggleRow(
                label = "Google Chrome (Primary)",
                checked = prefs.chromeEnabled,
                onCheckedChange = { v ->
                    scope.launch { container.preferencesRepository.updatePreferences { it.copy(chromeEnabled = v) } }
                },
            )
            SettingsToggleRow(
                label = "Android Settings",
                checked = prefs.settingsEnabled,
                onCheckedChange = { v ->
                    scope.launch { container.preferencesRepository.updatePreferences { it.copy(settingsEnabled = v) } }
                },
            )
            SettingsToggleRow(
                label = "Files by Google",
                checked = prefs.filesEnabled,
                onCheckedChange = { v ->
                    scope.launch { container.preferencesRepository.updatePreferences { it.copy(filesEnabled = v) } }
                },
            )
            SettingsToggleRow(
                label = "WhatsApp (Limited)",
                checked = prefs.whatsappEnabled,
                onCheckedChange = { v ->
                    scope.launch { container.preferencesRepository.updatePreferences { it.copy(whatsappEnabled = v) } }
                },
            )
        }

        // 3. Session
        AzaadCard {
            Text("Session", style = MaterialTheme.typography.titleMedium)
            Text(
                text = "Safety-critical confirmations (sending WhatsApp messages, changing Settings toggles, and inserting dictated form values) cannot be disabled.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Sessions continue until you say \"Stop listening\" or tap End Session in the notification or active screen.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // 4. AI & Connectivity
        AzaadCard {
            Text("AI and connectivity (On-Device)", style = MaterialTheme.typography.titleMedium)
            ReadinessRow(
                title = "OpenAI API Key",
                statusLabel = if (readiness.openAiKeyConfigured) "Saved" else "Not set",
                tone = if (readiness.openAiKeyConfigured) BadgeTone.SUCCESS else BadgeTone.ERROR,
            )
            ReadinessRow(
                title = "STT (gpt-transcribe)",
                statusLabel = readiness.sttConfiguration.name,
                tone = if (readiness.sttConfiguration == ServiceCheckStatus.CONFIGURED) BadgeTone.SUCCESS else BadgeTone.WARNING,
            )
            ReadinessRow(
                title = "AI (gpt-6.2-sol)",
                statusLabel = readiness.aiConfiguration.name,
                tone = if (readiness.aiConfiguration == ServiceCheckStatus.CONFIGURED) BadgeTone.SUCCESS else BadgeTone.WARNING,
            )
            OutlinedTextField(
                value = openAiKeyInput,
                onValueChange = { openAiKeyInput = it },
                label = {
                    Text(if (readiness.openAiKeyConfigured) "Change OpenAI API Key (Preset Active)" else "Enter OpenAI API Key (sk-...)")
                },
                singleLine = true,
                visualTransformation = if (openAiKeyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    IconButton(onClick = { openAiKeyVisible = !openAiKeyVisible }) {
                        Icon(
                            imageVector = if (openAiKeyVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = if (openAiKeyVisible) "Hide key" else "Show key",
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        if (openAiKeyInput.isBlank()) {
                            statusNote = "Enter an OpenAI API key before saving."
                            return@OutlinedButton
                        }
                        scope.launch {
                            container.localApiKeyStorage.saveOpenAiApiKey(openAiKeyInput)
                            openAiKeyInput = ""
                            container.refreshSystemReadiness()
                            statusNote = "OpenAI API key updated locally."
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text("Save key")
                }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            isTestingApi = true
                            val res = container.sessionManager.checkRemoteHealth()
                            val msg = res.fold(
                                onSuccess = { "OpenAI connection verified." },
                                onFailure = { "OpenAI check failed: ${it.message}" },
                            )
                            speechTestResult = msg
                            statusNote = msg
                            isTestingApi = false
                        }
                    },
                    enabled = !isTestingApi && readiness.openAiKeyConfigured,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text("Test connection")
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            isTestingApi = true
                            if (openAiKeyInput.isNotBlank()) {
                                container.localApiKeyStorage.saveOpenAiApiKey(openAiKeyInput)
                                openAiKeyInput = ""
                                container.refreshSystemReadiness()
                            }
                            speechTestResult = "Recording 3 seconds of English speech..."
                            speechTestResult = recordSampleAndTranscribe(context, container, durationSeconds = 3)
                            isTestingApi = false
                        }
                    },
                    enabled = !isTestingApi && (readiness.openAiKeyConfigured || openAiKeyInput.isNotBlank()),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text("Test Speech (3s)")
                }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            isTestingApi = true
                            speechTestResult = "Testing AI text interpretation..."
                            val res = container.aiCommandInterpreter.interpret(
                                "Open my browser and switch to GitHub",
                                "com.android.chrome",
                            )
                            speechTestResult = "AI test: $res"
                            isTestingApi = false
                        }
                    },
                    enabled = !isTestingApi && readiness.openAiKeyConfigured,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text("Test AI")
                }
            }
            if (!speechTestResult.isNullOrBlank()) {
                Text(
                    text = speechTestResult.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (readiness.openAiKeyConfigured) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            container.localApiKeyStorage.clearOpenAiApiKey()
                            container.refreshSystemReadiness()
                            statusNote = "Stored OpenAI API key removed from device."
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text("Remove saved OpenAI key")
                }
            }
        }

        // 5. Appearance
        AzaadCard {
            Text("Appearance", style = MaterialTheme.typography.titleMedium)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AppThemeMode.entries.forEach { mode ->
                    FilterChip(
                        selected = prefs.theme == mode,
                        onClick = {
                            scope.launch { container.preferencesRepository.updatePreferences { it.copy(theme = mode) } }
                        },
                        label = { Text(mode.name.lowercase().replaceFirstChar { it.uppercase() }) },
                    )
                }
            }
            Text(
                text = "Text size follows your Android system font-scaling settings.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // 6. Privacy
        AzaadCard {
            Text("Privacy", style = MaterialTheme.typography.titleMedium)
            Text(
                text = "Azaad runs in local-only storage mode. Audio, transcripts, form entries, and accessibility snapshots stay strictly in temporary memory during an active session; only minimal operational metadata is saved locally on your device.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            container.activityRepository.clearHistory()
                            statusNote = "Activity history deleted."
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text("Delete history")
                }
                OutlinedButton(
                    onClick = {
                        container.sessionDataCleaner.clearAllTransientData()
                        statusNote = "Temporary session data cleared."
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text("Clear temp data")
                }
            }
        }

        // 7. Account & About
        AzaadCard {
            Text("Account", style = MaterialTheme.typography.titleMedium)
            Text(
                text = "Signed in as: ${authState.userEmail ?: "Private owner"}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(
                onClick = {
                    scope.launch {
                        container.sessionManager.endSession()
                        container.authRepository.signOut()
                        container.preferencesRepository.clearLocalCache()
                        onSignedOut()
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text("Sign out")
            }
        }

        AzaadCard {
            Text("About & Help", style = MaterialTheme.typography.titleMedium)
            Text(
                text = "Azaad v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = { showHelpDialog = true },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text("Help topics")
                }
                OutlinedButton(
                    onClick = { showTroubleshootingDialog = true },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text("OEM & Setup tips")
                }
            }
        }

        if (!statusNote.isNullOrBlank()) {
            AzaadCard {
                Text(statusNote.orEmpty(), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }

    if (showHelpDialog) {
        AlertDialog(
            onDismissRequest = { showHelpDialog = false },
            title = { Text("Azaad Help Catalogue") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HelpCatalogue.topics.forEach { topic ->
                        Text(topic.title, style = MaterialTheme.typography.labelLarge)
                        Text(topic.answer, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showHelpDialog = false }) { Text("Close") }
            },
        )
    }

    if (showTroubleshootingDialog) {
        AlertDialog(
            onDismissRequest = { showTroubleshootingDialog = false },
            title = { Text("OEM & Accessibility Troubleshooting") },
            text = {
                Text(
                    "• Battery optimization: Set Azaad to Unrestricted battery usage so Android does not kill the microphone foreground service.\n" +
                        "• App sleeping (Samsung/Xiaomi/OnePlus): Exclude Azaad from sleeping or deep-sleeping apps.\n" +
                        "• Restricted Accessibility setting (Android 13+ sideloaded APKs): Open App Info → 3-dot menu → Allow restricted settings, then enable Azaad in Accessibility Settings.\n" +
                        "• Microphone interruption: Phone calls or assistant hotwords may interrupt capture; Azaad shows INTERRUPTED and lets you Resume explicitly.",
                )
            },
            confirmButton = {
                TextButton(onClick = { showTroubleshootingDialog = false }) { Text("Close") }
            },
        )
    }
}

@Composable
private fun SettingsToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
