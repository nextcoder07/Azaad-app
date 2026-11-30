package com.azaad.app.adapters

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.azaad.app.accessibility.ActionableElement
import com.azaad.app.accessibility.ActionableSnapshot
import com.azaad.app.accessibility.NodeExtractor
import com.azaad.app.accessibility.TargetResolver
import com.azaad.app.core.ApplicationStatus

class FilesAdapter(
    private val context: Context,
    private val targetResolver: TargetResolver,
) : AppAdapter {
    override val id: String = ADAPTER_ID
    override val displayName: String = "Files by Google"
    override val packageName: String = PACKAGE_NAME
    override val isPrimary: Boolean = false

    override val supportedOperations: List<String> = listOf(
        "Open Files by Google",
        "Navigate accessible folder rows",
        "Select & open accessible file rows",
        "Navigate back",
    )

    override val knownLimitations: List<String> = listOf(
        "Document, PDF, and image contents are never read or summarized.",
        "Delete, move, share, rename, and upload actions are excluded.",
        "Rows not exposed via Android accessibility cannot be operated.",
    )

    override fun isInstalled(): Boolean = runCatching {
        context.packageManager.getPackageInfo(PACKAGE_NAME, PackageManager.PackageInfoFlags.of(0))
        true
    }.recoverCatching {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(PACKAGE_NAME, 0)
        true
    }.getOrDefault(false)

    override fun launch(): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(PACKAGE_NAME) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    override fun evaluateStatus(isEnabledInPreferences: Boolean): ApplicationStatus = when {
        !isInstalled() -> ApplicationStatus.NOT_INSTALLED
        !isEnabledInPreferences -> ApplicationStatus.UNAVAILABLE
        else -> ApplicationStatus.READY
    }

    fun findFolderOrFileRow(
        snapshot: ActionableSnapshot,
        targetName: String,
        ordinal: Int?,
    ): TargetResolver.MatchResult {
        return targetResolver.resolve(
            targetName = targetName,
            elements = snapshot.elements,
            requiredAction = NodeExtractor.ACTION_CLICK,
            ordinal = ordinal,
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
        const val ADAPTER_ID = "FilesAdapter"
        const val PACKAGE_NAME = "com.google.android.apps.nbu.files"
    }
}
