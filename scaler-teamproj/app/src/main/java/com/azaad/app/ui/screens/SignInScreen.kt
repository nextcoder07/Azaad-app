package com.azaad.app.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.azaad.app.AppContainer
import com.azaad.app.ui.components.AzaadCard
import com.azaad.app.ui.components.BadgeTone
import com.azaad.app.ui.components.StatusBadge
import com.azaad.app.ui.components.recordSampleAndTranscribe
import kotlinx.coroutines.launch

@Composable
fun SignInScreen(
    container: AppContainer,
    hasCompletedIntro: Boolean,
    onSignInSuccess: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val hasExistingKey by container.localApiKeyStorage.hasOpenAiKeyFlow.collectAsState(initial = false)
    var ownerName by remember { mutableStateOf("Local Owner") }
    var openAiKey by remember { mutableStateOf("") }
    var keyVisible by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var speechTestResult by remember { mutableStateOf<String?>(null) }
    var showHelpDialog by remember { mutableStateOf(false) }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        container.refreshSystemReadiness()
        if (granted) {
            scope.launch {
                isLoading = true
                speechTestResult = "Recording 3 seconds of English speech..."
                speechTestResult = recordSampleAndTranscribe(context, container, durationSeconds = 3)
                isLoading = false
            }
        } else {
            speechTestResult = "Microphone permission is required to test speech."
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Icon(
                        imageVector = Icons.Default.GraphicEq,
                        contentDescription = "Azaad logo",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(12.dp)
                            .size(32.dp),
                    )
                }
                Column {
                    Text(
                        text = "Welcome to Azaad",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        text = "On-device voice accessibility",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (!hasCompletedIntro) {
                AzaadCard {
                    Text(
                        text = "How Azaad works",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "• Operates supported apps (Chrome, Settings, Files, WhatsApp) using system accessibility controls only.\n" +
                            "• Microphone stays OFF until you explicitly start a voice session.\n" +
                            "• Screenshots, OCR, and general webpage/message reading are never used.\n" +
                            "• All preferences and activity history stay locally on your device.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            AzaadCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Local Setup",
                        style = MaterialTheme.typography.titleLarge,
                    )
                    StatusBadge(
                        text = if (hasExistingKey) "Key saved" else "Local mode",
                        tone = if (hasExistingKey) BadgeTone.SUCCESS else BadgeTone.INFO,
                    )
                }
                Text(
                    text = "Enter your OpenAI API key below. It is encrypted with Android Keystore and stored only on this device (no backend server needed).",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                OutlinedTextField(
                    value = ownerName,
                    onValueChange = { ownerName = it },
                    label = { Text("Profile label (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = openAiKey,
                    onValueChange = {
                        openAiKey = it
                        errorMessage = null
                    },
                    label = {
                        Text(if (hasExistingKey) "OpenAI API Key (saved — enter to replace)" else "OpenAI API Key (sk-...)")
                    },
                    singleLine = true,
                    visualTransformation = if (keyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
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

                if (!errorMessage.isNullOrBlank()) {
                    Text(
                        text = errorMessage.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                Button(
                    onClick = {
                        if (openAiKey.isBlank() && !hasExistingKey) {
                            errorMessage = "Enter your OpenAI API key, or tap Skip for now to configure it later in Setup."
                            return@Button
                        }
                        isLoading = true
                        errorMessage = null
                        scope.launch {
                            container.preferencesRepository.markIntroSeen()
                            container.authRepository.signIn(ownerName, openAiKey)
                            container.refreshSystemReadiness()
                            isLoading = false
                            onSignInSuccess()
                        }
                    },
                    enabled = !isLoading,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp),
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Text(if (openAiKey.isNotBlank()) "Save Key & Continue" else "Continue")
                    }
                }

                if (!speechTestResult.isNullOrBlank()) {
                    Text(
                        text = speechTestResult.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }

                OutlinedButton(
                    onClick = {
                        if (openAiKey.isBlank() && !hasExistingKey) {
                            errorMessage = "Enter your OpenAI API key first to test speech recognition."
                            return@OutlinedButton
                        }
                        scope.launch {
                            if (openAiKey.isNotBlank()) {
                                container.localApiKeyStorage.saveOpenAiApiKey(openAiKey)
                                container.refreshSystemReadiness()
                            }
                            val hasMic = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.RECORD_AUDIO,
                            ) == PackageManager.PERMISSION_GRANTED
                            if (!hasMic) {
                                micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            } else {
                                isLoading = true
                                speechTestResult = "Recording 3 seconds of English speech..."
                                speechTestResult = recordSampleAndTranscribe(context, container, durationSeconds = 3)
                                isLoading = false
                            }
                        }
                    },
                    enabled = !isLoading,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text("Test Speech (Record 3s → Text)")
                }

                OutlinedButton(
                    onClick = {
                        scope.launch {
                            container.preferencesRepository.markIntroSeen()
                            container.authRepository.signIn(ownerName, "")
                            container.refreshSystemReadiness()
                            onSignInSuccess()
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text("Skip for now")
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = { showHelpDialog = true },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("How is my key stored?")
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }

    if (showHelpDialog) {
        AlertDialog(
            onDismissRequest = { showHelpDialog = false },
            title = { Text("On-Device API Key Storage") },
            text = {
                Text(
                    "Your OpenAI API key is encrypted using Android Keystore (AES-256-GCM) and stored locally in DataStore on your phone. " +
                        "It is never compiled into the APK, logged, or sent anywhere except directly to OpenAI during active voice sessions.",
                )
            },
            confirmButton = {
                TextButton(onClick = { showHelpDialog = false }) {
                    Text("Close")
                }
            },
        )
    }
}
