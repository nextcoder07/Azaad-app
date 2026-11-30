package com.azaad.app.accessibility

import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo

data class ElementBounds(
    val width: Int,
    val height: Int,
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
) {
    val hasScreenRect: Boolean
        get() = right > left && bottom > top
    val centerX: Float
        get() = (left + right) / 2f
    val centerY: Float
        get() = (top + bottom) / 2f
}

data class ActionableElement(
    val candidateId: String,
    val role: String,
    val accessibleName: String?,
    val hint: String?,
    val packageName: String,
    val isClickable: Boolean,
    val isLongClickable: Boolean,
    val isEditable: Boolean,
    val isEnabled: Boolean,
    val isVisible: Boolean,
    val isCheckable: Boolean,
    val isChecked: Boolean?,
    val isScrollable: Boolean,
    val isPassword: Boolean,
    val supportedActions: Set<String>,
    val viewIdResourceName: String? = null,
    val targetUrlMetadata: String? = null,
    val locator: NodeLocator,
    val isFocused: Boolean = false,
    val isAccessibilityFocused: Boolean = false,
    val isFocusable: Boolean = false,
    val isSelected: Boolean = false,
    val windowId: Int = -1,
    val parentCandidateId: String? = null,
    val childCandidateIds: List<String> = emptyList(),
    val bounds: ElementBounds? = null,
) {
    val isUnlabelled: Boolean
        get() = accessibleName.isNullOrBlank() && hint.isNullOrBlank()
}

data class ActionableSnapshot(
    val snapshotId: String,
    val packageName: String,
    val timestampMs: Long,
    val elements: List<ActionableElement>,
    val screenGeneration: Long = 0L,
    val windows: List<WindowContext> = emptyList(),
    val focusedInputCandidateId: String? = null,
)

/**
 * Extracts strictly interactive controls and their own labels/hints.
 * Never extracts general paragraphs, article bodies, chat messages, coordinates,
 * or existing editable text-field values.
 */
class NodeExtractor {
    fun inferRole(node: AccessibilityNodeInfo): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val roleDesc = node.paneTitle?.toString()
            if (!roleDesc.isNullOrBlank() && node.isHeading) {
                return "heading"
            }
        }
        val extrasRole = (node.extras?.getString("AccessibilityNodeInfo.roleDescription")
            ?: node.extras?.getString("AccessibilityNodeInfo.chromeRole"))
            ?.lowercase()
            ?.trim()
        if (!extrasRole.isNullOrBlank()) {
            when {
                "link" in extrasRole -> return "link"
                "tab" in extrasRole -> return "tab"
                "button" in extrasRole -> return "button"
                "switch" in extrasRole -> return "switch"
                "checkbox" in extrasRole -> return "checkbox"
                "menu" in extrasRole -> return "menu"
            }
        }
        val cls = node.className?.toString()?.lowercase().orEmpty()
        return when {
            node.isEditable || "edittext" in cls -> "textfield"
            "switch" in cls -> "switch"
            "checkbox" in cls -> "checkbox"
            "radiobutton" in cls -> "radio"
            "tab" in cls -> "tab"
            "button" in cls -> "button"
            "spinner" in cls -> "dropdown"
            node.isScrollable -> "scrollable"
            node.isClickable -> "clickable"
            else -> "control"
        }
    }

    fun isActionableNode(node: AccessibilityNodeInfo): Boolean {
        if (!node.isVisibleToUser) return false
        val role = inferRole(node)
        val hasAction = node.isClickable ||
            node.isLongClickable ||
            node.isEditable ||
            node.isCheckable ||
            node.isScrollable ||
            role in setOf("button", "link", "tab", "switch", "checkbox", "radio", "dropdown", "menu", "textfield")
        return hasAction
    }

    fun extractOwnLabel(node: AccessibilityNodeInfo): String? {
        val desc = node.contentDescription?.toString()?.trim()
        if (!desc.isNullOrBlank()) return desc

        // Never read existing text of editable fields into snapshots.
        if (!node.isEditable) {
            val text = node.text?.toString()?.trim()
            if (!text.isNullOrBlank() && text.length <= MAX_LABEL_LENGTH) {
                return text
            }
            val descendantLabel = collectDirectControlLabel(node, depth = 0)
            if (!descendantLabel.isNullOrBlank()) return descendantLabel
        }
        return null
    }

    fun extractHint(node: AccessibilityNodeInfo): String? {
        if (!node.isEditable) return null
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()?.trim()
        } else {
            null
        }
        if (!hint.isNullOrBlank()) return hint
        val desc = node.contentDescription?.toString()?.trim()
        return desc?.takeIf { it.isNotBlank() }
    }

    fun extractSupportedActions(node: AccessibilityNodeInfo): Set<String> {
        val actions = LinkedHashSet<String>()
        for (action in node.actionList) {
            when (action.id) {
                AccessibilityNodeInfo.ACTION_CLICK -> actions.add(ACTION_CLICK)
                AccessibilityNodeInfo.ACTION_LONG_CLICK -> actions.add(ACTION_LONG_CLICK)
                AccessibilityNodeInfo.ACTION_FOCUS -> actions.add(ACTION_FOCUS)
                AccessibilityNodeInfo.ACTION_SET_TEXT -> actions.add(ACTION_SET_TEXT)
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> actions.add(ACTION_SCROLL_FORWARD)
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> actions.add(ACTION_SCROLL_BACKWARD)
                AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id -> actions.add(ACTION_IME_ENTER)
            }
        }
        if (node.isClickable) actions.add(ACTION_CLICK)
        if (node.isLongClickable) actions.add(ACTION_LONG_CLICK)
        if (node.isScrollable) {
            // Keep scroll actions only if reported or standard scroll flags are active.
            if (ACTION_SCROLL_FORWARD !in actions &&
                (node.actions and AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) != 0
            ) {
                actions.add(ACTION_SCROLL_FORWARD)
            }
            if (ACTION_SCROLL_BACKWARD !in actions &&
                (node.actions and AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) != 0
            ) {
                actions.add(ACTION_SCROLL_BACKWARD)
            }
        }
        return actions
    }

    fun extractOptionalTargetUrl(node: AccessibilityNodeInfo): String? {
        val extras = node.extras ?: return null
        val raw = extras.getString("AccessibilityNodeInfo.chromeTargetUrl")
            ?: extras.getString("AccessibilityNodeInfo.targetUrl")
            ?: extras.getString("targetUrl")
            ?: return null
        val trimmed = raw.trim()
        return trimmed.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }

    private fun collectDirectControlLabel(node: AccessibilityNodeInfo, depth: Int): String? {
        if (depth >= 4) return null
        val parts = mutableListOf<String>()
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (child.isEditable || child.isScrollable) continue
            // Skip nested separate clickable controls unless it's just a label inside this row.
            if (child.isClickable && depth > 0) continue

            val childDesc = child.contentDescription?.toString()?.trim()
            val childText = child.text?.toString()?.trim()
            val chosen = when {
                !childText.isNullOrBlank() && childText.length <= MAX_LABEL_LENGTH -> childText
                !childDesc.isNullOrBlank() && childDesc.length <= MAX_LABEL_LENGTH -> childDesc
                else -> collectDirectControlLabel(child, depth + 1)
            }
            if (!chosen.isNullOrBlank()) {
                parts.add(chosen)
            }
            if (parts.size >= 3) break
        }
        val combined = parts.distinct().joinToString(" ").trim()
        return combined.takeIf { it.isNotBlank() && it.length <= MAX_LABEL_LENGTH }
    }

    companion object {
        private const val MAX_LABEL_LENGTH = 120

        const val ACTION_CLICK = "CLICK"
        const val ACTION_LONG_CLICK = "LONG_CLICK"
        const val ACTION_FOCUS = "FOCUS"
        const val ACTION_SET_TEXT = "SET_TEXT"
        const val ACTION_SCROLL_FORWARD = "SCROLL_FORWARD"
        const val ACTION_SCROLL_BACKWARD = "SCROLL_BACKWARD"
        const val ACTION_IME_ENTER = "IME_ENTER"
    }
}
