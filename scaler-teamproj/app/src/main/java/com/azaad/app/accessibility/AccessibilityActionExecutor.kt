package com.azaad.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.azaad.app.core.AzaadErrorCode
import com.azaad.app.core.AzaadFailure

sealed class ExecutionOutcome {
    data object ActionAccepted : ExecutionOutcome()
    data class Rejected(val failure: AzaadFailure) : ExecutionOutcome()
}

/**
 * Performs validated Android AccessibilityNodeInfo and global navigation actions
 * by reacquiring a fresh live node from the active window root immediately prior to execution.
 */
class AccessibilityActionExecutor(
    private val snapshotManager: SnapshotManager,
) {
    fun performClick(snapshotId: String, candidateId: String): ExecutionOutcome =
        performNodeAction(
            snapshotId = snapshotId,
            candidateId = candidateId,
            actionId = AccessibilityNodeInfo.ACTION_CLICK,
            requiredActionName = NodeExtractor.ACTION_CLICK,
        )

    /** Dispatches a screen-pixel tap gesture for visually grounded targets without accessibility nodes. */
    fun performGestureTap(x: Float, y: Float): ExecutionOutcome {
        val service = AzaadAccessibilityService.instance
            ?: return ExecutionOutcome.Rejected(
                AzaadFailure(
                    code = AzaadErrorCode.ACCESSIBILITY_DISABLED,
                    message = "Azaad Accessibility Service is not enabled.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        val ok = service.performTapGesture(x, y)
        return if (ok) {
            ExecutionOutcome.ActionAccepted
        } else {
            ExecutionOutcome.Rejected(
                AzaadFailure(
                    code = AzaadErrorCode.ACTION_REJECTED,
                    message = "Coordinate gesture tap was rejected or cancelled.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }
    }

    fun performLongClick(snapshotId: String, candidateId: String): ExecutionOutcome =
        performNodeAction(
            snapshotId = snapshotId,
            candidateId = candidateId,
            actionId = AccessibilityNodeInfo.ACTION_LONG_CLICK,
            requiredActionName = NodeExtractor.ACTION_LONG_CLICK,
        )

    fun performFocus(snapshotId: String, candidateId: String): ExecutionOutcome =
        performNodeAction(
            snapshotId = snapshotId,
            candidateId = candidateId,
            actionId = AccessibilityNodeInfo.ACTION_FOCUS,
            requiredActionName = NodeExtractor.ACTION_FOCUS,
        )

    fun performSetText(
        snapshotId: String,
        candidateId: String,
        text: String,
        requireEmptyBeforeInsert: Boolean,
    ): ExecutionOutcome {
        val candidate = snapshotManager.findCandidate(snapshotId, candidateId)
            ?: return staleSnapshotFailure()
        if (!candidate.isEnabled || !candidate.isEditable) {
            return ExecutionOutcome.Rejected(
                AzaadFailure(
                    code = AzaadErrorCode.UNSUPPORTED_ACTION,
                    message = "That text field is not editable or enabled.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }
        val liveNode = snapshotManager.reacquireLiveNode(snapshotId, candidateId)
            ?: return staleSnapshotFailure()

        if (requireEmptyBeforeInsert && !isNodeEmpty(liveNode)) {
            return ExecutionOutcome.Rejected(
                AzaadFailure(
                    code = AzaadErrorCode.ACTION_REJECTED,
                    message = "This field already has text. Clear it manually before dictating.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val accepted = liveNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        return if (accepted) {
            ExecutionOutcome.ActionAccepted
        } else {
            ExecutionOutcome.Rejected(
                AzaadFailure(
                    code = AzaadErrorCode.ACTION_REJECTED,
                    message = "The application rejected text entry into that field.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }
    }

    fun performImeEnter(snapshotId: String, candidateId: String): ExecutionOutcome {
        val liveNode = snapshotManager.reacquireLiveNode(snapshotId, candidateId)
            ?: return staleSnapshotFailure()
        val imeActionId = AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
        val accepted = liveNode.performAction(imeActionId)
        return if (accepted) {
            ExecutionOutcome.ActionAccepted
        } else {
            ExecutionOutcome.Rejected(
                AzaadFailure(
                    code = AzaadErrorCode.ACTION_REJECTED,
                    message = "Keyboard submit action was not accepted.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }
    }

    /**
     * Inspects the active soft-keyboard window and all interactive windows for an accessible
     * Search, Go, or Enter key and clicks it without using coordinates.
     */
    fun performKeyboardSubmitFromImeWindow(): ExecutionOutcome {
        val service = AzaadAccessibilityService.instance
            ?: return ExecutionOutcome.Rejected(
                AzaadFailure(
                    code = AzaadErrorCode.ACCESSIBILITY_DISABLED,
                    message = "Accessibility service is not available.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )

        val candidateRoots = buildList {
            service.inputMethodRootNode()?.let { add(it) }
            service.windows?.forEach { win ->
                win.root?.let { add(it) }
            }
            service.activeRootNode()?.let { add(it) }
        }.distinct()

        for (root in candidateRoots) {
            val submitKey = findBestImeSubmitNode(root)
            if (submitKey != null) {
                val accepted = submitKey.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                if (accepted) {
                    return ExecutionOutcome.ActionAccepted
                }
            }
        }

        return ExecutionOutcome.Rejected(
            AzaadFailure(
                code = AzaadErrorCode.UNSUPPORTED_ACTION,
                message = "No Search, Go, or Enter button was exposed on the keyboard.",
                retryAllowed = false,
                stopTask = true,
                canResumePendingTask = false,
            ),
        )
    }

    private fun findBestImeSubmitNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val preferredLabels = listOf("search", "go", "enter", "send", "done", "next")
        val matches = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0

        while (queue.isNotEmpty() && visited < 300) {
            val node = queue.removeFirst()
            visited++
            val isClickable = node.isClickable || node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
            if (node.isVisibleToUser && node.isEnabled && isClickable) {
                val label = (node.contentDescription?.toString() ?: node.text?.toString() ?: "")
                    .trim()
                    .lowercase()
                val viewId = node.viewIdResourceName?.lowercase().orEmpty()
                val priority = preferredLabels.indexOfFirst { key ->
                    label == key || label.startsWith("$key ") || label.endsWith(" $key") || viewId.contains(key)
                }
                if (priority >= 0) {
                    matches.add(priority to node)
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.addLast(it) }
            }
        }
        return matches.minByOrNull { it.first }?.second
    }

    fun performScroll(snapshotId: String, candidateId: String, forward: Boolean): ExecutionOutcome {
        val actionId = if (forward) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        val actionName = if (forward) {
            NodeExtractor.ACTION_SCROLL_FORWARD
        } else {
            NodeExtractor.ACTION_SCROLL_BACKWARD
        }
        return performNodeAction(
            snapshotId = snapshotId,
            candidateId = candidateId,
            actionId = actionId,
            requiredActionName = actionName,
        )
    }

    fun performScrollForward(snapshotId: String, candidateId: String): ExecutionOutcome =
        performScroll(snapshotId, candidateId, forward = true)

    fun performScrollBackward(snapshotId: String, candidateId: String): ExecutionOutcome =
        performScroll(snapshotId, candidateId, forward = false)

    fun performGlobalBack(): ExecutionOutcome {
        val service = AzaadAccessibilityService.instance
            ?: return ExecutionOutcome.Rejected(
                AzaadFailure(
                    code = AzaadErrorCode.ACCESSIBILITY_DISABLED,
                    message = "Azaad Accessibility Service is not enabled.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        val ok = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        return if (ok) {
            ExecutionOutcome.ActionAccepted
        } else {
            ExecutionOutcome.Rejected(
                AzaadFailure(
                    code = AzaadErrorCode.ACTION_REJECTED,
                    message = "Back navigation was not accepted.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }
    }

    fun performGlobalHome(): ExecutionOutcome {
        val service = AzaadAccessibilityService.instance
            ?: return ExecutionOutcome.Rejected(
                AzaadFailure(
                    code = AzaadErrorCode.ACCESSIBILITY_DISABLED,
                    message = "Azaad Accessibility Service is not enabled.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        val ok = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        return if (ok) {
            ExecutionOutcome.ActionAccepted
        } else {
            ExecutionOutcome.Rejected(
                AzaadFailure(
                    code = AzaadErrorCode.ACTION_REJECTED,
                    message = "Home navigation was not accepted.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }
    }

    fun isEditableNodeCurrentlyEmpty(snapshotId: String, candidateId: String): Boolean? {
        val liveNode = snapshotManager.reacquireLiveNode(snapshotId, candidateId) ?: return null
        return isNodeEmpty(liveNode)
    }

    fun verifyEditableMatchesExact(snapshotId: String, candidateId: String, expectedText: String): Boolean {
        val liveNode = snapshotManager.reacquireLiveNode(snapshotId, candidateId) ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && liveNode.isShowingHintText) {
            return expectedText.isEmpty()
        }
        return liveNode.text?.toString() == expectedText
    }

    private fun isNodeEmpty(node: AccessibilityNodeInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText) {
            return true
        }
        val current = node.text?.toString()
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()
        } else {
            null
        }
        if (current.isNullOrEmpty()) return true
        if (!hint.isNullOrEmpty() && current == hint) return true
        return false
    }

    private fun performNodeAction(
        snapshotId: String,
        candidateId: String,
        actionId: Int,
        requiredActionName: String,
    ): ExecutionOutcome {
        val candidate = snapshotManager.findCandidate(snapshotId, candidateId)
            ?: return staleSnapshotFailure()
        if (!candidate.isEnabled) {
            return ExecutionOutcome.Rejected(
                AzaadFailure(
                    code = AzaadErrorCode.TARGET_DISABLED,
                    message = "That control is currently disabled.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }
        val liveNode = snapshotManager.reacquireLiveNode(snapshotId, candidateId)
            ?: return staleSnapshotFailure()

        if (actionId == AccessibilityNodeInfo.ACTION_CLICK) {
            if (requiredActionName in candidate.supportedActions && liveNode.performAction(actionId)) {
                return ExecutionOutcome.ActionAccepted
            }
            val clickableAncestor = findClickableAncestor(liveNode)
            if (clickableAncestor != null && clickableAncestor.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return ExecutionOutcome.ActionAccepted
            }
            val service = AzaadAccessibilityService.instance
            if (service != null && liveNode.isVisibleToUser) {
                val rect = android.graphics.Rect()
                liveNode.getBoundsInScreen(rect)
                if (rect.width() > 0 && rect.height() > 0 &&
                    service.performTapGesture(rect.exactCenterX(), rect.exactCenterY())
                ) {
                    return ExecutionOutcome.ActionAccepted
                }
            }
            return ExecutionOutcome.Rejected(
                AzaadFailure(
                    code = if (requiredActionName in candidate.supportedActions) AzaadErrorCode.ACTION_REJECTED else AzaadErrorCode.UNSUPPORTED_ACTION,
                    message = "The control rejected click and ancestor/gesture fallbacks were unavailable.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }

        if (requiredActionName !in candidate.supportedActions) {
            return ExecutionOutcome.Rejected(
                AzaadFailure(
                    code = AzaadErrorCode.UNSUPPORTED_ACTION,
                    message = "That control does not support the requested accessibility action.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }

        val accepted = liveNode.performAction(actionId)
        return if (accepted) {
            ExecutionOutcome.ActionAccepted
        } else {
            ExecutionOutcome.Rejected(
                AzaadFailure(
                    code = AzaadErrorCode.ACTION_REJECTED,
                    message = "The control rejected the accessibility action.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }
    }

    /** Walks up at most 3 non-scrollable parent levels to find the clickable container of a child label/icon. */
    fun findClickableAncestor(node: AccessibilityNodeInfo?, maxDepth: Int = 3): AccessibilityNodeInfo? {
        var current = node?.parent
        var depth = 0
        while (current != null && depth < maxDepth) {
            if (current.isVisibleToUser && current.isEnabled && !current.isScrollable) {
                val hasClick = current.isClickable ||
                    current.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
                if (hasClick) {
                    val rect = android.graphics.Rect()
                    current.getBoundsInScreen(rect)
                    // Guard against giant root/screen wrappers swallowing the entire viewport
                    if (rect.height() <= 0 || rect.height() < 900) {
                        return current
                    }
                }
            }
            current = current.parent
            depth++
        }
        return null
    }

    private fun staleSnapshotFailure() = ExecutionOutcome.Rejected(
        AzaadFailure(
            code = AzaadErrorCode.STALE_SNAPSHOT,
            message = "The screen changed before the control could be operated.",
            retryAllowed = true,
            stopTask = false,
            canResumePendingTask = true,
        ),
    )
}
