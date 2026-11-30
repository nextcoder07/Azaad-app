package com.azaad.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.azaad.app.AppContainer
import com.azaad.app.adapters.ChromeAdapter
import com.azaad.app.adapters.FilesAdapter
import com.azaad.app.adapters.SettingsAdapter
import com.azaad.app.adapters.WhatsAppAdapter
import com.azaad.app.core.ApplicationStatus
import com.azaad.app.data.preferences.UserPreferences
import com.azaad.app.ui.components.AzaadCard
import com.azaad.app.ui.components.BadgeTone
import com.azaad.app.ui.components.StatusBadge

@Composable
fun ApplicationsScreen(
    container: AppContainer,
) {
    val prefs by container.preferencesRepository.preferencesFlow.collectAsState(initial = UserPreferences())
    val apps = container.adapterRegistry.getAvailabilityList(prefs)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "Supported Applications",
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(
            text = "Azaad uses dedicated accessibility adapters for each supported app.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        apps.forEach { app ->
            val icon = when (app.adapterId) {
                ChromeAdapter.ADAPTER_ID -> Icons.Default.Public
                SettingsAdapter.ADAPTER_ID -> Icons.Default.Settings
                FilesAdapter.ADAPTER_ID -> Icons.Default.Folder
                WhatsAppAdapter.ADAPTER_ID -> Icons.AutoMirrored.Filled.Chat
                else -> Icons.Default.Public
            }
            val tone = when (app.status) {
                ApplicationStatus.READY -> BadgeTone.SUCCESS
                ApplicationStatus.PARTIAL -> BadgeTone.INFO
                ApplicationStatus.NOT_INSTALLED -> BadgeTone.WARNING
                ApplicationStatus.UNAVAILABLE -> BadgeTone.NEUTRAL
            }

            AzaadCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = app.displayName,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp),
                        )
                        Column {
                            Text(app.displayName, style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "${app.adapterId} • ${if (app.isInstalled) "Installed" else "Not installed"}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    StatusBadge(app.status.name, tone)
                }

                Text("Supported operations", style = MaterialTheme.typography.labelLarge)
                app.supportedOperations.forEach { op ->
                    Text(
                        text = "• $op",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }

                Text("Known limitations", style = MaterialTheme.typography.labelLarge)
                app.knownLimitations.forEach { lim ->
                    Text(
                        text = "• $lim",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
