package com.azaad.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.azaad.app.AzaadApplication
import com.azaad.app.core.SessionState
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class AzaadAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        val activePkg = activePackageName()
        com.azaad.app.core.AzaadLogger.i(com.azaad.app.core.AzaadLogger.TAG_SCREEN, "Accessibility service connected. Active package: $activePkg")
        val container = (application as? AzaadApplication)?.container
        container?.refreshSystemReadiness()
        container?.runtime?.interactionCoordinator?.reportAccessibilityStatus(
            connected = true,
            activePackage = activePkg,
        )
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val container = (application as? AzaadApplication)?.container ?: return
        val pkg = event.packageName?.toString()
        val hasKnownApp = container.screenObserver.foregroundResolver.state.value.foregroundApplicationPackage != null
        if (!ForegroundContextResolver.isTransient(pkg) || !hasKnownApp) {
            container.runtime.screenIntelligence.onScreenObserved(pkg)
        }

        if (container.stateController.state.value.sessionState != SessionState.ACTIVE) {
            return
        }
        container.screenObserver.onAccessibilityEvent(pkg)
    }

    fun performTapGesture(x: Float, y: Float, onResult: ((Boolean) -> Unit)? = null): Boolean {
        if (x < 0f || y < 0f) return false
        val path = Path().apply { moveTo(x, y) }
        val durationMs = ViewConfiguration.getTapTimeout().toLong().coerceIn(40L, 120L)
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    onResult?.invoke(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    onResult?.invoke(false)
                }
            },
            Handler(Looper.getMainLooper()),
        )
    }

    fun performSwipeGesture(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 280L,
        onResult: ((Boolean) -> Unit)? = null,
    ): Boolean {
        if (startX < 0f || startY < 0f || endX < 0f || endY < 0f) return false
        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(100L, 1000L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    onResult?.invoke(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    onResult?.invoke(false)
                }
            },
            Handler(Looper.getMainLooper()),
        )
    }

    /** Captures a hardware bitmap screenshot via AccessibilityService.takeScreenshot on API 30+. */
    suspend fun captureScreenshotBitmap(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return null
        }
        return suspendCancellableCoroutine { cont ->
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val hw = screenshot.hardwareBuffer
                        val cs = screenshot.colorSpace
                        val swBitmap = runCatching {
                            Bitmap.wrapHardwareBuffer(hw, cs)?.copy(Bitmap.Config.ARGB_8888, false)
                        }.getOrNull()
                        hw.close()
                        if (cont.isActive) cont.resume(swBitmap)
                    }

                    override fun onFailure(errorCode: Int) {
                        com.azaad.app.core.AzaadLogger.w(
                            com.azaad.app.core.AzaadLogger.TAG_SCREEN,
                            "AccessibilityService.takeScreenshot failed with error code $errorCode",
                        )
                        if (cont.isActive) cont.resume(null)
                    }
                },
            )
        }
    }

    fun collectWindowTopology(): List<WindowContext> {
        val currentWindows = windows ?: return emptyList()
        return currentWindows.mapNotNull { w ->
            val rect = Rect()
            runCatching { w.getBoundsInScreen(rect) }
            val pkg = runCatching { w.root?.packageName?.toString() }.getOrNull()
            WindowContext(
                windowId = w.id,
                packageName = pkg,
                windowType = w.type,
                layer = w.layer,
                left = rect.left,
                top = rect.top,
                right = rect.right,
                bottom = rect.bottom,
                isFocused = w.isFocused,
                isActive = w.isActive,
            )
        }
    }

    override fun onInterrupt() {
        // No continuous operation should remain active on interrupt.
    }

    override fun onDestroy() {
        com.azaad.app.core.AzaadLogger.w(com.azaad.app.core.AzaadLogger.TAG_SCREEN, "Accessibility service disconnected.")
        if (instance === this) {
            instance = null
        }
        val container = (application as? AzaadApplication)?.container
        container?.runtime?.interactionCoordinator?.reportAccessibilityStatus(
            connected = false,
            activePackage = null,
        )
        container?.refreshSystemReadiness()
        super.onDestroy()
    }

    fun activeRootNode(): AccessibilityNodeInfo? {
        val activeWindow = windows?.firstOrNull {
            it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive
        }
        return activeWindow?.root ?: rootInActiveWindow
    }

    fun inputMethodRootNode(): AccessibilityNodeInfo? {
        return windows?.firstOrNull {
            it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD
        }?.root
    }

    fun activePackageName(): String? {
        return activeRootNode()?.packageName?.toString()
    }

    companion object {
        @Volatile
        var instance: AzaadAccessibilityService? = null
            private set

        fun isConnected(): Boolean = instance != null
    }
}
