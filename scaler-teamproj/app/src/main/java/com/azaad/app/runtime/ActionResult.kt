package com.azaad.app.runtime

import com.azaad.app.core.AzaadFailure

/**
 * Output of the UniversalInteractionEngine representing verified operation outcomes.
 */
data class ActionResult(
    val actionId: String,
    val success: Boolean,
    val targetResolved: Boolean,
    val operation: String,
    val verifiedOutcome: String?,
    val failure: AzaadFailure? = null,
    val newScreenContext: CurrentScreenContext? = null,
)
