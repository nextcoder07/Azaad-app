package com.azaad.app.accessibility

import com.azaad.app.execution.ActionValidator
import com.azaad.app.execution.OperationType
import com.azaad.app.formfill.FieldCategory
import com.azaad.app.formfill.FieldClassifier
import com.azaad.app.formfill.SensitiveFieldDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityAndFormTest {
    private val resolver = TargetResolver()
    private val actionValidator = ActionValidator()

    private fun element(
        id: String,
        role: String = "link",
        name: String? = null,
        hint: String? = null,
        isEnabled: Boolean = true,
        isEditable: Boolean = false,
        isPassword: Boolean = false,
        actions: Set<String> = setOf(NodeExtractor.ACTION_CLICK),
    ) = ActionableElement(
        candidateId = id,
        role = role,
        accessibleName = name,
        hint = hint,
        packageName = "com.android.chrome",
        isClickable = NodeExtractor.ACTION_CLICK in actions,
        isLongClickable = false,
        isEditable = isEditable,
        isEnabled = isEnabled,
        isVisible = true,
        isCheckable = false,
        isChecked = null,
        isScrollable = false,
        isPassword = isPassword,
        supportedActions = actions,
        locator = NodeLocator(
            childIndexPath = listOf(0),
            fingerprint = NodeFingerprint("android.view.View", null, role, name, isEditable, true, false),
        ),
    )

    @Test
    fun `target resolver matches unique, ambiguous, ordinal, and disabled targets`() {
        val candidates = listOf(
            element("c1", name = "Documentation"),
            element("c2", name = "Documentation"),
            element("c3", name = "Pricing", isEnabled = false),
        )
        assertTrue(resolver.resolve("Documentation", candidates) is TargetResolver.MatchResult.Ambiguous)

        val second = resolver.resolve("Documentation", candidates, ordinal = 2)
        assertTrue(second is TargetResolver.MatchResult.Unique)
        assertEquals("c2", (second as TargetResolver.MatchResult.Unique).element.candidateId)

        val disabled = resolver.resolve("Pricing", candidates)
        assertTrue(disabled is TargetResolver.MatchResult.Disabled)
    }

    @Test
    fun `sensitive field detector catches password, otp, pin, and card fields`() {
        assertTrue(SensitiveFieldDetector.isSensitive(element("p1", role = "textfield", name = "Password", isEditable = true)))
        assertTrue(SensitiveFieldDetector.isSensitive(element("p2", role = "textfield", hint = "Enter OTP", isEditable = true)))
        assertTrue(SensitiveFieldDetector.isSensitive(element("p3", role = "textfield", name = "PIN", isEditable = true)))
        assertTrue(SensitiveFieldDetector.isSensitive(element("p4", role = "textfield", name = "Card number", isEditable = true)))
        assertTrue(SensitiveFieldDetector.isSensitive(element("p5", role = "textfield", name = "Secret", isEditable = true, isPassword = true)))
        assertFalse(SensitiveFieldDetector.isSensitive(element("e1", role = "textfield", name = "Full name", isEditable = true)))
        // Non-editable labels on apps like YouTube (e.g., "Pin", "Account", "Bank") must not trigger sensitive-field blocks
        assertFalse(SensitiveFieldDetector.isSensitive(element("yt1", role = "button", name = "Pin comment", isEditable = false)))
        assertFalse(SensitiveFieldDetector.isSensitive(element("yt2", role = "text", name = "Shopping Bank Offer", isEditable = false)))
    }

    @Test
    fun `field classifier classifies supported fields and skips sensitive or unknown`() {
        assertEquals(
            FieldCategory.EMAIL,
            FieldClassifier.classify(element("e1", role = "textfield", hint = "Email address", isEditable = true)),
        )
        assertEquals(
            FieldCategory.PHONE,
            FieldClassifier.classify(element("e2", role = "textfield", name = "Mobile number", isEditable = true)),
        )
        assertEquals(
            FieldCategory.UNKNOWN,
            FieldClassifier.classify(element("p1", role = "textfield", name = "Password", isEditable = true)),
        )
    }

    @Test
    fun `action validator rejects disabled and sensitive elements`() {
        val disabled = element("c1", name = "Submit", isEnabled = false)
        assertTrue(actionValidator.validateElementAction(disabled, OperationType.CLICK_LINK) is ActionValidator.Validation.Denied)

        val passwordField = element(
            "c2",
            role = "textfield",
            name = "Password",
            isEditable = true,
            isPassword = true,
            actions = setOf(NodeExtractor.ACTION_SET_TEXT),
        )
        assertTrue(actionValidator.validateElementAction(passwordField, OperationType.ENTER_MESSAGE) is ActionValidator.Validation.Denied)
    }
}
