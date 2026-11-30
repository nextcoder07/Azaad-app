package com.azaad.app.execution

import com.azaad.app.accessibility.ActionableSnapshot
import com.azaad.app.accessibility.ScreenObserver
import com.azaad.app.accessibility.SnapshotManager
import com.azaad.app.core.AzaadErrorCode
import com.azaad.app.core.AzaadFailure
import com.azaad.app.core.OutcomeType
import com.azaad.app.workflows.VerificationResult
import kotlinx.coroutines.delay

/**
 * Verifies actual postconditions in the updated accessibility hierarchy.
 * Never trusts AccessibilityNodeInfo.performAction == true alone as proof of navigation or toggle.
 */
class PostconditionVerifier(
    private val screenObserver: ScreenObserver,
    private val snapshotManager: SnapshotManager,
) {
    suspend fun awaitAndRefreshSnapshot(timeoutMs: Long = 2_000L): ActionableSnapshot? {
        screenObserver.awaitHierarchyChange(timeoutMs)
        delay(150)
        return snapshotManager.refreshSnapshot()
    }

    fun verifyForegroundPackage(
        expectedPackagePrefix: String,
        exactMatch: Boolean = true,
        snapshot: ActionableSnapshot?,
        successMessage: String,
    ): VerificationResult {
        val pkg = snapshot?.packageName
        val matched = if (exactMatch) {
            pkg == expectedPackagePrefix
        } else {
            pkg != null && pkg.contains(expectedPackagePrefix, ignoreCase = true)
        }
        return if (matched) {
            VerificationResult.Verified(OutcomeType.SUCCESS, successMessage)
        } else {
            VerificationResult.Failed(
                AzaadFailure(
                    code = AzaadErrorCode.POSTCONDITION_FAILED,
                    message = "The expected application did not become active.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }
    }

    fun verifyHierarchyChanged(
        snapshotIdBefore: String?,
        newSnapshot: ActionableSnapshot?,
        successMessage: String,
        failureMessage: String = "The screen did not update after the action.",
    ): VerificationResult {
        if (newSnapshot == null) {
            return VerificationResult.Unknown(
                AzaadFailure(
                    code = AzaadErrorCode.POSTCONDITION_UNKNOWN,
                    message = "Unable to inspect the updated screen to verify the result.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }
        if (snapshotIdBefore != null && newSnapshot.snapshotId == snapshotIdBefore) {
            return VerificationResult.Failed(
                AzaadFailure(
                    code = AzaadErrorCode.POSTCONDITION_FAILED,
                    message = failureMessage,
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }
        return VerificationResult.Verified(OutcomeType.SUCCESS, successMessage)
    }
}
