package com.azaad.app.ui.screens

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.azaad.app.AppContainer
import com.azaad.app.core.ServiceCheckStatus
import com.azaad.app.ui.components.AzaadCard
import com.azaad.app.ui.components.BadgeTone
import com.azaad.app.ui.components.ReadinessRow
import com.azaad.app.ui.components.StatusBadge
import com.azaad.app.ui.components.recordSampleAndTranscribe
import kotlinx.coroutines.launch

@Composable
fun SetupScreen(
    container: AppContainer,
    onContinueToHome: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val runtime by container.stateController.state.collectAsState()
    val readiness = runtime.readiness

    var keyInput by remember { mutableStateOf("") }
    var keyVisible by remember { mutableStateOf(false) }
    var testResultMessage by remember { mutableStateOf<String?>(null) }
    var isTesting by remember { mutableStateOf(false) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        container.refreshSystemReadiness()
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        container.refreshSystemReadiness()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                container.refreshSystemReadiness()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "Welcome to Azaad",
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(
            text = "Complete the checks below before starting a hands-free voice session.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        StatusBadge(
            text = if (readiness.canStartVoiceSession) "Ready for voice sessions" else "Setup incomplete",
            tone = if (readiness.canStartVoiceSession) BadgeTone.SUCCESS else BadgeTone.WARNING,
        )

        AzaadCard {
            ReadinessRow(
                title = "Microphone permission",
                statusLabel = if (readiness.microphoneGranted) "Enabled" else "Not enabled",
                tone = if (readiness.microphoneGranted) BadgeTone.SUCCESS else BadgeTone.ERROR,
                trailing = {
                    if (!readiness.microphoneGranted) {
                        OutlinedButton(
                            onClick = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Grant")
                        }
                    }
                },
            )
            Text(
                text = "Used only while you explicitly run a voice session.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        AzaadCard {
            ReadinessRow(
                title = "Accessibility Service",
                statusLabel = if (readiness.accessibilityEnabled) "Enabled" else "Not enabled",
                tone = if (readiness.accessibilityEnabled) BadgeTone.SUCCESS else BadgeTone.ERROR,
                trailing = {
                    OutlinedButton(
                        onClick = {
                            context.startActivity(
                                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                },
                            )
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(if (readiness.accessibilityEnabled) "Manage" else "Enable")
                    }
                },
            )
            Text(
                text = "Find \"Azaad Accessibility Control\" in Installed Services and enable it. If Android marks it restricted after sideloading, open App Info → Allow restricted settings first.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        AzaadCard {
            ReadinessRow(
                title = "Notifications",
                statusLabel = if (readiness.notificationsGranted) "Enabled" else "Not enabled",
                tone = if (readiness.notificationsGranted) BadgeTone.SUCCESS else BadgeTone.WARNING,
                trailing = {
                    if (!readiness.notificationsGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        OutlinedButton(
                            onClick = {
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Allow")
                        }
                    }
                },
            )
            Text(
                text = "Required to display Pause, Resume, and End Session controls while using Chrome or other apps.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        AzaadCard {
            ReadinessRow(
                title = "OpenAI API Key (on-device)",
                statusLabel = if (readiness.openAiKeyConfigured) "Saved" else "Not set",
                tone = if (readiness.openAiKeyConfigured) BadgeTone.SUCCESS else BadgeTone.ERROR,
            )
            Text(
                text = "Stored encrypted with Android Keystore on your phone. Used directly for gpt-transcribe and gpt-6.2-sol.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = keyInput,
                onValueChange = { keyInput = it },
                label = {
                    Text(if (readiness.openAiKeyConfigured) "Replace OpenAI API Key" else "Enter OpenAI API Key (sk-...)")
                },
                singleLine = true,
                visualTransformation = if (keyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    IconButton(onClick = { keyVisible = !keyVisible }) {
                        Icon(
                            imageVector = if (keyVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = if (keyVisible) "Hide key" else "Show key",
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = {
                        if (keyInput.isBlank()) {
                            testResultMessage = "Paste your OpenAI API key first."
                            return@Button
                        }
                        scope.launch {
                            container.localApiKeyStorage.saveOpenAiApiKey(keyInput)
                            keyInput = ""
                            container.refreshSystemReadiness()
                            testResultMessage = "OpenAI API key saved encrypted on device."
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text("Save Key")
                }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            isTesting = true
                            val res = container.sessionManager.checkRemoteHealth()
                            testResultMessage = res.fold(
                                onSuccess = { "OpenAI API key verified successfully." },
                                onFailure = { "OpenAI verification failed: ${it.message}" },
                            )
                            isTesting = false
                        }
                    },
                    enabled = !isTesting && readiness.openAiKeyConfigured,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text("Verify Key")
                }
            }

            ReadinessRow(
                title = "Speech recognition (English)",
                statusLabel = statusLabel(readiness.sttConfiguration),
                tone = statusTone(readiness.sttConfiguration),
                trailing = {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                isTesting = true
                                testResultMessage = "Recording 3 seconds of English speech..."
                                testResultMessage = recordSampleAndTranscribe(context, container, durationSeconds = 3)
                                isTesting = false
                            }
                        },
                        enabled = !isTesting && readiness.microphoneGranted && readiness.openAiKeyConfigured,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Test Speech")
                    }
                },
            )

            if (!testResultMessage.isNullOrBlank()) {
                Text(
                    text = testResultMessage.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            ReadinessRow(
                title = "AI command interpreter",
                statusLabel = statusLabel(readiness.aiConfiguration),
                tone = statusTone(readiness.aiConfiguration),
                trailing = {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                isTesting = true
                                testResultMessage = "Testing AI command interpreter..."
                                val result = container.aiCommandInterpreter.interpret(
                                    "Open my browser and switch to GitHub",
                                    "com.android.chrome",
                                )
                                testResultMessage = "AI test result: $result"
                                isTesting = false
                            }
                        },
                        enabled = !isTesting && readiness.openAiKeyConfigured,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Test AI")
                    }
                },
            )

            ReadinessRow(
                title = "Text-to-speech (English)",
                statusLabel = if (readiness.ttsReady) "Ready" else "Unavailable",
                tone = if (readiness.ttsReady) BadgeTone.SUCCESS else BadgeTone.ERROR,
                trailing = {
                    OutlinedButton(
                        onClick = {
                            container.ttsManager.speak("Azaad English speech output is working.", flushQueue = true)
                            testResultMessage = "Spoke English TTS test phrase."
                        },
                        enabled = readiness.ttsReady,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Test Voice")
                    }
                },
            )
        }

        if (!testResultMessage.isNullOrBlank()) {
            AzaadCard {
                Text(
                    text = testResultMessage.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        Button(
            onClick = onContinueToHome,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
        ) {
            Text(if (readiness.canStartVoiceSession) "Continue to Home" else "Go to Home")
        }
    }
}

private fun statusTone(status: ServiceCheckStatus): BadgeTone = when (status) {
    ServiceCheckStatus.CONFIGURED -> BadgeTone.SUCCESS
    ServiceCheckStatus.CHECKING -> BadgeTone.INFO
    ServiceCheckStatus.INVALID_CONFIGURATION -> BadgeTone.WARNING
    ServiceCheckStatus.UNAVAILABLE -> BadgeTone.ERROR
}

private fun statusLabel(status: ServiceCheckStatus): String = when (status) {
    ServiceCheckStatus.CONFIGURED -> "Configured"
    ServiceCheckStatus.CHECKING -> "Checking"
    ServiceCheckStatus.INVALID_CONFIGURATION -> "Invalid key"
    ServiceCheckStatus.UNAVAILABLE -> "Not configured"
}
