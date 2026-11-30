package com.azaad.app.adapters

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.azaad.app.accessibility.ActionableElement
import com.azaad.app.accessibility.ActionableSnapshot
import com.azaad.app.accessibility.NodeExtractor
import com.azaad.app.accessibility.TargetResolver
import com.azaad.app.core.ApplicationStatus

class ChromeAdapter(
    private val context: Context,
    private val targetResolver: TargetResolver,
) : AppAdapter {
    override val id: String = ADAPTER_ID
    override val displayName: String = "Google Chrome"
    override val packageName: String = PACKAGE_NAME
    override val isPrimary: Boolean = true

    override val supportedOperations: List<String> = listOf(
        "Open Chrome",
        "Search from address bar",
        "Navigate to website URL",
        "Open tab switcher & select accessible tabs",
        "Find & open accessible webpage links",
        "Scroll webpage vertically",
        "Navigate back",
        "Sequential non-sensitive form field entry",
    )

    override val knownLimitations: List<String> = listOf(
        "Some websites use custom inaccessible widgets that cannot be operated.",
        "Tab selection depends on Chrome exposing tab card titles in accessibility.",
        "Webpage body paragraphs and articles are never read.",
        "Password, OTP, PIN, and payment fields must be entered manually.",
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

    fun navigateToSearch(query: String): Boolean = runCatching {
        val encoded = java.net.URLEncoder.encode(query, "UTF-8")
        val uri = android.net.Uri.parse("https://www.google.com/search?q=$encoded")
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage(PACKAGE_NAME)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    override fun evaluateStatus(isEnabledInPreferences: Boolean): ApplicationStatus = when {
        !isInstalled() -> ApplicationStatus.NOT_INSTALLED
        !isEnabledInPreferences -> ApplicationStatus.UNAVAILABLE
        else -> ApplicationStatus.READY
    }

    fun findAddressBar(snapshot: ActionableSnapshot): TargetResolver.MatchResult {
        val editables = snapshot.elements.filter { it.isEditable && it.isVisible }
        val knownHints = listOf(
            "search or type web address",
            "search or type url",
            "search google or type a url",
            "address and search bar",
            "search",
        )

        val exactChromeMatches = editables.filter { el ->
            val resId = el.viewIdResourceName?.lowercase().orEmpty()
            val label = (el.accessibleName ?: el.hint ?: "").lowercase().trim()
            resId.endsWith("url_bar") ||
                resId.endsWith("search_box_text") ||
                knownHints.any { label.contains(it) }
        }
        val urlBarMatch = exactChromeMatches.firstOrNull { el ->
            el.viewIdResourceName?.lowercase().orEmpty().endsWith("url_bar")
        }
        if (urlBarMatch != null) {
            return if (urlBarMatch.isEnabled) TargetResolver.MatchResult.Unique(urlBarMatch) else TargetResolver.MatchResult.Disabled(urlBarMatch)
        }
        if (exactChromeMatches.size == 1) {
            val match = exactChromeMatches.first()
            return if (match.isEnabled) TargetResolver.MatchResult.Unique(match) else TargetResolver.MatchResult.Disabled(match)
        }
        if (exactChromeMatches.size > 1) {
            val prioritized = exactChromeMatches.firstOrNull { el ->
                el.viewIdResourceName?.lowercase().orEmpty().endsWith("search_box_text")
            }
            if (prioritized != null) {
                return if (prioritized.isEnabled) TargetResolver.MatchResult.Unique(prioritized) else TargetResolver.MatchResult.Disabled(prioritized)
            }
            return TargetResolver.MatchResult.Ambiguous(exactChromeMatches)
        }

        // Fallback: check clickable address bar launcher on Chrome home/NTP before it turns editable
        val clickableBar = snapshot.elements.filter { el ->
            val resId = el.viewIdResourceName?.lowercase().orEmpty()
            val label = (el.accessibleName ?: el.hint ?: "").lowercase().trim()
            el.isClickable && el.isVisible && (
                resId.endsWith("search_box_text") ||
                    resId.endsWith("url_bar") ||
                    knownHints.any { label.contains(it) }
                )
        }
        if (clickableBar.size == 1) {
            return TargetResolver.MatchResult.Unique(clickableBar.first())
        }
        return TargetResolver.MatchResult.NotFound
    }

    fun findTabSwitcherButton(snapshot: ActionableSnapshot): TargetResolver.MatchResult {
        val candidates = snapshot.elements.filter { el ->
            val resId = el.viewIdResourceName?.lowercase().orEmpty()
            val label = (el.accessibleName ?: "").lowercase()
            el.isClickable && el.isVisible && (
                resId.endsWith("tab_switcher_button") ||
                    label.contains("switch or close tabs") ||
                    label.contains("open tabs") ||
                    label == "tabs" ||
                    label.contains("tab switcher")
                )
        }
        return when {
            candidates.isEmpty() -> TargetResolver.MatchResult.NotFound
            candidates.size == 1 -> {
                val c = candidates.first()
                if (c.isEnabled) TargetResolver.MatchResult.Unique(c) else TargetResolver.MatchResult.Disabled(c)
            }
            else -> TargetResolver.MatchResult.Ambiguous(candidates)
        }
    }

    fun findAccessibleTabCards(snapshot: ActionableSnapshot): List<ActionableElement> {
        return snapshot.elements.filter { el ->
            if (!el.isVisible || !el.isClickable || el.isUnlabelled) return@filter false
            val resId = el.viewIdResourceName?.lowercase().orEmpty()
            val label = el.accessibleName.orEmpty().lowercase()
            val isToolbarControl = label in setOf("new tab", "more options", "close", "search tabs", "incognito")
            if (isToolbarControl) return@filter false

            resId.contains("tab_grid_card") ||
                resId.contains("tab_list_card") ||
                el.role == "tab" ||
                (label.startsWith("close ") && label.endsWith(" tab")) ||
                (!resId.contains("toolbar") && !resId.contains("menu") && el.role in setOf("clickable", "tab"))
        }.distinctBy { it.accessibleName }
    }

    fun selectTabCard(
        snapshot: ActionableSnapshot,
        targetName: String?,
        ordinal: Int?,
    ): TargetResolver.MatchResult {
        val cards = findAccessibleTabCards(snapshot)
        if (cards.isEmpty()) return TargetResolver.MatchResult.NotFound

        if (targetName.isNullOrBlank() && ordinal != null && ordinal >= 1) {
            val idx = ordinal - 1
            return if (idx < cards.size) {
                TargetResolver.MatchResult.Unique(cards[idx])
            } else {
                TargetResolver.MatchResult.NotFound
            }
        }
        return targetResolver.resolve(
            targetName = targetName.orEmpty(),
            elements = cards,
            requiredAction = NodeExtractor.ACTION_CLICK,
            ordinal = ordinal,
        )
    }

    fun findLinks(snapshot: ActionableSnapshot): List<ActionableElement> {
        return snapshot.elements.filter { el ->
            el.isVisible &&
                !el.isUnlabelled &&
                (el.role == "link" || !el.targetUrlMetadata.isNullOrBlank()) &&
                NodeExtractor.ACTION_CLICK in el.supportedActions
        }
    }

    fun matchLink(
        snapshot: ActionableSnapshot,
        targetName: String,
        ordinal: Int?,
    ): TargetResolver.MatchResult {
        // Pool includes all clickable, visible, labelled elements so filter chips, tabs (e.g. Images, Videos), and buttons match
        val pool = snapshot.elements.filter { el ->
            el.isVisible && el.isClickable && !el.isUnlabelled
        }
        return targetResolver.resolve(
            targetName = targetName,
            elements = pool,
            requiredAction = NodeExtractor.ACTION_CLICK,
            preferredRoles = setOf("link", "button", "tab", "clickable"),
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
        val scrollables = snapshot.elements.filter {
            it.isVisible && it.isScrollable && requiredAction in it.supportedActions
        }
        if (scrollables.size <= 1) return scrollables

        // Prefer primary webpage WebView scroll container over secondary widgets
        val webViews = scrollables.filter { el ->
            val cls = el.locator.fingerprint.className?.lowercase().orEmpty()
            "webview" in cls || el.viewIdResourceName == null
        }
        return if (webViews.size == 1) webViews else scrollables
    }

    companion object {
        const val ADAPTER_ID = "ChromeAdapter"
        const val PACKAGE_NAME = "com.android.chrome"
    }
}
