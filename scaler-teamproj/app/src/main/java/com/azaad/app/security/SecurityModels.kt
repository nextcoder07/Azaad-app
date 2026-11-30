package com.azaad.app.security

import kotlinx.serialization.Serializable

@Serializable
enum class SecurityMode {
    STANDARD,
    SENSITIVE_CONTENT,
    PROTECTED_INTERACTION,
    UNKNOWN_RESTRICTED,
    ;

    val blocksExternalAi: Boolean
        get() = this == PROTECTED_INTERACTION || this == UNKNOWN_RESTRICTED

    val requiresRedaction: Boolean
        get() = this != STANDARD
}

data class ScreenClassification(
    val securityMode: SecurityMode,
    val packageName: String? = null,
    val isProtectedApp: Boolean = false,
    val containsPasswordField: Boolean = false,
    val containsOtpField: Boolean = false,
    val reason: String? = null,
    val sanitizedReason: String? = reason,
    val screenGeneration: Long = 0L,
) {
    val mode: SecurityMode get() = securityMode
    val isProtected: Boolean get() = isProtectedApp
}

typealias SecurityContext = ScreenClassification
