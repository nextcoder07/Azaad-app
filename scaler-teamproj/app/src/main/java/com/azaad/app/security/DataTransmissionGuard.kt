package com.azaad.app.security

import com.azaad.app.accessibility.ActionableElement
import com.azaad.app.accessibility.ActionableSnapshot
import com.azaad.app.formfill.SensitiveFieldDetector
import kotlinx.serialization.Serializable

@Serializable
data class SanitizedElementSummary(
    val elementId: String,
    val role: String,
    val label: String?,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val enabled: Boolean,
    val focused: Boolean,
    val accessibilityFocused: Boolean,
    val sensitiveRedacted: Boolean = false,
)

/**
 * Enforces outbound transmission policies before remote STT, AI planning,
 * tool serialization, and external TTS.
 */
object DataTransmissionGuard {

    enum class SttRoute {
        ON_DEVICE_PREFERRED,
        REMOTE_ALLOWED,
        BLOCKED_PROTECTED,
    }

    fun resolveSttRoute(
        securityContext: ScreenClassification,
        onDeviceSttAvailable: Boolean,
        allowRemoteSttOnProtected: Boolean = false,
    ): SttRoute {
        return when (securityContext.securityMode) {
            SecurityMode.PROTECTED_INTERACTION,
            SecurityMode.UNKNOWN_RESTRICTED,
            -> when {
                onDeviceSttAvailable -> SttRoute.ON_DEVICE_PREFERRED
                allowRemoteSttOnProtected -> SttRoute.REMOTE_ALLOWED
                else -> SttRoute.BLOCKED_PROTECTED
            }
            SecurityMode.STANDARD,
            SecurityMode.SENSITIVE_CONTENT,
            -> SttRoute.REMOTE_ALLOWED
        }
    }

    fun canTransmitToAi(securityContext: ScreenClassification): Boolean {
        return securityContext.securityMode == SecurityMode.STANDARD ||
            securityContext.securityMode == SecurityMode.SENSITIVE_CONTENT
    }

    fun redactSnapshotElements(
        snapshot: ActionableSnapshot,
        securityContext: ScreenClassification,
        maxElements: Int = 60,
    ): List<SanitizedElementSummary> {
        if (!canTransmitToAi(securityContext)) return emptyList()

        return snapshot.elements
            .asSequence()
            .filter { it.isVisible }
            .take(maxElements)
            .map { el -> sanitizeElement(el, securityContext) }
            .toList()
    }

    fun sanitizeElement(
        element: ActionableElement,
        securityContext: ScreenClassification,
    ): SanitizedElementSummary {
        val isSensitive = element.isPassword || SensitiveFieldDetector.isSensitive(element)
        val rawLabel = when {
            isSensitive -> "[PROTECTED_FIELD]"
            else -> element.accessibleName ?: element.hint
        }
        val safeLabel = rawLabel?.let {
            if (securityContext.securityMode.requiresRedaction) {
                PromptInjectionGuard.sanitizeUntrustedText(it, 120)
            } else {
                SensitiveDataFilter.redactMessage(it).take(120)
            }
        }
        return SanitizedElementSummary(
            elementId = element.candidateId,
            role = element.role,
            label = safeLabel,
            clickable = element.isClickable && !isSensitive,
            editable = element.isEditable && !isSensitive,
            scrollable = element.isScrollable,
            enabled = element.isEnabled,
            focused = element.isFocused,
            accessibilityFocused = element.isAccessibilityFocused,
            sensitiveRedacted = isSensitive,
        )
    }
}
