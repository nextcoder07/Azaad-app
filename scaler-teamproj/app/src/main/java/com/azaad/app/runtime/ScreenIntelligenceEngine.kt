package com.azaad.app.runtime

import com.azaad.app.accessibility.ActionableElement
import com.azaad.app.accessibility.ActionableSnapshot
import com.azaad.app.accessibility.SnapshotManager
import com.azaad.app.adapters.AdapterRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

/**
 * Screen Intelligence Engine (Logical Engine 1):
 * Maintains the currently observed application context (CurrentScreenContext).
 * Event-driven from Android accessibility events, not a polling or scanning loop.
 * Maintains foreground app, current screen section, relevant visible content,
 * interactive hierarchy, focused field, dialogs/menus, and screen generation.
 *
 * This engine does not make decisions about what the user wants.
 */
class ScreenIntelligenceEngine(
    private val snapshotManager: SnapshotManager,
    private val adapterRegistry: AdapterRegistry,
) {
    private val generationCounter = AtomicLong(0L)

    private val _currentScreenContext = MutableStateFlow(CurrentScreenContext())
    val currentScreenContext: StateFlow<CurrentScreenContext> = _currentScreenContext.asStateFlow()

    fun onScreenObserved(
        packageName: String?,
        snapshot: ActionableSnapshot? = null,
    ): CurrentScreenContext {
        val prev = _currentScreenContext.value
        val activeWindowPkg = com.azaad.app.accessibility.AzaadAccessibilityService.instance?.activePackageName()
        val resolvedPackage = com.azaad.app.accessibility.ScreenObserver.resolveForegroundPackage(
            eventPackage = packageName,
            activeWindowPackage = activeWindowPkg ?: snapshot?.packageName,
            previousPackage = prev.packageName,
        )
        if (com.azaad.app.accessibility.ScreenObserver.isTransientOverlayPackage(packageName) &&
            resolvedPackage != null &&
            resolvedPackage == prev.packageName &&
            snapshot == null
        ) {
            return prev
        }

        val isLauncher = resolvedPackage?.contains("launcher", ignoreCase = true) == true
        val wasLauncher = prev.packageName?.contains("launcher", ignoreCase = true) == true
        if (isLauncher && wasLauncher && snapshot == null) {
            // Suppress continuous launcher layout animations from bumping generation
            return prev
        }
        val activeSnapshot = snapshot ?: snapshotManager.getCurrentOrBuild()
        val elements = activeSnapshot?.elements ?: emptyList()

        val focused = elements.firstOrNull { (it.isFocused || it.isAccessibilityFocused) && it.isEditable && it.isEnabled }
            ?: elements.firstOrNull { it.isEditable && it.isEnabled }
        val menus = elements.filter { it.role == "menu" || it.role == "dialog" || it.role == "popup" }
        val scrollContainers = elements.filter { it.isScrollable }

        val meaningfulChange = resolvedPackage != prev.packageName ||
            elements.size != prev.interactiveHierarchy.size ||
            focused?.accessibleName != prev.focusedField?.accessibleName ||
            focused?.candidateId != prev.focusedField?.candidateId
        val gen = generationCounter.incrementAndGet()
        val adapter = resolvedPackage?.let { adapterRegistry.findAdapterByPackage(it) }
        val appDisplayName = when {
            adapter != null -> adapter.displayName
            resolvedPackage == "com.azaad.app" -> "Azaad"
            resolvedPackage != null -> resolvedPackage
            else -> null
        }

        val visibleContent = buildRelevantContent(elements, appDisplayName)
        val screenIdentity = buildScreenIdentity(appDisplayName, resolvedPackage, elements)

        val newContext = CurrentScreenContext(
            generation = gen,
            packageName = resolvedPackage,
            appDisplayName = appDisplayName,
            screenIdentity = screenIdentity,
            relevantVisibleContent = visibleContent,
            interactiveHierarchy = elements,
            focusedField = focused,
            menusAndDialogs = menus,
            scrollContainers = scrollContainers,
            rawSnapshot = activeSnapshot,
            timestampMs = System.currentTimeMillis(),
        )

        _currentScreenContext.value = newContext
        _currentScreenContext.value = newContext
        if (meaningfulChange) {
            com.azaad.app.core.AzaadLogger.logScreenContext(
                activePackage = resolvedPackage,
                generation = gen,
                elementCount = elements.size,
                focusedField = focused?.accessibleName,
            )
        }
        return newContext
    }

    fun getCurrentContext(): CurrentScreenContext = _currentScreenContext.value

    fun refreshFromSnapshot(): CurrentScreenContext {
        val snapshot = snapshotManager.refreshSnapshot()
        return onScreenObserved(snapshot?.packageName, snapshot)
    }

    private fun buildRelevantContent(
        elements: List<ActionableElement>,
        appDisplayName: String?,
    ): List<String> {
        val content = mutableListOf<String>()
        if (!appDisplayName.isNullOrBlank()) {
            content.add("App: $appDisplayName")
        }
        elements.forEach { elem ->
            val label = elem.accessibleName?.trim()
            val hint = elem.hint?.trim()
            if (!label.isNullOrEmpty() && label.length in 2..120 && label !in content) {
                content.add(label)
            }
            if (!hint.isNullOrEmpty() && hint.length in 2..120 && hint !in content) {
                content.add(hint)
            }
        }
        return content.take(30)
    }

    private fun buildScreenIdentity(
        appDisplayName: String?,
        packageName: String?,
        elements: List<ActionableElement>,
    ): String {
        val appName = appDisplayName ?: packageName ?: "Unknown App"
        val topHeading = elements.firstOrNull { it.role == "heading" }?.accessibleName
        return if (!topHeading.isNullOrBlank()) {
            "$appName > $topHeading"
        } else {
            appName
        }
    }
}
