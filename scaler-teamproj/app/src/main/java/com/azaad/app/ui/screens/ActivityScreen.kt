package com.azaad.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.azaad.app.AppContainer
import com.azaad.app.adapters.ChromeAdapter
import com.azaad.app.adapters.FilesAdapter
import com.azaad.app.adapters.WhatsAppAdapter
import com.azaad.app.core.AzaadLogger
import com.azaad.app.core.OutcomeType
import com.azaad.app.ui.components.AzaadCard
import com.azaad.app.ui.components.BadgeTone
import com.azaad.app.ui.components.StatusBadge
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActivityScreen(
    container: AppContainer,
) {
    val scope = rememberCoroutineScope()
    val events by container.activityRepository.recentEvents.collectAsState()
    val isUnavailable by container.activityRepository.isHistoryUnavailable.collectAsState()
    val liveLogs by AzaadLogger.recentLogs.collectAsState()

    var selectedTab by remember { mutableStateOf(0) } // 0: Operational Events, 1: Live Diagnostic Logs

    var selectedAppFilter by remember { mutableStateOf("ALL") }
    var selectedOutcomeFilter by remember { mutableStateOf<OutcomeType?>(null) }
    var selectedLogLevel by remember { mutableStateOf<AzaadLogger.Level?>(null) }

    LaunchedEffect(Unit) {
        container.activityRepository.refreshRecentEvents()
    }

    val filteredEvents = events.filter { item ->
        val matchesApp = when (selectedAppFilter) {
            "ALL" -> true
            "CHROME" -> item.appPackage == ChromeAdapter.PACKAGE_NAME
            "SETTINGS" -> item.appPackage?.contains("settings", ignoreCase = true) == true
            "FILES" -> item.appPackage == FilesAdapter.PACKAGE_NAME
            "WHATSAPP" -> item.appPackage == WhatsAppAdapter.PACKAGE_NAME
            else -> true
        }
        val matchesOutcome = selectedOutcomeFilter == null || item.outcome == selectedOutcomeFilter
        matchesApp && matchesOutcome
    }

    val filteredLogs = liveLogs.filter { log ->
        selectedLogLevel == null || log.level == selectedLogLevel
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Activity & Diagnostics", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        text = "Real-time records of execution, timing, and diagnostic verification.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            if (selectedTab == 0) {
                                container.activityRepository.clearHistory()
                            } else {
                                AzaadLogger.clear()
                            }
                        }
                    },
                    modifier = Modifier.heightIn(min = 44.dp),
                ) {
                    Text(if (selectedTab == 0) "Clear Events" else "Clear Logs")
                }
            }
        }

        item {
            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("Operations (${filteredEvents.size})") },
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("Diagnostic Logs (${filteredLogs.size})") },
                )
            }
        }

        if (selectedTab == 0) {
            // OPERATIONAL EVENTS VIEW
            if (isUnavailable) {
                item {
                    AzaadCard {
                        StatusBadge("Sync Notice", BadgeTone.WARNING)
                        Text(
                            text = "Activity is stored locally on this device.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }

            item {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf("ALL" to "All apps", "CHROME" to "Chrome", "SETTINGS" to "Settings", "FILES" to "Files", "WHATSAPP" to "WhatsApp")
                        .forEach { (key, label) ->
                            FilterChip(
                                selected = selectedAppFilter == key,
                                onClick = { selectedAppFilter = key },
                                label = { Text(label) },
                            )
                        }
                }
            }

            item {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilterChip(
                        selected = selectedOutcomeFilter == null,
                        onClick = { selectedOutcomeFilter = null },
                        label = { Text("All outcomes") },
                    )
                    listOf(OutcomeType.SUCCESS, OutcomeType.FAILED, OutcomeType.UNKNOWN, OutcomeType.CANCELLED)
                        .forEach { outcome ->
                            FilterChip(
                                selected = selectedOutcomeFilter == outcome,
                                onClick = { selectedOutcomeFilter = outcome },
                                label = { Text(outcome.name) },
                            )
                        }
                }
            }

            if (filteredEvents.isEmpty()) {
                item {
                    AzaadCard {
                        Text(
                            text = "No recorded operational events yet. Speak an instruction to start.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                items(filteredEvents, key = { it.id }) { item ->
                    val tone = when (item.outcome) {
                        OutcomeType.SUCCESS -> BadgeTone.SUCCESS
                        OutcomeType.FAILED -> BadgeTone.ERROR
                        OutcomeType.UNKNOWN -> BadgeTone.WARNING
                        OutcomeType.CANCELLED, OutcomeType.INTERRUPTED -> BadgeTone.NEUTRAL
                    }
                    val appLabel = when (item.appPackage) {
                        ChromeAdapter.PACKAGE_NAME -> "Google Chrome"
                        FilesAdapter.PACKAGE_NAME -> "Files by Google"
                        WhatsAppAdapter.PACKAGE_NAME -> "WhatsApp"
                        null -> "System / Voice"
                        else -> if (item.appPackage.contains("settings", ignoreCase = true)) "Android Settings" else item.appPackage
                    }
                    AzaadCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(appLabel, style = MaterialTheme.typography.titleMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                item.route?.let { route ->
                                    StatusBadge(route, BadgeTone.NEUTRAL)
                                }
                                StatusBadge(item.outcome.name, tone)
                            }
                        }

                        Text(
                            text = "Operation: ${item.operation}${item.workflowId?.let { " • Workflow: $it" } ?: ""}",
                            style = MaterialTheme.typography.bodyMedium,
                        )

                        if (!item.details.isNullOrBlank()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                                    .padding(8.dp),
                            ) {
                                Text(
                                    text = item.details,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        if (!item.errorCode.isNullOrBlank()) {
                            Text(
                                text = "Error: ${item.errorCode}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Time: ${item.createdAtIso.substringAfter("T").take(8)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            item.durationMs?.let { dur ->
                                Text(
                                    text = "Duration: ${dur}ms",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
        } else {
            // LIVE DIAGNOSTIC LOGS VIEW
            item {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilterChip(
                        selected = selectedLogLevel == null,
                        onClick = { selectedLogLevel = null },
                        label = { Text("All levels") },
                    )
                    listOf(
                        AzaadLogger.Level.DEBUG,
                        AzaadLogger.Level.INFO,
                        AzaadLogger.Level.WARN,
                        AzaadLogger.Level.ERROR,
                    ).forEach { lvl ->
                        FilterChip(
                            selected = selectedLogLevel == lvl,
                            onClick = { selectedLogLevel = lvl },
                            label = { Text(lvl.name) },
                        )
                    }
                }
            }

            if (filteredLogs.isEmpty()) {
                item {
                    AzaadCard {
                        Text(
                            text = "No diagnostic logs captured yet.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                items(filteredLogs) { log ->
                    val badgeTone = when (log.level) {
                        AzaadLogger.Level.DEBUG -> BadgeTone.NEUTRAL
                        AzaadLogger.Level.INFO -> BadgeTone.SUCCESS
                        AzaadLogger.Level.WARN -> BadgeTone.WARNING
                        AzaadLogger.Level.ERROR -> BadgeTone.ERROR
                    }
                    AzaadCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                StatusBadge(log.level.name, badgeTone)
                                StatusBadge(log.tag, BadgeTone.NEUTRAL)
                            }
                            Text(
                                text = log.formattedTime,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = log.message,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (!log.details.isNullOrBlank()) {
                            Text(
                                text = log.details,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}
