package com.azaad.app.execution

/**
 * Enforces non-negotiable confirmation policies for consequential operations.
 * Safety-critical confirmation rules cannot be disabled in Settings.
 */
class ActionPolicyEngine {
    fun requiresConfirmation(step: WorkflowStep): Boolean {
        if (step.confirmationRequired || step.riskLevel == RiskLevel.CONSEQUENTIAL) {
            return true
        }
        return when (step.operation) {
            OperationType.CLICK_SEND,
            OperationType.TOGGLE_SWITCH,
            OperationType.ENTER_MESSAGE,
            -> true
            else -> false
        }
    }

    fun buildConfirmationPrompt(step: WorkflowStep): String {
        return when (step.operation) {
            OperationType.CLICK_SEND -> "Do you want me to send this WhatsApp message? Say Yes or No."
            OperationType.ENTER_MESSAGE -> "Should I enter this message into the composer? Say Yes or No."
            OperationType.TOGGLE_SWITCH -> {
                val target = step.targetDescription ?: "this setting"
                "Do you want me to change $target? Say Yes or No."
            }
            else -> "Do you want me to continue with ${step.expectedOutcome}? Say Yes or No."
        }
    }
}
