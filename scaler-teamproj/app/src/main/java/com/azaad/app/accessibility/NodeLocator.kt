package com.azaad.app.accessibility

import android.view.accessibility.AccessibilityNodeInfo

data class NodeFingerprint(
    val className: String?,
    val viewIdResourceName: String?,
    val role: String,
    val accessibleName: String?,
    val isEditable: Boolean,
    val isClickable: Boolean,
    val isScrollable: Boolean,
)

/**
 * Stores a temporary child-index path and structural fingerprint so a live
 * AccessibilityNodeInfo can be reacquired from a fresh root without caching stale nodes
 * or storing screen coordinates.
 */
data class NodeLocator(
    val childIndexPath: List<Int>,
    val fingerprint: NodeFingerprint,
) {
    fun reacquireFromRoot(
        root: AccessibilityNodeInfo?,
        labelExtractor: (AccessibilityNodeInfo) -> String?,
    ): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo = root ?: return null
        for (index in childIndexPath) {
            if (index < 0 || index >= current.childCount) {
                return null
            }
            val child = current.getChild(index) ?: return null
            current = child
        }
        return if (matchesFingerprint(current, labelExtractor)) current else null
    }

    private fun matchesFingerprint(
        node: AccessibilityNodeInfo,
        labelExtractor: (AccessibilityNodeInfo) -> String?,
    ): Boolean {
        val nodeClass = node.className?.toString()
        if (fingerprint.className != null && nodeClass != fingerprint.className) {
            return false
        }
        if (fingerprint.viewIdResourceName != null &&
            node.viewIdResourceName != fingerprint.viewIdResourceName
        ) {
            return false
        }
        if (node.isEditable != fingerprint.isEditable) return false
        if (node.isClickable != fingerprint.isClickable) return false
        if (node.isScrollable != fingerprint.isScrollable) return false

        val currentLabel = labelExtractor(node)
        if (fingerprint.accessibleName != null && currentLabel != fingerprint.accessibleName) {
            return false
        }
        return true
    }
}
