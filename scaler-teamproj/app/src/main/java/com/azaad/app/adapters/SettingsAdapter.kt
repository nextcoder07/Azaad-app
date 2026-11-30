package com.azaad.app.adapters

import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.azaad.app.accessibility.ActionableElement
import com.azaad.app.accessibility.ActionableSnapshot
import com.azaad.app.accessibility.NodeExtractor
import com.azaad.app.accessibility.TargetResolver
import com.azaad.app.core.ApplicationStatus

class SettingsAdapter(
    private val context: Context,
    private val targetResolver: TargetResolver,
) : AppAdapter {
    override val id: String = ADAPTER_ID
    override val displayName: String = "Android Settings"
    override val packageName: String = resolvedSettingsPackage(context)
    override val isPrimary: Boolean = false

    override val supportedOperations: List<String> = listOf(
        "Open Android Settings",
        "Navigate accessible settings menu rows",
        "Inspect and toggle accessible switches after confirmation",
        "Navigate back",
    )

    override val knownLimitations: List<String> = listOf(
        "Some manufacturer settings pages restrict accessibility controls.",
        "System permission and security screens are never bypassed automatically.",
        "Toggles always require explicit confirmation before changing state.",
    )

    override fun isInstalled(): Boolean {
        val intent = Intent(Settings.ACTION_SETTINGS)
        return intent.resolveActivity(context.packageManager) != null
    }

    override fun matchesPackage(pkg: String?): Boolean {
        if (pkg.isNullOrBlank()) return false
        return pkg == packageName ||
            pkg == "com.android.settings" ||
            pkg.contains("settings", ignoreCase = true)
    }

    override fun launch(): Boolean {
        val intent = Intent(Settings.ACTION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    override fun evaluateStatus(isEnabledInPreferences: Boolean): ApplicationStatus = when {
        !isInstalled() -> ApplicationStatus.NOT_INSTALLED
        !isEnabledInPreferences -> ApplicationStatus.UNAVAILABLE
        else -> ApplicationStatus.PARTIAL
    }

    fun findMenuRow(snapshot: ActionableSnapshot, targetName: String): TargetResolver.MatchResult {
        return targetResolver.resolve(
            targetName = targetName,
            elements = snapshot.elements,
            requiredAction = NodeExtractor.ACTION_CLICK,
            aliases = SETTINGS_ALIASES,
        )
    }

    fun findToggle(
        snapshot: ActionableSnapshot,
        targetName: String,
        ordinal: Int?,
    ): TargetResolver.MatchResult {
        val checkables = snapshot.elements.filter { el ->
            el.isVisible && (el.isCheckable || el.role == "switch" || el.role == "checkbox")
        }
        val pool = checkables.ifEmpty {
            snapshot.elements.filter { it.isVisible && it.isClickable }
        }
        return targetResolver.resolve(
            targetName = targetName,
            elements = pool,
            requiredAction = NodeExtractor.ACTION_CLICK,
            ordinal = ordinal,
            aliases = SETTINGS_ALIASES,
        )
    }

    override fun findBestScrollContainers(
        snapshot: ActionableSnapshot,
        forward: Boolean,
    ): List<ActionableElement> {
        val requiredAction = if (forward) {
            NodeExtractor.ACTION_SCROLL_FORWARD
        } else {
            NodeExtractor.ACTION_SCROLL_BACKWARD
        }
        return snapshot.elements.filter {
            it.isVisible && it.isScrollable && requiredAction in it.supportedActions
        }
    }

    companion object {
        const val ADAPTER_ID = "SettingsAdapter"

        private val SETTINGS_ALIASES = mapOf(
            "wifi" to listOf("wi-fi", "internet", "network & internet"),
            "wi-fi" to listOf("wifi", "internet", "network & internet"),
            "bluetooth" to listOf("connected devices", "bluetooth"),
            "sound" to listOf("sound & vibration", "sounds and vibration"),
            "display" to listOf("display", "display & touch"),
        )

        private fun resolvedSettingsPackage(context: Context): String {
            val resolved = Intent(Settings.ACTION_SETTINGS).resolveActivity(context.packageManager)
            return resolved?.packageName ?: "com.android.settings"
        }
    }
}
