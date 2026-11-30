package com.azaad.app.accessibility

import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.azaad.app.ai.ScrollDirection
import com.azaad.app.core.AzaadErrorCode
import com.azaad.app.core.AzaadFailure
import com.azaad.app.core.ResponsePolicyEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class LogicalTargetRecord(
    val candidateId: String,
    val snapshotId: String,
    val screenGeneration: Long,
    val packageName: String,
    val label: String?,
    val role: String,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

sealed class FocusActionOutcome {
    data class Success(val message: String, val snapshotId: String? = null, val screenGeneration: Long = 0L) : FocusActionOutcome()
    data class Ambiguous(val prompt: String, val options: List<String>) : FocusActionOutcome()
    data class Failure(val failure: AzaadFailure) : FocusActionOutcome()
}

/**
 * Handles direct focus-aware UI actions:
 * - Distinct handling for Input Focus (TYPE_TEXT, CLEAR, SELECT_ALL),
 *   Accessibility Focus (CLICK), and Logical Target (CLICK_IT).
 * - Field-to-field focus navigation (NEXT_FIELD, PREVIOUS_FIELD).
 * - Bounded step and continuous cancellable scrolling (KEEP_SCROLLING / STOP_SCROLL).
 */
class FocusAndScrollController(
    private val snapshotManager: SnapshotManager,
    private val targetResolver: TargetResolver,
    private val actionExecutor: AccessibilityActionExecutor,
    private val nodeExtractor: NodeExtractor = NodeExtractor(),
    private val responsePolicy: ResponsePolicyEngine? = null,
) {
    private val scrollScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var continuousScrollJob: Job? = null

    @Volatile
    var lastLogicalTarget: LogicalTargetRecord? = null
        private set

    fun updateLogicalTarget(element: ActionableElement, snapshot: ActionableSnapshot) {
        lastLogicalTarget = LogicalTargetRecord(
            candidateId = element.candidateId,
            snapshotId = snapshot.snapshotId,
            screenGeneration = snapshot.screenGeneration,
            packageName = snapshot.packageName,
            label = element.accessibleName ?: element.hint,
            role = element.role,
        )
    }

    fun clearForPackageChange(newPackage: String?) {
        val current = lastLogicalTarget
        if (current != null && newPackage != null && current.packageName != newPackage) {
            lastLogicalTarget = null
            stopContinuousScroll()
        }
    }

    fun isContinuousScrollActive(): Boolean = continuousScrollJob?.isActive == true

    fun stopContinuousScroll(): Boolean {
        val job = continuousScrollJob
        continuousScrollJob = null
        val wasActive = job?.isActive == true
        job?.cancel()
        return wasActive
    }

    fun startContinuousScroll(direction: ScrollDirection): FocusActionOutcome {
        val snapshot = snapshotManager.refreshSnapshot()
            ?: return FocusActionOutcome.Failure(screenUnavailableFailure())
        val verticalOnly = direction == ScrollDirection.UP || direction == ScrollDirection.DOWN
        val container = findScrollableContainer(snapshot, verticalOnly = verticalOnly)
            ?: return FocusActionOutcome.Failure(
                AzaadFailure(
                    code = AzaadErrorCode.UNSUPPORTED_ACTION,
                    message = "No scrollable region found.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )

        stopContinuousScroll()
        val initialPkg = snapshot.packageName
        continuousScrollJob = scrollScope.launch {
            var steps = 0
            while (isActive && steps < MAX_CONTINUOUS_SCROLL_STEPS) {
                val fresh = snapshotManager.refreshSnapshot() ?: break
                if (fresh.packageName != initialPkg) break
                val targetContainer = findScrollableContainer(fresh, verticalOnly = verticalOnly) ?: container
                val forward = direction == ScrollDirection.DOWN || direction == ScrollDirection.RIGHT
                val outcome = actionExecutor.performScroll(fresh.snapshotId, targetContainer.candidateId, forward)
                if (outcome !is ExecutionOutcome.ActionAccepted) {
                    break
                }
                steps++
                delay(CONTINUOUS_SCROLL_INTERVAL_MS)
            }
            continuousScrollJob = null
        }
        return FocusActionOutcome.Success("Scrolling ${direction.name.lowercase()}.")
    }

    fun goBack(): FocusActionOutcome = when (val outcome = actionExecutor.performGlobalBack()) {
        is ExecutionOutcome.ActionAccepted -> FocusActionOutcome.Success("Went back.")
        is ExecutionOutcome.Rejected -> FocusActionOutcome.Failure(outcome.failure)
    }

    fun goHome(): FocusActionOutcome = when (val outcome = actionExecutor.performGlobalHome()) {
        is ExecutionOutcome.ActionAccepted -> FocusActionOutcome.Success("Returned to home screen.")
        is ExecutionOutcome.Rejected -> FocusActionOutcome.Failure(outcome.failure)
    }

    fun searchGoogleApp(query: String): FocusActionOutcome {
        val service = AzaadAccessibilityService.instance
            ?: return FocusActionOutcome.Failure(
                AzaadFailure(
                    code = AzaadErrorCode.ACCESSIBILITY_DISABLED,
                    message = "Accessibility service unavailable.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        val pm = service.packageManager
        val isInstalled = runCatching {
            @Suppress("DEPRECATION")
            pm.getPackageInfo("com.google.android.googlequicksearchbox", 0)
            true
        }.getOrDefault(false)

        val intent = android.content.Intent(android.content.Intent.ACTION_WEB_SEARCH).apply {
            if (isInstalled) {
                setPackage("com.google.android.googlequicksearchbox")
            }
            putExtra("query", query)
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val ok = runCatching {
            service.startActivity(intent)
            true
        }.getOrDefault(false)

        return if (ok) {
            FocusActionOutcome.Success("Searching Google for $query")
        } else {
            FocusActionOutcome.Failure(
                AzaadFailure(
                    code = AzaadErrorCode.ACTION_REJECTED,
                    message = "Unable to launch search for $query.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }
    }

    fun scrollSingleStep(direction: ScrollDirection): FocusActionOutcome {
        val snapshot = snapshotManager.refreshSnapshot()
            ?: return FocusActionOutcome.Failure(screenUnavailableFailure())
        val container = findScrollableContainer(snapshot)
            ?: return FocusActionOutcome.Failure(
                AzaadFailure(
                    code = AzaadErrorCode.UNSUPPORTED_ACTION,
                    message = "No scrollable region found.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        val forward = direction == ScrollDirection.DOWN || direction == ScrollDirection.RIGHT
        return when (val outcome = actionExecutor.performScroll(snapshot.snapshotId, container.candidateId, forward)) {
            is ExecutionOutcome.ActionAccepted -> FocusActionOutcome.Success(
                "Scrolled ${direction.name.lowercase()}.",
                snapshot.snapshotId,
                snapshot.screenGeneration,
            )
            is ExecutionOutcome.Rejected -> FocusActionOutcome.Failure(outcome.failure)
        }
    }

    fun typeIntoFocusedField(exactText: String): FocusActionOutcome {
        val service = AzaadAccessibilityService.instance
        val root = service?.activeRootNode()
        val focusedLive = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)

        if (focusedLive != null && focusedLive.isVisibleToUser && focusedLive.isEnabled && focusedLive.isEditable) {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, exactText)
            }
            val accepted = focusedLive.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (accepted) {
                val fresh = snapshotManager.refreshSnapshot()
                return FocusActionOutcome.Success(
                    message = "Entered text.",
                    snapshotId = fresh?.snapshotId,
                    screenGeneration = fresh?.screenGeneration ?: 0L,
                )
            }
            return FocusActionOutcome.Failure(
                AzaadFailure(
                    code = AzaadErrorCode.ACTION_REJECTED,
                    message = "Focused field rejected text entry.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }

        val snapshot = snapshotManager.refreshSnapshot()
            ?: return FocusActionOutcome.Failure(screenUnavailableFailure())
        val compatibleEditables = snapshot.elements.filter {
            it.isEditable && it.isVisible && it.isEnabled &&
                !it.isPassword && !com.azaad.app.formfill.SensitiveFieldDetector.isSensitive(it)
        }
        val focusedEl = compatibleEditables.firstOrNull { it.isFocused || it.isAccessibilityFocused }
            ?: compatibleEditables.singleOrNull()
            ?: return FocusActionOutcome.Failure(
                AzaadFailure(
                    code = AzaadErrorCode.TARGET_NOT_FOUND,
                    message = "No input field is focused.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )

        updateLogicalTarget(focusedEl, snapshot)
        return when (
            val outcome = actionExecutor.performSetText(
                snapshotId = snapshot.snapshotId,
                candidateId = focusedEl.candidateId,
                text = exactText,
                requireEmptyBeforeInsert = false,
            )
        ) {
            is ExecutionOutcome.ActionAccepted -> FocusActionOutcome.Success(
                "Entered text.",
                snapshot.snapshotId,
                snapshot.screenGeneration,
            )
            is ExecutionOutcome.Rejected -> FocusActionOutcome.Failure(outcome.failure)
        }
    }

    fun clearFocusedField(): FocusActionOutcome = typeIntoFocusedField("")

    fun selectAllFocusedField(): FocusActionOutcome {
        val root = AzaadAccessibilityService.instance?.activeRootNode()
        val focusedLive = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focusedLive == null || !focusedLive.isEditable || !focusedLive.isEnabled) {
            return FocusActionOutcome.Failure(
                AzaadFailure(
                    code = AzaadErrorCode.TARGET_NOT_FOUND,
                    message = "No input field is focused.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }
        val length = focusedLive.text?.length ?: 0
        val args = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, length)
        }
        val ok = focusedLive.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args)
        return if (ok) {
            FocusActionOutcome.Success("Selected field text.")
        } else {
            FocusActionOutcome.Failure(
                AzaadFailure(AzaadErrorCode.UNSUPPORTED_ACTION, "Field does not support selection.", false, true, false),
            )
        }
    }

    fun moveFocusToField(forward: Boolean): FocusActionOutcome {
        val snapshot = snapshotManager.refreshSnapshot()
            ?: return FocusActionOutcome.Failure(screenUnavailableFailure())
        val editables = snapshot.elements.filter { it.isEditable && it.isVisible && it.isEnabled }
        if (editables.isEmpty()) {
            return FocusActionOutcome.Failure(
                AzaadFailure(
                    code = AzaadErrorCode.TARGET_NOT_FOUND,
                    message = "No editable fields found.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }

        val currentIdx = editables.indexOfFirst { it.isFocused }
        val targetIdx = when {
            currentIdx < 0 && forward -> 0
            currentIdx < 0 && !forward -> editables.lastIndex
            forward -> currentIdx + 1
            else -> currentIdx - 1
        }
        if (targetIdx !in editables.indices) {
            return FocusActionOutcome.Failure(
                AzaadFailure(
                    code = AzaadErrorCode.TARGET_NOT_FOUND,
                    message = if (forward) "No next field found." else "No previous field found.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }

        val nextField = editables[targetIdx]
        val clickOrFocus = if (NodeExtractor.ACTION_CLICK in nextField.supportedActions) {
            actionExecutor.performClick(snapshot.snapshotId, nextField.candidateId)
        } else {
            actionExecutor.performFocus(snapshot.snapshotId, nextField.candidateId)
        }

        return when (clickOrFocus) {
            is ExecutionOutcome.ActionAccepted -> {
                updateLogicalTarget(nextField, snapshot)
                FocusActionOutcome.Success("Focused ${nextField.accessibleName ?: nextField.hint ?: "field"}.")
            }
            is ExecutionOutcome.Rejected -> FocusActionOutcome.Failure(clickOrFocus.failure)
        }
    }

    fun focusNamedTarget(targetName: String): FocusActionOutcome {
        val snapshot = snapshotManager.refreshSnapshot()
            ?: return FocusActionOutcome.Failure(screenUnavailableFailure())
        val editables = snapshot.elements.filter { it.isEditable && it.isVisible }
        return when (val match = targetResolver.resolve(targetName, editables)) {
            is TargetResolver.MatchResult.Unique -> {
                val el = match.element
                val outcome = if (NodeExtractor.ACTION_CLICK in el.supportedActions) {
                    actionExecutor.performClick(snapshot.snapshotId, el.candidateId)
                } else {
                    actionExecutor.performFocus(snapshot.snapshotId, el.candidateId)
                }
                when (outcome) {
                    is ExecutionOutcome.ActionAccepted -> {
                        updateLogicalTarget(el, snapshot)
                        FocusActionOutcome.Success("Focused ${el.accessibleName ?: el.hint ?: targetName}.")
                    }
                    is ExecutionOutcome.Rejected -> FocusActionOutcome.Failure(outcome.failure)
                }
            }
            is TargetResolver.MatchResult.Ambiguous -> FocusActionOutcome.Ambiguous(
                prompt = "Multiple matching fields found. Which one?",
                options = match.candidates.mapNotNull { it.accessibleName ?: it.hint },
            )
            is TargetResolver.MatchResult.Disabled -> FocusActionOutcome.Failure(
                AzaadFailure(AzaadErrorCode.TARGET_DISABLED, "Target field is disabled.", false, true, false),
            )
            TargetResolver.MatchResult.NotFound -> FocusActionOutcome.Failure(
                AzaadFailure(AzaadErrorCode.TARGET_NOT_FOUND, "Couldn't find field $targetName.", true, true, false),
            )
        }
    }

    fun clickAccessibilityFocused(): FocusActionOutcome {
        val root = AzaadAccessibilityService.instance?.activeRootNode()
        val accFocused = root?.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
        if (accFocused != null && accFocused.isVisibleToUser && accFocused.isEnabled && accFocused.isClickable) {
            val ok = accFocused.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (ok) {
                return FocusActionOutcome.Success("Clicked focused element.")
            }
        }
        return FocusActionOutcome.Failure(
            AzaadFailure(
                code = AzaadErrorCode.TARGET_NOT_FOUND,
                message = "No clickable element is currently focused.",
                retryAllowed = false,
                stopTask = true,
                canResumePendingTask = false,
            ),
        )
    }

    fun clickLogicalTarget(): FocusActionOutcome {
        val recorded = lastLogicalTarget
            ?: return FocusActionOutcome.Failure(
                AzaadFailure(
                    code = AzaadErrorCode.TARGET_NOT_FOUND,
                    message = "No recent target is selected. Name the button or link to click.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        val snapshot = snapshotManager.refreshSnapshot()
            ?: return FocusActionOutcome.Failure(screenUnavailableFailure())
        if (snapshot.packageName != recorded.packageName) {
            lastLogicalTarget = null
            return FocusActionOutcome.Failure(
                AzaadFailure(
                    code = AzaadErrorCode.STALE_SNAPSHOT,
                    message = "Screen changed before clicking that target.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }
        val candidate = snapshot.elements.firstOrNull {
            it.isVisible && it.isClickable && it.isEnabled &&
                ((recorded.label != null && (it.accessibleName == recorded.label || it.hint == recorded.label)) ||
                    it.candidateId == recorded.candidateId)
        } ?: return FocusActionOutcome.Failure(
            AzaadFailure(
                code = AzaadErrorCode.TARGET_NOT_FOUND,
                message = "The previous target is no longer on screen.",
                retryAllowed = false,
                stopTask = true,
                canResumePendingTask = false,
            ),
        )

        return when (val outcome = actionExecutor.performClick(snapshot.snapshotId, candidate.candidateId)) {
            is ExecutionOutcome.ActionAccepted -> FocusActionOutcome.Success("Clicked target.", snapshot.snapshotId, snapshot.screenGeneration)
            is ExecutionOutcome.Rejected -> FocusActionOutcome.Failure(outcome.failure)
        }
    }

    fun clickNamedTarget(targetName: String, ordinal: Int? = null): FocusActionOutcome {
        val snapshot = snapshotManager.refreshSnapshot()
            ?: return FocusActionOutcome.Failure(screenUnavailableFailure())
        val visible = snapshot.elements.filter { it.isVisible && it.isEnabled }
        val clickables = visible.filter { it.isClickable || NodeExtractor.ACTION_CLICK in it.supportedActions }

        val normTarget = targetName.lowercase().trim()
        val match = if (ordinal != null && ordinal >= 1 && normTarget in GENERIC_LIST_TARGETS) {
            val listItems = clickables.filter { el ->
                !el.isEditable && !el.isUnlabelled &&
                    (el.bounds == null || (el.bounds.height >= 80 && el.bounds.width >= 260)) &&
                    (el.accessibleName?.lowercase()?.trim() !in GENERIC_NAV_EXCLUSIONS)
            }.ifEmpty { clickables.filter { !it.isEditable && !it.isUnlabelled } }
            val idx = ordinal - 1
            if (idx in listItems.indices) TargetResolver.MatchResult.Unique(listItems[idx]) else TargetResolver.MatchResult.NotFound
        } else {
            when (val direct = targetResolver.resolve(targetName, clickables, ordinal = ordinal)) {
                is TargetResolver.MatchResult.NotFound -> targetResolver.resolve(targetName, visible, ordinal = ordinal)
                else -> direct
            }
        }
        return when (match) {
            is TargetResolver.MatchResult.Unique -> {
                val el = match.element
                when (val outcome = actionExecutor.performClick(snapshot.snapshotId, el.candidateId)) {
                    is ExecutionOutcome.ActionAccepted -> {
                        updateLogicalTarget(el, snapshot)
                        FocusActionOutcome.Success(
                            "Clicked ${el.accessibleName ?: targetName}.",
                            snapshot.snapshotId,
                            snapshot.screenGeneration,
                        )
                    }
                    is ExecutionOutcome.Rejected -> FocusActionOutcome.Failure(outcome.failure)
                }
            }
            is TargetResolver.MatchResult.Ambiguous -> FocusActionOutcome.Ambiguous(
                prompt = "Multiple matching elements found. Which one?",
                options = match.candidates.mapNotNull { it.accessibleName ?: it.hint },
            )
            is TargetResolver.MatchResult.Disabled -> FocusActionOutcome.Failure(
                AzaadFailure(AzaadErrorCode.TARGET_DISABLED, "Target $targetName is disabled.", false, true, false),
            )
            TargetResolver.MatchResult.NotFound -> FocusActionOutcome.Failure(
                AzaadFailure(AzaadErrorCode.TARGET_NOT_FOUND, "Couldn't find $targetName.", true, true, false),
            )
        }
    }

    private fun findScrollableContainer(
        snapshot: ActionableSnapshot,
        forward: Boolean = true,
        verticalOnly: Boolean = true,
    ): ActionableElement? {
        val requiredAction = if (forward) NodeExtractor.ACTION_SCROLL_FORWARD else NodeExtractor.ACTION_SCROLL_BACKWARD
        val scrollables = snapshot.elements.filter {
            it.isVisible && it.isEnabled && it.isScrollable &&
                (requiredAction in it.supportedActions || NodeExtractor.ACTION_SCROLL_FORWARD in it.supportedActions || NodeExtractor.ACTION_SCROLL_BACKWARD in it.supportedActions)
        }
        if (scrollables.isEmpty()) return null
        if (scrollables.size == 1) return scrollables.first()

        if (!verticalOnly) {
            return scrollables.maxByOrNull { el ->
                (el.bounds?.width ?: 0) * (el.bounds?.height ?: 0)
            }
        }

        // Filter out horizontal pagers (e.g., WhatsApp ViewPager) and small horizontal chip/tab bars
        val vertical = scrollables.filter { el ->
            val b = el.bounds
            val isHorizontalStrip = b != null && b.height < 300 && b.width > b.height * 2
            val resId = el.viewIdResourceName?.lowercase().orEmpty()
            val roleLower = el.role.lowercase()
            val isHorizontalContainer =
                resId.contains("chip") ||
                    resId.contains("tab") ||
                    resId.contains("pager") ||
                    resId.contains("carousel") ||
                    resId.contains("horizontal") ||
                    roleLower.contains("viewpager") ||
                    roleLower.contains("horizontalscrollview")
            !isHorizontalStrip && !isHorizontalContainer
        }
        return (vertical.ifEmpty { scrollables }).maxByOrNull { el ->
            (el.bounds?.width ?: 0) * (el.bounds?.height ?: 0)
        }
    }

    private fun screenUnavailableFailure() = AzaadFailure(
        code = AzaadErrorCode.ACCESSIBILITY_DISABLED,
        message = "Current screen accessibility tree is unavailable.",
        retryAllowed = true,
        stopTask = true,
        canResumePendingTask = false,
    )

    companion object {
        private const val MAX_CONTINUOUS_SCROLL_STEPS = 5
        private const val CONTINUOUS_SCROLL_INTERVAL_MS = 1_000L
        private val GENERIC_LIST_TARGETS = setOf(
            "chat", "chats", "conversation", "conversations",
            "contact", "contacts", "message", "messages",
            "item", "row", "result", "one",
        )
        private val GENERIC_NAV_EXCLUSIONS = setOf(
            "search", "back", "navigate up", "clear query",
            "chats", "updates", "communities", "calls",
            "new chat", "camera", "more options", "meta ai",
        )
    }
}
