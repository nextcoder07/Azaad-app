package com.azaad.app.formfill

import com.azaad.app.accessibility.ActionableElement

/**
 * Identifies sensitive authentication, OTP, PIN, payment, security, and captcha fields.
 * Never inspects field content or passes sensitive fields to AI/STT/Supabase.
 */
object SensitiveFieldDetector {
    private val sensitiveKeywords = listOf(
        "password",
        "confirm password",
        "passcode",
        "passphrase",
        "otp",
        "one-time",
        "one time code",
        "verification code",
        "security code",
        "pin",
        "cvv",
        "cvc",
        "card number",
        "credit card",
        "debit card",
        "expiry",
        "expiration",
        "bank",
        "routing",
        "account number",
        "security answer",
        "secret question",
        "captcha",
        "biometric",
        "fingerprint",
    )

    fun isSensitive(element: ActionableElement): Boolean {
        if (element.isPassword) return true
        if (!element.isEditable) return false
        val combined = listOfNotNull(element.accessibleName, element.hint)
            .joinToString(" ")
            .lowercase()
            .trim()
        if (combined.isEmpty()) return false
        return sensitiveKeywords.any { keyword ->
            Regex("""\b${Regex.escape(keyword)}\b""").containsMatchIn(combined)
        }
    }
}
