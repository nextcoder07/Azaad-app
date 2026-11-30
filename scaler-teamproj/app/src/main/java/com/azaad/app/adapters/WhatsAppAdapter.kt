package com.azaad.app.adapters

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.azaad.app.accessibility.ActionableElement
import com.azaad.app.accessibility.ActionableSnapshot
import com.azaad.app.accessibility.NodeExtractor
import com.azaad.app.accessibility.TargetResolver
import com.azaad.app.core.ApplicationStatus

class WhatsAppAdapter(
    private val context: Context,
    private val targetResolver: TargetResolver,
) : AppAdapter {
    override val id: String = ADAPTER_ID
    override val displayName: String = "WhatsApp"
    override val packageName: String = PACKAGE_NAME
    override val isPrimary: Boolean = false

    override val supportedOperations: List<String> = listOf(
        "Open WhatsApp",
        "Search accessible contacts by name",
        "Open a unique matching contact",
        "Dictate into an empty message composer",
        "Send only after explicit confirmation",
    )

    override val knownLimitations: List<String> = listOf(
        "Prior messages and conversation history are never read.",
        "Existing message drafts are never overwritten or auto-edited.",
        "Send requires explicit spoken confirmation.",
        "Delivery or recipient receipt is never claimed without independent verification.",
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
        else -> ApplicationStatus.PARTIAL
    }

    fun findContactSearchControl(snapshot: ActionableSnapshot): TargetResolver.MatchResult {
        val editableSearch = snapshot.elements.filter { el ->
            el.isVisible && el.isEditable && (
                el.viewIdResourceName?.lowercase()?.contains("search") == true ||
                    (el.accessibleName ?: el.hint ?: "").lowercase().contains("search")
                )
        }
        if (editableSearch.size == 1) {
            return TargetResolver.MatchResult.Unique(editableSearch.first())
        }
        return targetResolver.resolve(
            targetName = "Search",
            elements = snapshot.elements,
            requiredAction = NodeExtractor.ACTION_CLICK,
            aliases = mapOf("search" to listOf("search contacts", "ask meta ai or search", "search...")),
        )
    }

    fun findContactRow(
        snapshot: ActionableSnapshot,
        contactName: String,
        ordinal: Int?,
    ): TargetResolver.MatchResult {
        val clickableRows = snapshot.elements.filter { el ->
            el.isVisible && el.isClickable && !el.isEditable && !el.isUnlabelled &&
                (el.accessibleName?.lowercase() !in setOf("search", "back", "navigate up", "clear query"))
        }
        return targetResolver.resolve(
            targetName = contactName,
            elements = clickableRows,
            requiredAction = NodeExtractor.ACTION_CLICK,
            ordinal = ordinal,
        )
    }

    fun findComposer(snapshot: ActionableSnapshot): TargetResolver.MatchResult {
        val editables = snapshot.elements.filter { el ->
            el.isVisible && el.isEditable && !el.isPassword
        }
        val composerCandidates = editables.filter { el ->
            val resId = el.viewIdResourceName?.lowercase().orEmpty()
            val label = (el.accessibleName ?: el.hint ?: "").lowercase()
            resId.endsWith("entry") ||
                label.contains("message") ||
                label.contains("type a message")
        }.ifEmpty { editables }

        return when {
            composerCandidates.isEmpty() -> TargetResolver.MatchResult.NotFound
            composerCandidates.size == 1 -> {
                val c = composerCandidates.first()
                if (c.isEnabled) TargetResolver.MatchResult.Unique(c) else TargetResolver.MatchResult.Disabled(c)
            }
            else -> TargetResolver.MatchResult.Ambiguous(composerCandidates)
        }
    }

    fun findSendButton(snapshot: ActionableSnapshot): TargetResolver.MatchResult {
        val resMatch = snapshot.elements.filter { el ->
            el.isVisible && el.isClickable && el.viewIdResourceName?.lowercase()?.endsWith("send") == true
        }
        if (resMatch.size == 1) {
            val c = resMatch.first()
            return if (c.isEnabled) TargetResolver.MatchResult.Unique(c) else TargetResolver.MatchResult.Disabled(c)
        }
        return targetResolver.resolve(
            targetName = "Send",
            elements = snapshot.elements,
            requiredAction = NodeExtractor.ACTION_CLICK,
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

        // Filter out small horizontal chip bars (All, Unread, Favourites, Groups)
        val vertical = scrollables.filter { el ->
            val b = el.bounds
            val isHorizontal = b != null && b.height < 300 && b.width > b.height * 2
            val isChipOrTab = el.viewIdResourceName?.let {
                it.contains("chip", ignoreCase = true) || it.contains("tab", ignoreCase = true)
            } ?: false
            !isHorizontal && !isChipOrTab
        }
        return (vertical.ifEmpty { scrollables }).sortedByDescending { el ->
            (el.bounds?.width ?: 0) * (el.bounds?.height ?: 0)
        }
    }

    companion object {
        const val ADAPTER_ID = "WhatsAppAdapter"
        const val PACKAGE_NAME = "com.whatsapp"
    }
}
