package com.azaad.app.adapters

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import com.azaad.app.accessibility.ActionableElement
import com.azaad.app.accessibility.ActionableSnapshot
import com.azaad.app.accessibility.NodeExtractor
import com.azaad.app.accessibility.TargetResolver
import com.azaad.app.core.ApplicationStatus
import java.net.URLEncoder

class YouTubeAdapter(
    private val context: Context,
    private val targetResolver: TargetResolver,
) : AppAdapter {
    override val id: String = ADAPTER_ID
    override val displayName: String = "YouTube"
    override val packageName: String = PACKAGE_NAME
    override val isPrimary: Boolean = false

    override val supportedOperations: List<String> = listOf(
        "Open YouTube",
        "Search YouTube videos",
        "Scroll feed and recommendations",
    )

    override val knownLimitations: List<String> = listOf(
        "Video player controls inside custom video overlays may not expose accessible buttons.",
    )

    override fun isInstalled(): Boolean = runCatching {
        context.packageManager.getPackageInfo(PACKAGE_NAME, PackageManager.PackageInfoFlags.of(0))
        true
    }.recoverCatching {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(PACKAGE_NAME, 0)
        true
    }.getOrDefault(false)

    override fun matchesPackage(pkg: String?): Boolean =
        pkg == PACKAGE_NAME ||
        pkg == "com.android.chrome" ||
        pkg?.contains("youtube", ignoreCase = true) == true ||
        pkg?.contains("browser", ignoreCase = true) == true

    override fun launch(): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(PACKAGE_NAME)
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            return runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
        }
        // Fallback: Open YouTube website in browser
        return runCatching {
            val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://m.youtube.com")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(webIntent)
            true
        }.getOrDefault(false)
    }

    fun search(query: String): Boolean {
        if (isInstalled()) {
            val searchIntent = Intent(Intent.ACTION_SEARCH).apply {
                setPackage(PACKAGE_NAME)
                putExtra("query", query)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val launched = runCatching {
                context.startActivity(searchIntent)
                true
            }.getOrDefault(false)
            if (launched) return true
        }

        // Direct YouTube web search URL fallback
        return runCatching {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$encoded")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(webIntent)
            true
        }.getOrDefault(false)
    }

    override fun evaluateStatus(isEnabledInPreferences: Boolean): ApplicationStatus = when {
        !isInstalled() -> ApplicationStatus.READY // Available via browser
        !isEnabledInPreferences -> ApplicationStatus.UNAVAILABLE
        else -> ApplicationStatus.READY
    }

    override fun findBestScrollContainers(
        snapshot: ActionableSnapshot,
        forward: Boolean,
    ): List<ActionableElement> {
        val requiredAction = if (forward) NodeExtractor.ACTION_SCROLL_FORWARD else NodeExtractor.ACTION_SCROLL_BACKWARD
        val scrollables = snapshot.elements.filter {
            it.isVisible && it.isScrollable && requiredAction in it.supportedActions
        }
        if (scrollables.size <= 1) return scrollables

        // Prefer vertical video feeds over horizontal chip bars
        val vertical = scrollables.filter { el ->
            val b = el.bounds
            val isHorizontal = b != null && b.height < 300 && b.width > b.height * 2
            !isHorizontal
        }
        return (vertical.ifEmpty { scrollables }).sortedByDescending { el ->
            (el.bounds?.width ?: 0) * (el.bounds?.height ?: 0)
        }
    }

    companion object {
        const val ADAPTER_ID = "YouTubeAdapter"
        const val PACKAGE_NAME = "com.google.android.youtube"
    }
}
