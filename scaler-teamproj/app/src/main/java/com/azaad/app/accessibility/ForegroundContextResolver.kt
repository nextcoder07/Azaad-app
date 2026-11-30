package com.azaad.app.accessibility

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

data class WindowContext(
    val windowId: Int,
    val packageName: String?,
    val windowType: Int,
    val layer: Int,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val isFocused: Boolean,
    val isActive: Boolean,
)

data class ForegroundContextState(
    val foregroundApplicationPackage: String? = null,
    val activeWindowPackage: String? = null,
    val focusedWindowPackage: String? = null,
    val inputMethodPackage: String? = null,
    val systemUiPackage: String? = null,
    val modalWindowPackage: String? = null,
    val overlayPackage: String? = null,
    val activeWindows: List<WindowContext> = emptyList(),
    val isBiometricBarrier: Boolean = false,
    val confidence: Float = 0f,
    val applicationEpoch: Long = 0L,
    val windowEpoch: Long = 0L,
    val screenEpoch: Long = 0L,
    val snapshotRevision: Long = 0L,
    val eventSequence: Long = 0L,
    val lastTransitionMs: Long = 0L,
)

/**
 * Authoritative resolver for active application, windows, modals, IME, and screen epochs.
 * Keeps transient SystemUI / IME events from overwriting the foreground task application
 * or bumping semantic screen generations.
 */
class ForegroundContextResolver {

    private val eventSeq = AtomicLong(0L)
    private val appEpochCounter = AtomicLong(0L)
    private val windowEpochCounter = AtomicLong(0L)
    private val screenEpochCounter = AtomicLong(0L)
    private val snapshotRevCounter = AtomicLong(0L)

    @Volatile
    private var lastSemanticSignature: Int? = null

    private val _state = MutableStateFlow(ForegroundContextState())
    val state: StateFlow<ForegroundContextState> = _state.asStateFlow()

    @Synchronized
    fun onEventObserved(
        eventPackage: String?,
        activeWindowPackage: String? = null,
        focusedWindowPackage: String? = null,
        semanticSignature: Int? = null,
        snapshotBuilt: Boolean = false,
        windowTopology: List<WindowContext> = emptyList(),
    ): ForegroundContextState {
        val seq = eventSeq.incrementAndGet()
        val prev = _state.value

        val topAppWindowPkg = windowTopology.firstOrNull {
            it.windowType == 1 && (it.isActive || it.isFocused) // TYPE_APPLICATION == 1
        }?.packageName ?: activeWindowPackage
        val topImePkg = windowTopology.firstOrNull {
            it.windowType == 2 // TYPE_INPUT_METHOD == 2
        }?.packageName
        val topFocusedWindowPkg = windowTopology.firstOrNull { it.isFocused }?.packageName ?: focusedWindowPackage

        val isImeEvent = isInputMethodPackage(eventPackage)
        val isBiometricEvent = isBiometricPackage(eventPackage) || isBiometricPackage(topAppWindowPkg)
        val isModalDialogEvent = isModalPermissionOrPicker(eventPackage) || isModalPermissionOrPicker(topAppWindowPkg)
        val isSysUiEvent = eventPackage == "com.android.systemui"

        val candidateApp = when {
            isImeEvent -> prev.foregroundApplicationPackage ?: topAppWindowPkg?.takeUnless { isTransient(it) }
            isBiometricEvent -> prev.foregroundApplicationPackage
            isModalDialogEvent -> prev.foregroundApplicationPackage ?: topAppWindowPkg?.takeUnless { isTransient(it) }
            isSysUiEvent -> {
                topAppWindowPkg?.takeUnless { isTransient(it) }
                    ?: prev.foregroundApplicationPackage?.takeUnless { isTransient(it) }
                    ?: eventPackage
            }
            !eventPackage.isNullOrBlank() -> eventPackage
            else -> topAppWindowPkg ?: prev.foregroundApplicationPackage
        }

        val resolvedActiveWindow = topAppWindowPkg ?: eventPackage ?: prev.activeWindowPackage
        val resolvedFocusedWindow = topFocusedWindowPkg ?: if (!isImeEvent && !isSysUiEvent) eventPackage else prev.focusedWindowPackage

        val appChanged = !candidateApp.isNullOrBlank() && candidateApp != prev.foregroundApplicationPackage
        val appEpoch = if (appChanged) appEpochCounter.incrementAndGet() else prev.applicationEpoch

        val newModal = when {
            isModalDialogEvent -> eventPackage ?: topAppWindowPkg
            !isImeEvent && !isSysUiEvent && !isBiometricEvent && !eventPackage.isNullOrBlank() -> null
            else -> prev.modalWindowPackage
        }

        val winChanged = resolvedActiveWindow != prev.activeWindowPackage && !isImeEvent && !isSysUiEvent
        val winEpoch = if (winChanged || appChanged) windowEpochCounter.incrementAndGet() else prev.windowEpoch

        val semanticChanged = semanticSignature != null && semanticSignature != lastSemanticSignature
        if (semanticSignature != null) {
            lastSemanticSignature = semanticSignature
        }
        val scrEpoch = if (appChanged || winChanged || semanticChanged) {
            screenEpochCounter.incrementAndGet()
        } else {
            prev.screenEpoch
        }

        val snapRev = if (snapshotBuilt) snapshotRevCounter.incrementAndGet() else prev.snapshotRevision

        val confidence = when {
            !candidateApp.isNullOrBlank() && !isSysUiEvent && !isBiometricEvent -> 0.95f
            !candidateApp.isNullOrBlank() -> 0.8f
            else -> 0.2f
        }

        val next = ForegroundContextState(
            foregroundApplicationPackage = candidateApp,
            activeWindowPackage = resolvedActiveWindow,
            focusedWindowPackage = resolvedFocusedWindow,
            inputMethodPackage = topImePkg ?: if (isImeEvent) eventPackage else prev.inputMethodPackage,
            systemUiPackage = if (isSysUiEvent) eventPackage else prev.systemUiPackage,
            modalWindowPackage = newModal,
            overlayPackage = if (eventPackage == "com.azaad.app") eventPackage else prev.overlayPackage,
            activeWindows = if (windowTopology.isNotEmpty()) windowTopology else prev.activeWindows,
            isBiometricBarrier = isBiometricEvent,
            confidence = confidence,
            applicationEpoch = appEpoch,
            windowEpoch = winEpoch,
            screenEpoch = scrEpoch,
            snapshotRevision = snapRev,
            eventSequence = seq,
            lastTransitionMs = if (appChanged || winChanged || semanticChanged) System.currentTimeMillis() else prev.lastTransitionMs,
        )
        _state.value = next
        return next
    }

    companion object {
        fun isInputMethodPackage(pkg: String?): Boolean {
            if (pkg.isNullOrBlank()) return false
            val lower = pkg.lowercase()
            return lower.contains("honeyboard") ||
                lower.contains("inputmethod") ||
                lower.endsWith(".ime") ||
                lower == "com.touchtype.swiftkey" ||
                lower == "com.microsoft.swiftkey"
        }

        fun isBiometricPackage(pkg: String?): Boolean {
            if (pkg.isNullOrBlank()) return false
            val lower = pkg.lowercase()
            return lower.contains("biometric") || lower.contains("fingerprint") || lower.contains("keyguard")
        }

        fun isModalPermissionOrPicker(pkg: String?): Boolean {
            if (pkg.isNullOrBlank()) return false
            val lower = pkg.lowercase()
            return lower.contains("permissioncontroller") ||
                lower.contains("packageinstaller") ||
                lower.contains("documentsui")
        }

        fun isTransient(pkg: String?): Boolean =
            pkg == "com.android.systemui" || isInputMethodPackage(pkg)
    }
}
