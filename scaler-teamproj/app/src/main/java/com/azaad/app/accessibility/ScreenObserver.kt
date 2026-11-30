package com.azaad.app.accessibility

import com.azaad.app.adapters.AdapterRegistry
import com.azaad.app.core.SessionState
import com.azaad.app.core.StateController
import com.azaad.app.core.TaskState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Observes AccessibilityEvents only while an Azaad session is active.
 * Marks hierarchy dirty immediately and debounces snapshot refresh by 300 ms.
 */
class ScreenObserver(
    private val stateController: StateController,
    private val snapshotManager: SnapshotManager,
    private val adapterRegistry: AdapterRegistry,
    val foregroundResolver: ForegroundContextResolver = ForegroundContextResolver(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var debounceJob: Job? = null

    private val _lastHierarchyUpdateMs = MutableStateFlow(0L)
    val lastHierarchyUpdateMs: StateFlow<Long> = _lastHierarchyUpdateMs.asStateFlow()

    @Volatile
    private var changeSignal: CompletableDeferred<Unit>? = null

    @Volatile
    var onPackageChanged: ((String?) -> Unit)? = null

    fun onAccessibilityEvent(packageName: String?) {
        val sessionState = stateController.state.value.sessionState
        if (sessionState != SessionState.ACTIVE) return

        val service = AzaadAccessibilityService.instance
        val activeWindowPkg = service?.activePackageName()
        val windowTopology = service?.collectWindowTopology().orEmpty()
        val previousPkg = stateController.state.value.activePackage
        val fg = foregroundResolver.onEventObserved(
            eventPackage = packageName,
            activeWindowPackage = activeWindowPkg,
            windowTopology = windowTopology,
        )
        if (fg.isBiometricBarrier) {
            stateController.setTaskState(TaskState.WAITING_FOR_CONFIRMATION)
            return
        }
        val resolvedPackage = fg.foregroundApplicationPackage ?: resolveForegroundPackage(
            eventPackage = packageName,
            activeWindowPackage = activeWindowPkg,
            previousPackage = previousPkg,
        )
        if (isTransientOverlayPackage(packageName) && resolvedPackage != null && resolvedPackage == previousPkg) {
            return
        }
        if (!resolvedPackage.isNullOrBlank()) {
            onPackageChanged?.invoke(resolvedPackage)
            val adapter = adapterRegistry.findAdapterByPackage(resolvedPackage)
            val appName = when {
                adapter != null -> adapter.displayName
                resolvedPackage == "com.azaad.app" -> "Azaad"
                else -> resolvedPackage
            }
            stateController.setActiveApp(resolvedPackage, appName)
        }

        if (isTransientOverlayPackage(resolvedPackage)) {
            return
        }

        val isLauncher = resolvedPackage?.contains("launcher", ignoreCase = true) == true
        val wasLauncher = previousPkg?.contains("launcher", ignoreCase = true) == true
        if (isLauncher && wasLauncher && stateController.state.value.taskState == TaskState.IDLE) {
            // Avoid continuously refreshing snapshots and overloading accessibility IPC while launcher is idling
            return
        }

        snapshotManager.markDirty()
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(DEBOUNCE_MS)
            if (stateController.state.value.sessionState == SessionState.ACTIVE) {
                snapshotManager.refreshSnapshot()
                _lastHierarchyUpdateMs.value = System.currentTimeMillis()
                changeSignal?.complete(Unit)
                changeSignal = null
            }
        }
    }

    suspend fun awaitHierarchyChange(timeoutMs: Long = 2_500L): Boolean {
        val deferred = CompletableDeferred<Unit>()
        changeSignal = deferred
        return withTimeoutOrNull(timeoutMs) {
            deferred.await()
            true
        } ?: false
    }

    companion object {
        const val DEBOUNCE_MS = 300L

        private val TRANSIENT_PACKAGES = setOf(
            "com.android.systemui",
            "com.samsung.android.honeyboard",
            "com.google.android.inputmethod.latin",
            "com.touchtype.swiftkey",
            "com.microsoft.swiftkey",
        )

        /** System overlays and soft keyboards that emit events without replacing the foreground app. */
        fun isTransientOverlayPackage(packageName: String?): Boolean {
            if (packageName.isNullOrBlank()) return false
            if (packageName in TRANSIENT_PACKAGES) return true
            val lower = packageName.lowercase()
            return lower.contains("inputmethod") ||
                lower.endsWith(".ime") ||
                lower.contains("honeyboard")
        }

        /** Prefers the true active app window or previous app over transient systemui / IME overlays. */
        fun resolveForegroundPackage(
            eventPackage: String?,
            activeWindowPackage: String?,
            previousPackage: String?,
        ): String? {
            if (isTransientOverlayPackage(eventPackage)) {
                val nonTransientActive = activeWindowPackage?.takeUnless { isTransientOverlayPackage(it) }
                if (!nonTransientActive.isNullOrBlank()) return nonTransientActive
                val nonTransientPrev = previousPackage?.takeUnless { isTransientOverlayPackage(it) }
                if (!nonTransientPrev.isNullOrBlank()) return nonTransientPrev
            }
            return eventPackage
                ?: activeWindowPackage?.takeUnless { isTransientOverlayPackage(it) }
                ?: previousPackage
        }
    }
}
