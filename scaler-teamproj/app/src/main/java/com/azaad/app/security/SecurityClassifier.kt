package com.azaad.app.security

import com.azaad.app.accessibility.ActionableSnapshot
import com.azaad.app.formfill.SensitiveFieldDetector

/**
 * Classifies Android screens and active interactions into security modes
 * before data transmission to external speech or AI services occurs.
 */
object SecurityClassifier {

    private val protectedPackagePrefixes = listOf(
        "com.google.android.apps.wallet",
        "com.google.android.apps.nbu.paisa.user",
        "net.one97.paytm",
        "com.phonepe.app",
        "in.org.npci.upiapp",
        "com.sbi.upi",
        "com.icicibank",
        "com.hdfcbank",
        "com.axis.mobile",
        "com.bankofbaroda",
        "com.kotak",
        "com.auth0",
        "com.duosecurity",
        "com.google.android.apps.authenticator2",
        // Samsung biometrics and device security screens
        "com.samsung.android.biometrics",
        "com.samsung.android.fingerprint",
        "com.android.keyguard",
        "com.samsung.android.lockscreen",
        "com.android.systemui",  // lock screen overlays
    )

    fun classify(
        packageName: String?,
        snapshot: ActionableSnapshot? = null,
    ): SecurityContext = classifyScreen(packageName, snapshot)

    fun classifyScreen(
        packageName: String?,
        snapshot: ActionableSnapshot? = null,
    ): ScreenClassification {
        val pkg = packageName?.trim()?.takeIf { it.isNotEmpty() }
            ?: snapshot?.packageName?.trim()?.takeIf { it.isNotEmpty() }
        val generation = snapshot?.screenGeneration ?: 0L

        if (pkg == null) {
            return ScreenClassification(
                securityMode = SecurityMode.UNKNOWN_RESTRICTED,
                packageName = null,
                isProtectedApp = false,
                containsPasswordField = false,
                containsOtpField = false,
                reason = "Unknown application context; failing closed.",
                screenGeneration = generation,
            )
        }

        val isProtectedApp = protectedPackagePrefixes.any { pkg.startsWith(it, ignoreCase = true) }
        if (isProtectedApp) {
            return ScreenClassification(
                securityMode = SecurityMode.PROTECTED_INTERACTION,
                packageName = pkg,
                isProtectedApp = true,
                containsPasswordField = false,
                containsOtpField = false,
                reason = "Protected financial, payment, or authenticator application.",
                screenGeneration = generation,
            )
        }

        val visibleElements = snapshot?.elements.orEmpty().filter { it.isVisible }
        val editableElements = visibleElements.filter { it.isEditable }
        val hasPassword = editableElements.any { it.isPassword }
        val hasOtpOrSensitive = editableElements.any { SensitiveFieldDetector.isSensitive(it) }
        val hasPersonalInput = editableElements.any { el ->
            val label = listOfNotNull(el.accessibleName, el.hint, el.viewIdResourceName)
                .joinToString(" ")
                .lowercase()
            Regex("""\b(?:email|e-mail|username|user id|phone|mobile|address)\b""").containsMatchIn(label)
        }

        val mode = when {
            hasPassword || hasOtpOrSensitive -> SecurityMode.PROTECTED_INTERACTION
            pkg == "com.android.settings" || hasPersonalInput -> SecurityMode.SENSITIVE_CONTENT
            else -> SecurityMode.STANDARD
        }

        val reason = when (mode) {
            SecurityMode.PROTECTED_INTERACTION -> "Screen contains authentication, password, or sensitive credential fields."
            SecurityMode.SENSITIVE_CONTENT -> "Screen contains settings or personal form inputs; redaction active."
            SecurityMode.STANDARD -> null
            SecurityMode.UNKNOWN_RESTRICTED -> "Restricted by security policy."
        }

        return ScreenClassification(
            securityMode = mode,
            packageName = pkg,
            isProtectedApp = isProtectedApp,
            containsPasswordField = hasPassword,
            containsOtpField = hasOtpOrSensitive,
            reason = reason,
            screenGeneration = generation,
        )
    }

    fun isTransmissionAllowed(mode: SecurityMode): Boolean =
        mode == SecurityMode.STANDARD || mode == SecurityMode.SENSITIVE_CONTENT

    fun isExternalAiAllowed(mode: SecurityMode): Boolean =
        mode == SecurityMode.STANDARD || mode == SecurityMode.SENSITIVE_CONTENT
}
