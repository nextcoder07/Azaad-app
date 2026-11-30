package com.azaad.app.runtime

import com.azaad.app.accessibility.ActionableElement
import com.azaad.app.accessibility.ActionableSnapshot

/**
 * Authoritative high-level screen context maintained by ScreenIntelligenceEngine.
 * Explicitly separates raw accessibility tree evidence from high-level understanding
 * of screen identity, relevant visible content, interactive elements, and containers.
 */
data class CurrentScreenContext(
    val generation: Long = 0L,
    val packageName: String? = null,
    val appDisplayName: String? = null,
    val screenIdentity: String? = null,
    val relevantVisibleContent: List<String> = emptyList(),
    val interactiveHierarchy: List<ActionableElement> = emptyList(),
    val focusedField: ActionableElement? = null,
    val menusAndDialogs: List<ActionableElement> = emptyList(),
    val scrollContainers: List<ActionableElement> = emptyList(),
    val rawSnapshot: ActionableSnapshot? = null,
    val timestampMs: Long = System.currentTimeMillis(),
) {
    val isAvailable: Boolean
        get() = packageName != null && (rawSnapshot != null || interactiveHierarchy.isNotEmpty())
}
