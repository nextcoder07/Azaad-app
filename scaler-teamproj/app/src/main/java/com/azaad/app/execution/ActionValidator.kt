package com.azaad.app.execution

import com.azaad.app.accessibility.ActionableElement
import com.azaad.app.accessibility.NodeExtractor
import com.azaad.app.core.AzaadErrorCode
import com.azaad.app.core.AzaadFailure
import com.azaad.app.formfill.SensitiveFieldDetector

/**
 * Validates every accessibility action before execution:
 * visibility, enabled state, supported action, and sensitive-field / forbidden-action guardrails.
 */
class ActionValidator {
    sealed class Validation {
        data object Allowed : Validation()
        data class Denied(val failure: AzaadFailure) : Validation()
    }

    fun validateElementAction(
        element: ActionableElement,
        operation: OperationType,
    ): Validation {
        if (!element.isVisible) {
            return Validation.Denied(
                AzaadFailure(
                    code = AzaadErrorCode.TARGET_NOT_FOUND,
                    message = "That control is not currently visible on screen.",
                    retryAllowed = true,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }
        if (!element.isEnabled) {
            return Validation.Denied(
                AzaadFailure(
                    code = AzaadErrorCode.TARGET_DISABLED,
                    message = "That control is currently disabled.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }
        if (SensitiveFieldDetector.isSensitive(element)) {
            return Validation.Denied(
                AzaadFailure(
                    code = AzaadErrorCode.ACTION_REJECTED,
                    message = "Azaad does not operate password, OTP, PIN, or payment fields.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }

        val requiredAction = when (operation) {
            OperationType.CLICK_LINK,
            OperationType.SELECT_TAB,
            OperationType.OPEN_TAB_SWITCHER,
            OperationType.CLICK_ROW,
            OperationType.TOGGLE_SWITCH,
            OperationType.SELECT_CONTACT,
            OperationType.CLICK_SEND,
            -> NodeExtractor.ACTION_CLICK

            OperationType.FOCUS_AND_SET_QUERY,
            OperationType.ENTER_CONTACT_NAME,
            OperationType.ENTER_MESSAGE,
            -> NodeExtractor.ACTION_SET_TEXT

            OperationType.SCROLL_FORWARD -> NodeExtractor.ACTION_SCROLL_FORWARD
            OperationType.SCROLL_BACKWARD -> NodeExtractor.ACTION_SCROLL_BACKWARD
            else -> null
        }

        if (requiredAction != null && requiredAction !in element.supportedActions) {
            return Validation.Denied(
                AzaadFailure(
                    code = AzaadErrorCode.UNSUPPORTED_ACTION,
                    message = "The control does not expose the required accessibility action.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }
        return Validation.Allowed
    }
}
