package com.azaad.app.accessibility

import android.view.accessibility.AccessibilityNodeInfo
import java.util.UUID

class ActionableSnapshotBuilder(
    private val nodeExtractor: NodeExtractor = NodeExtractor(),
) {
    fun build(
        root: AccessibilityNodeInfo?,
        fallbackPackage: String?,
        screenGeneration: Long = 0L,
        windows: List<WindowContext> = emptyList(),
    ): ActionableSnapshot? {
        val rootNode = root ?: return null
        val pkg = rootNode.packageName?.toString() ?: fallbackPackage ?: return null
        val rawElements = mutableListOf<ActionableElement>()
        val childrenByParent = mutableMapOf<String, MutableList<String>>()
        val path = ArrayList<Int>(16)
        val focusedInputNode = runCatching { rootNode.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        var focusedCandId: String? = null
        val tempRect = android.graphics.Rect()

        traverse(
            node = rootNode,
            packageName = pkg,
            path = path,
            out = rawElements,
            childrenByParent = childrenByParent,
            parentCandidateId = null,
            focusedInputNode = focusedInputNode,
            onFocusedCandidateFound = { if (focusedCandId == null) focusedCandId = it },
            depth = 0,
            tempRect = tempRect,
        )

        val elements = rawElements.map { el ->
            val children = childrenByParent[el.candidateId]
            if (children.isNullOrEmpty()) el else el.copy(childCandidateIds = children.toList())
        }

        return ActionableSnapshot(
            snapshotId = UUID.randomUUID().toString(),
            packageName = pkg,
            timestampMs = System.currentTimeMillis(),
            elements = elements,
            screenGeneration = screenGeneration,
            windows = windows,
            focusedInputCandidateId = focusedCandId ?: elements.firstOrNull { it.isFocused && it.isEditable }?.candidateId,
        )
    }

    private fun traverse(
        node: AccessibilityNodeInfo,
        packageName: String,
        path: MutableList<Int>,
        out: MutableList<ActionableElement>,
        childrenByParent: MutableMap<String, MutableList<String>>,
        parentCandidateId: String?,
        focusedInputNode: AccessibilityNodeInfo?,
        onFocusedCandidateFound: (String) -> Unit,
        depth: Int,
        tempRect: android.graphics.Rect,
    ) {
        if (depth > MAX_TREE_DEPTH || out.size >= MAX_ELEMENTS) return

        var nextParentId = parentCandidateId
        if (nodeExtractor.isActionableNode(node)) {
            val role = nodeExtractor.inferRole(node)
            val label = nodeExtractor.extractOwnLabel(node)
            val hint = nodeExtractor.extractHint(node)
            val viewId = node.viewIdResourceName?.trim()?.takeIf { it.isNotEmpty() }
            val candId = "cand-${out.size + 1}"
            val nodeIsFocused = node.isFocused || (focusedInputNode != null && node == focusedInputNode)
            if (nodeIsFocused && node.isEditable) {
                onFocusedCandidateFound(candId)
            }
            val locator = NodeLocator(
                childIndexPath = path.toList(),
                fingerprint = NodeFingerprint(
                    className = node.className?.toString(),
                    viewIdResourceName = viewId,
                    role = role,
                    accessibleName = label,
                    isEditable = node.isEditable,
                    isClickable = node.isClickable,
                    isScrollable = node.isScrollable,
                ),
            )
            out.add(
                ActionableElement(
                    candidateId = candId,
                    role = role,
                    accessibleName = label,
                    hint = hint,
                    packageName = node.packageName?.toString() ?: packageName,
                    isClickable = node.isClickable,
                    isLongClickable = node.isLongClickable,
                    isEditable = node.isEditable,
                    isEnabled = node.isEnabled,
                    isVisible = node.isVisibleToUser,
                    isCheckable = node.isCheckable,
                    isChecked = if (node.isCheckable) node.isChecked else null,
                    isScrollable = node.isScrollable,
                    isPassword = node.isPassword,
                    supportedActions = nodeExtractor.extractSupportedActions(node),
                    viewIdResourceName = viewId,
                    targetUrlMetadata = nodeExtractor.extractOptionalTargetUrl(node),
                    locator = locator,
                    isFocused = nodeIsFocused,
                    isAccessibilityFocused = node.isAccessibilityFocused,
                    isFocusable = node.isFocusable,
                    isSelected = node.isSelected,
                    windowId = node.windowId,
                    parentCandidateId = parentCandidateId,
                    bounds = run {
                        node.getBoundsInScreen(tempRect)
                        if (tempRect.width() > 0 && tempRect.height() > 0) {
                            ElementBounds(
                                width = tempRect.width(),
                                height = tempRect.height(),
                                left = tempRect.left,
                                top = tempRect.top,
                                right = tempRect.right,
                                bottom = tempRect.bottom,
                            )
                        } else {
                            null
                        }
                    },
                ),
            )
            if (parentCandidateId != null) {
                childrenByParent.getOrPut(parentCandidateId) { mutableListOf() }.add(candId)
            }
            nextParentId = candId
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            path.add(i)
            traverse(
                node = child,
                packageName = packageName,
                path = path,
                out = out,
                childrenByParent = childrenByParent,
                parentCandidateId = nextParentId,
                focusedInputNode = focusedInputNode,
                onFocusedCandidateFound = onFocusedCandidateFound,
                depth = depth + 1,
                tempRect = tempRect,
            )
            path.removeAt(path.lastIndex)
        }
    }

    companion object {
        private const val MAX_TREE_DEPTH = 64
        private const val MAX_ELEMENTS = 600
    }
}
