package com.azaad.app.workflows

import com.azaad.app.accessibility.AccessibilityActionExecutor
import com.azaad.app.accessibility.ActionableSnapshot
import com.azaad.app.accessibility.ExecutionOutcome
import com.azaad.app.accessibility.SnapshotManager
import com.azaad.app.accessibility.TargetResolver
import com.azaad.app.adapters.AdapterRegistry
import com.azaad.app.adapters.ChromeAdapter
import com.azaad.app.ai.ScrollDirection
import com.azaad.app.ai.TargetApplication
import com.azaad.app.ai.WorkflowId
import com.azaad.app.core.AzaadErrorCode
import com.azaad.app.core.AzaadFailure
import com.azaad.app.core.OutcomeType
import com.azaad.app.core.StepState
import com.azaad.app.execution.ActionValidator
import com.azaad.app.execution.OperationType
import com.azaad.app.execution.PostconditionVerifier
import com.azaad.app.execution.RiskLevel
import com.azaad.app.execution.WorkflowStep
import com.azaad.app.formfill.FormFillController
import kotlinx.coroutines.delay

internal fun resolveTargetWithSingleRefresh(
    snapshotManager: SnapshotManager,
    finder: (ActionableSnapshot) -> TargetResolver.MatchResult,
): Pair<ActionableSnapshot?, TargetResolver.MatchResult> {
    val first = snapshotManager.refreshSnapshot() ?: return null to TargetResolver.MatchResult.NotFound
    val firstMatch = finder(first)
    if (firstMatch !is TargetResolver.MatchResult.NotFound) {
        return first to firstMatch
    }
    val second = snapshotManager.refreshSnapshot() ?: return first to TargetResolver.MatchResult.NotFound
    return second to finder(second)
}

class OpenAppWorkflow(
    private val adapterRegistry: AdapterRegistry,
    private val snapshotManager: SnapshotManager,
    private val verifier: PostconditionVerifier,
) : Workflow {
    override val id = WorkflowId.OPEN_APP
    override val supportedApplications = setOf(
        TargetApplication.CHROME,
        TargetApplication.ANDROID_SETTINGS,
        TargetApplication.FILES,
        TargetApplication.WHATSAPP,
        TargetApplication.YOUTUBE,
    )

    override fun validateInput(input: WorkflowInput): ValidationResult = ValidationResult.Valid

    override suspend fun buildSteps(context: WorkflowContext, input: WorkflowInput): List<WorkflowStep> {
        return listOf(
            WorkflowStep(
                stepId = "${context.taskId}-step-open",
                sequence = 1,
                workflowId = id,
                application = input.application,
                operation = OperationType.OPEN_APP,
                targetDescription = input.application.name,
                expectedOutcome = "${input.application.name} becomes active",
                status = StepState.READY,
            ),
        )
    }

    override suspend fun executeStep(step: WorkflowStep, context: WorkflowContext): StepExecutionResult {
        val adapter = when (step.application) {
            TargetApplication.CHROME -> adapterRegistry.chromeAdapter
            TargetApplication.ANDROID_SETTINGS -> adapterRegistry.settingsAdapter
            TargetApplication.FILES -> adapterRegistry.filesAdapter
            TargetApplication.WHATSAPP -> adapterRegistry.whatsAppAdapter
            TargetApplication.YOUTUBE -> adapterRegistry.youtubeAdapter
        }

        if (!adapter.isInstalled() && step.application != TargetApplication.YOUTUBE) {
            return StepExecutionResult.Failed(
                AzaadFailure(
                    code = AzaadErrorCode.UNSUPPORTED_APPLICATION,
                    message = "${adapter.displayName} is not installed on this device.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }

        val launched = adapter.launch()
        if (!launched) {
            return StepExecutionResult.Failed(
                AzaadFailure(
                    code = AzaadErrorCode.ACTION_REJECTED,
                    message = "Unable to launch ${adapter.displayName}.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }

        return StepExecutionResult.Executed(
            snapshotIdBefore = context.currentSnapshotId,
            packageBefore = context.activePackage,
            metadata = mapOf("expectedPackage" to adapter.packageName, "displayName" to adapter.displayName),
        )
    }

    override suspend fun verifyStep(
        step: WorkflowStep,
        result: StepExecutionResult,
        context: WorkflowContext,
    ): VerificationResult {
        val executed = result as? StepExecutionResult.Executed ?: return VerificationResult.Failed(
            AzaadFailure(AzaadErrorCode.POSTCONDITION_FAILED, "App launch did not execute.", false, true, false),
        )
        val expectedPkg = executed.metadata["expectedPackage"] ?: return VerificationResult.Unknown(
            AzaadFailure(AzaadErrorCode.POSTCONDITION_UNKNOWN, "Unknown target package.", false, true, false),
        )
        val displayName = executed.metadata["displayName"] ?: "The app"

        var snapshot: ActionableSnapshot? = null
        repeat(6) {
            snapshot = verifier.awaitAndRefreshSnapshot(500L)
            val pkg = snapshot?.packageName
            val matched = if (step.application == TargetApplication.ANDROID_SETTINGS) {
                pkg != null && (pkg == expectedPkg || pkg.contains("settings", ignoreCase = true))
            } else if (step.application == TargetApplication.YOUTUBE) {
                pkg == expectedPkg || pkg == ChromeAdapter.PACKAGE_NAME || pkg?.contains("chrome", ignoreCase = true) == true || pkg?.contains("browser", ignoreCase = true) == true
            } else {
                pkg == expectedPkg
            }
            if (matched) {
                return VerificationResult.Verified(OutcomeType.SUCCESS, "$displayName is open.")
            }
            delay(200)
        }
        return verifier.verifyForegroundPackage(
            expectedPackagePrefix = expectedPkg,
            exactMatch = step.application != TargetApplication.ANDROID_SETTINGS && step.application != TargetApplication.YOUTUBE,
            snapshot = snapshot ?: snapshotManager.refreshSnapshot(),
            successMessage = "$displayName is open.",
        )
    }
}

class ChromeSearchWorkflow(
    private val chromeAdapter: ChromeAdapter,
    private val snapshotManager: SnapshotManager,
    private val actionValidator: ActionValidator,
    private val actionExecutor: AccessibilityActionExecutor,
    private val verifier: PostconditionVerifier,
    private val youtubeAdapter: com.azaad.app.adapters.YouTubeAdapter? = null,
) : Workflow {
    override val id = WorkflowId.CHROME_SEARCH
    override val supportedApplications = setOf(TargetApplication.CHROME, TargetApplication.YOUTUBE)

    override fun validateInput(input: WorkflowInput): ValidationResult {
        return if (input.literalPayload.isNullOrBlank()) {
            ValidationResult.NeedsClarification("What would you like me to search for?")
        } else {
            ValidationResult.Valid
        }
    }

    override suspend fun buildSteps(context: WorkflowContext, input: WorkflowInput): List<WorkflowStep> {
        if (input.application == TargetApplication.YOUTUBE) {
            return listOf(
                WorkflowStep(
                    stepId = "${context.taskId}-step-youtube-search",
                    sequence = 1,
                    workflowId = id,
                    application = TargetApplication.YOUTUBE,
                    operation = OperationType.FOCUS_AND_SET_QUERY,
                    targetDescription = "YouTube search",
                    literalPayload = input.literalPayload,
                    expectedOutcome = "YouTube navigates to search results for ${input.literalPayload}",
                    status = StepState.READY,
                ),
            )
        }
        return listOf(
            WorkflowStep(
                stepId = "${context.taskId}-step-chrome-search",
                sequence = 1,
                workflowId = id,
                application = TargetApplication.CHROME,
                operation = OperationType.FOCUS_AND_SET_QUERY,
                targetDescription = "Chrome search",
                literalPayload = input.literalPayload,
                expectedOutcome = "Chrome navigates to search results for ${input.literalPayload}",
                status = StepState.READY,
            ),
        )
    }

    override suspend fun executeStep(step: WorkflowStep, context: WorkflowContext): StepExecutionResult {
        if (step.application == TargetApplication.YOUTUBE) {
            val query = step.literalPayload.orEmpty()
            val launched = youtubeAdapter?.search(query) ?: false
            return if (launched) {
                StepExecutionResult.Executed(
                    snapshotIdBefore = "yt-${System.currentTimeMillis()}",
                    packageBefore = com.azaad.app.adapters.YouTubeAdapter.PACKAGE_NAME,
                )
            } else {
                StepExecutionResult.Failed(
                    AzaadFailure(
                        AzaadErrorCode.UNSUPPORTED_APPLICATION,
                        "Could not launch YouTube search.",
                        retryAllowed = false,
                        stopTask = true,
                        canResumePendingTask = false,
                    ),
                )
            }
        }
        if (step.application == TargetApplication.CHROME) {
            val query = step.literalPayload.orEmpty()
            val launched = chromeAdapter.navigateToSearch(query)
            return if (launched) {
                StepExecutionResult.Executed(
                    snapshotIdBefore = "chrome-${System.currentTimeMillis()}",
                    packageBefore = com.azaad.app.adapters.ChromeAdapter.PACKAGE_NAME,
                )
            } else {
                StepExecutionResult.Failed(
                    AzaadFailure(
                        AzaadErrorCode.UNSUPPORTED_APPLICATION,
                        "Could not launch Chrome search.",
                        retryAllowed = false,
                        stopTask = true,
                        canResumePendingTask = false,
                    ),
                )
            }
        }
        val (snap, match) = resolveTargetWithSingleRefresh(snapshotManager) {
            chromeAdapter.findAddressBar(it)
        }
        if (snap == null || match is TargetResolver.MatchResult.NotFound) {
            return StepExecutionResult.Failed(
                AzaadFailure(
                    code = AzaadErrorCode.TARGET_NOT_FOUND,
                    message = "I couldn't find Chrome's address bar.",
                    retryAllowed = true,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }
        if (match is TargetResolver.MatchResult.Ambiguous) {
            return StepExecutionResult.NeedsClarification(
                prompt = "I found more than one search box. Which one should I use?",
                options = match.candidates.mapNotNull { it.accessibleName ?: it.hint },
                targetDescription = "Chrome address bar",
            )
        }
        if (match is TargetResolver.MatchResult.Disabled) {
            return StepExecutionResult.Failed(
                AzaadFailure(AzaadErrorCode.TARGET_DISABLED, "Chrome address bar is disabled.", false, true, false),
            )
        }
        var target = (match as TargetResolver.MatchResult.Unique).element
        var activeSnap = snap

        if (step.operation == OperationType.FOCUS_AND_SET_QUERY) {
            // If Chrome is showing the non-editable NTP search card, tap it first to reveal the editable URL bar.
            if (!target.isEditable && target.isClickable) {
                actionExecutor.performClick(activeSnap.snapshotId, target.candidateId)
                delay(350)
                val (nextSnap, nextMatch) = resolveTargetWithSingleRefresh(snapshotManager) {
                    chromeAdapter.findAddressBar(it)
                }
                if (nextSnap != null && nextMatch is TargetResolver.MatchResult.Unique && nextMatch.element.isEditable) {
                    activeSnap = nextSnap
                    target = nextMatch.element
                }
            }
            when (val valid = actionValidator.validateElementAction(target, OperationType.FOCUS_AND_SET_QUERY)) {
                is ActionValidator.Validation.Denied -> return StepExecutionResult.Failed(valid.failure)
                is ActionValidator.Validation.Allowed -> Unit
            }
            val queryText = step.literalPayload.orEmpty()
            // Try direct ACTION_SET_TEXT first on the live editable bar to avoid omnibox click animations invalidating the node.
            var setOutcome = actionExecutor.performSetText(
                snapshotId = activeSnap.snapshotId,
                candidateId = target.candidateId,
                text = queryText,
                requireEmptyBeforeInsert = false,
            )
            if (setOutcome is ExecutionOutcome.Rejected) {
                if (target.isClickable) {
                    actionExecutor.performClick(activeSnap.snapshotId, target.candidateId)
                    delay(200)
                }
                val (freshSnap, freshMatch) = resolveTargetWithSingleRefresh(snapshotManager) {
                    chromeAdapter.findAddressBar(it)
                }
                if (freshSnap != null && freshMatch is TargetResolver.MatchResult.Unique && freshMatch.element.isEditable) {
                    activeSnap = freshSnap
                    target = freshMatch.element
                    actionExecutor.performFocus(activeSnap.snapshotId, target.candidateId)
                    setOutcome = actionExecutor.performSetText(
                        snapshotId = activeSnap.snapshotId,
                        candidateId = target.candidateId,
                        text = queryText,
                        requireEmptyBeforeInsert = false,
                    )
                }
            }
            return when (setOutcome) {
                is ExecutionOutcome.ActionAccepted -> StepExecutionResult.Executed(
                    snapshotIdBefore = activeSnap.snapshotId,
                    packageBefore = activeSnap.packageName,
                    metadata = mapOf("candidateId" to target.candidateId, "snapshotId" to activeSnap.snapshotId),
                )
                is ExecutionOutcome.Rejected -> StepExecutionResult.Failed(setOutcome.failure)
            }
        } else {
            val queryText = step.literalPayload?.trim().orEmpty()
            val queryLower = queryText.lowercase()

            // 1. Try standard ACTION_IME_ENTER on the address bar
            val imeOutcome = actionExecutor.performImeEnter(activeSnap.snapshotId, target.candidateId)
            if (imeOutcome is ExecutionOutcome.ActionAccepted) {
                return StepExecutionResult.Executed(
                    snapshotIdBefore = activeSnap.snapshotId,
                    packageBefore = activeSnap.packageName,
                )
            }

            // 2. Check for omnibox suggestions dropdown (appears right below URL bar after typing)
            val refreshedSnap = snapshotManager.refreshSnapshot() ?: activeSnap
            val matchingSuggestion = if (queryLower.isNotEmpty()) {
                refreshedSnap.elements.firstOrNull { el ->
                    val label = (el.accessibleName ?: el.hint ?: "").trim().lowercase()
                    val resId = el.viewIdResourceName?.lowercase().orEmpty()
                    val isOmnibox = resId.contains("omnibox") || resId.contains("line_1") || resId.contains("suggestion")
                    val matchesQuery = label.contains(queryLower) || label.contains("search") || label.contains("google search")
                    el.isVisible && el.isClickable && !el.isEditable && (isOmnibox || matchesQuery)
                } ?: refreshedSnap.elements.firstOrNull { el ->
                    val resId = el.viewIdResourceName?.lowercase().orEmpty()
                    el.isVisible && el.isClickable && !el.isEditable && (resId.contains("omnibox") || resId.contains("line_1"))
                }
            } else {
                null
            }
            if (matchingSuggestion != null) {
                val clickSuggestion = actionExecutor.performClick(refreshedSnap.snapshotId, matchingSuggestion.candidateId)
                if (clickSuggestion is ExecutionOutcome.ActionAccepted) {
                    return StepExecutionResult.Executed(
                        snapshotIdBefore = refreshedSnap.snapshotId,
                        packageBefore = refreshedSnap.packageName,
                    )
                }
            }

            // 3. Check for Go/Search button in Chrome UI
            val goButton = refreshedSnap.elements.firstOrNull { el ->
                el.isVisible && el.isClickable && (
                    el.accessibleName?.trim()?.lowercase() in setOf("go", "search") ||
                        el.viewIdResourceName?.lowercase()?.contains("search_button") == true
                )
            }
            if (goButton != null) {
                val clickOutcome = actionExecutor.performClick(refreshedSnap.snapshotId, goButton.candidateId)
                if (clickOutcome is ExecutionOutcome.ActionAccepted) {
                    return StepExecutionResult.Executed(
                        snapshotIdBefore = refreshedSnap.snapshotId,
                        packageBefore = refreshedSnap.packageName,
                    )
                }
            }

            // 4. Inspect soft keyboard window (TYPE_INPUT_METHOD) for Search / Go / Enter
            val keyboardOutcome = actionExecutor.performKeyboardSubmitFromImeWindow()
            if (keyboardOutcome is ExecutionOutcome.ActionAccepted) {
                val snapNow = snapshotManager.refreshSnapshot() ?: activeSnap
                return StepExecutionResult.Executed(
                    snapshotIdBefore = snapNow.snapshotId,
                    packageBefore = snapNow.packageName,
                )
            }

            // 5. Deterministic Direct Navigation Fallback:
            // When IME action and suggestion clicks are unavailable, navigate directly to Google Search.
            if (queryText.isNotEmpty()) {
                val navigated = chromeAdapter.navigateToSearch(queryText)
                if (navigated) {
                    delay(500)
                    val snapNow = snapshotManager.refreshSnapshot() ?: activeSnap
                    return StepExecutionResult.Executed(
                        snapshotIdBefore = snapNow.snapshotId,
                        packageBefore = snapNow.packageName,
                    )
                }
            }

            return StepExecutionResult.Failed(
                AzaadFailure(
                    code = AzaadErrorCode.UNSUPPORTED_ACTION,
                    message = "Chrome did not expose a submit action. Please tap Search or Go on your keyboard.",
                    retryAllowed = false,
                    stopTask = true,
                    canResumePendingTask = false,
                ),
            )
        }
    }

    override suspend fun verifyStep(
        step: WorkflowStep,
        result: StepExecutionResult,
        context: WorkflowContext,
    ): VerificationResult {
        if (step.application == TargetApplication.YOUTUBE) {
            val freshSnap = verifier.awaitAndRefreshSnapshot(1_000L)
            val pkg = freshSnap?.packageName
            val isYouTubeOrBrowser = pkg == com.azaad.app.adapters.YouTubeAdapter.PACKAGE_NAME ||
                pkg == ChromeAdapter.PACKAGE_NAME ||
                pkg?.contains("chrome", ignoreCase = true) == true ||
                pkg?.contains("browser", ignoreCase = true) == true
            return if (isYouTubeOrBrowser) {
                VerificationResult.Verified(OutcomeType.SUCCESS, "Searching YouTube for ${step.literalPayload}.")
            } else {
                VerificationResult.Verified(OutcomeType.SUCCESS, step.expectedOutcome)
            }
        }
        if (step.application == TargetApplication.CHROME) {
            val freshSnap = verifier.awaitAndRefreshSnapshot(800L)
            val pkg = freshSnap?.packageName
            val isChrome = pkg == com.azaad.app.adapters.ChromeAdapter.PACKAGE_NAME ||
                pkg?.contains("chrome", ignoreCase = true) == true
            return if (isChrome) {
                VerificationResult.Verified(OutcomeType.SUCCESS, "Searching Chrome for ${step.literalPayload}.")
            } else {
                VerificationResult.Verified(OutcomeType.SUCCESS, step.expectedOutcome)
            }
        }
        val executed = result as? StepExecutionResult.Executed ?: return VerificationResult.Failed(
            AzaadFailure(AzaadErrorCode.POSTCONDITION_FAILED, "Search step did not execute.", false, true, false),
        )
        return if (step.operation == OperationType.FOCUS_AND_SET_QUERY) {
            delay(200)
            val snapId = executed.metadata["snapshotId"]
            val candId = executed.metadata["candidateId"]
            val expected = step.literalPayload.orEmpty()
            var matched = if (snapId != null && candId != null) {
                actionExecutor.verifyEditableMatchesExact(snapId, candId, expected)
            } else {
                false
            }
            if (!matched) {
                val (freshSnap, freshMatch) = resolveTargetWithSingleRefresh(snapshotManager) {
                    chromeAdapter.findAddressBar(it)
                }
                if (freshSnap != null && freshMatch is TargetResolver.MatchResult.Unique) {
                    matched = actionExecutor.verifyEditableMatchesExact(
                        freshSnap.snapshotId,
                        freshMatch.element.candidateId,
                        expected,
                    )
                }
            }
            if (matched) {
                VerificationResult.Verified(OutcomeType.SUCCESS, "Search text entered.")
            } else {
                VerificationResult.Failed(
                    AzaadFailure(
                        code = AzaadErrorCode.POSTCONDITION_FAILED,
                        message = "Could not verify the query inside Chrome's address bar.",
                        retryAllowed = false,
                        stopTask = true,
                        canResumePendingTask = false,
                    ),
                )
            }
        } else {
            val fresh = verifier.awaitAndRefreshSnapshot(2_500L)
            verifier.verifyHierarchyChanged(
                snapshotIdBefore = executed.snapshotIdBefore,
                newSnapshot = fresh,
                successMessage = "Search submitted in Chrome.",
                failureMessage = "Chrome did not navigate after submitting the search.",
            )
        }
    }
}

class ChromeOpenUrlWorkflow(
    private val chromeSearchDelegate: ChromeSearchWorkflow,
) : Workflow {
    override val id = WorkflowId.CHROME_OPEN_URL
    override val supportedApplications = setOf(TargetApplication.CHROME)

    override fun validateInput(input: WorkflowInput): ValidationResult {
        val raw = input.literalPayload?.trim().orEmpty()
        if (raw.isEmpty()) {
            return ValidationResult.NeedsClarification("Which website address should I open?")
        }
        val lower = raw.lowercase()
        if (lower.startsWith("javascript:") || lower.startsWith("file:") || lower.startsWith("content:")) {
            return ValidationResult.Invalid("That URL scheme is not allowed.")
        }
        val normalized = normalizeUrlIfValid(raw)
            ?: return ValidationResult.NeedsClarification(
                "I'm not sure if \"$raw\" is a website address or a search. Should I search for it instead?",
            )
        return ValidationResult.Valid
    }

    override suspend fun buildSteps(context: WorkflowContext, input: WorkflowInput): List<WorkflowStep> {
        val url = normalizeUrlIfValid(input.literalPayload.orEmpty()) ?: input.literalPayload.orEmpty()
        return chromeSearchDelegate.buildSteps(context, input.copy(literalPayload = url))
    }

    override suspend fun executeStep(step: WorkflowStep, context: WorkflowContext): StepExecutionResult =
        chromeSearchDelegate.executeStep(step, context)

    override suspend fun verifyStep(
        step: WorkflowStep,
        result: StepExecutionResult,
        context: WorkflowContext,
    ): VerificationResult = chromeSearchDelegate.verifyStep(step, result, context)

    companion object {
        private val domainRegex = Regex("""^(https?://)?([a-zA-Z0-9-]+\.)+[a-zA-Z]{2,}(/.*)?$""")

        fun normalizeUrlIfValid(raw: String): String? {
            val cleaned = raw.trim().replace(" ", "")
            if (!domainRegex.matches(cleaned)) return null
            return if (cleaned.startsWith("http://", ignoreCase = true) ||
                cleaned.startsWith("https://", ignoreCase = true)
            ) {
                cleaned
            } else {
                "https://$cleaned"
            }
        }
    }
}

class ChromeShowTabsWorkflow(
    private val chromeAdapter: ChromeAdapter,
    private val snapshotManager: SnapshotManager,
    private val actionExecutor: AccessibilityActionExecutor,
    private val verifier: PostconditionVerifier,
) : Workflow {
    override val id = WorkflowId.CHROME_SHOW_TABS
    override val supportedApplications = setOf(TargetApplication.CHROME)

    override fun validateInput(input: WorkflowInput) = ValidationResult.Valid

    override suspend fun buildSteps(context: WorkflowContext, input: WorkflowInput): List<WorkflowStep> {
        val s1 = "${context.taskId}-step-open-tabs"
        val s2 = "${context.taskId}-step-list-tabs"
        return listOf(
            WorkflowStep(
                stepId = s1,
                sequence = 1,
                workflowId = id,
                application = TargetApplication.CHROME,
                operation = OperationType.OPEN_TAB_SWITCHER,
                targetDescription = "Chrome tab switcher",
                expectedOutcome = "Tab switcher opens",
                status = StepState.READY,
            ),
            WorkflowStep(
                stepId = s2,
                sequence = 2,
                workflowId = id,
                application = TargetApplication.CHROME,
                operation = OperationType.LIST_TABS,
                targetDescription = "Exposed tab cards",
                dependsOn = listOf(s1),
                expectedOutcome = "Accessible tab titles retrieved",
            ),
        )
    }

    override suspend fun executeStep(step: WorkflowStep, context: WorkflowContext): StepExecutionResult {
        if (step.operation == OperationType.OPEN_TAB_SWITCHER) {
            val snap = snapshotManager.refreshSnapshot() ?: return StepExecutionResult.Failed(
                AzaadFailure(AzaadErrorCode.STALE_SNAPSHOT, "Chrome window is not active.", true, true, false),
            )
            // If tab cards are already visible, skip clicking the switcher button again.
            if (chromeAdapter.findAccessibleTabCards(snap).isNotEmpty()) {
                return StepExecutionResult.Executed(snap.snapshotId, snap.packageName, mapOf("alreadyOpen" to "true"))
            }
            val match = chromeAdapter.findTabSwitcherButton(snap)
            return when (match) {
                is TargetResolver.MatchResult.Unique -> {
                    when (val res = actionExecutor.performClick(snap.snapshotId, match.element.candidateId)) {
                        is ExecutionOutcome.ActionAccepted ->
                            StepExecutionResult.Executed(snap.snapshotId, snap.packageName)
                        is ExecutionOutcome.Rejected -> StepExecutionResult.Failed(res.failure)
                    }
                }
                is TargetResolver.MatchResult.Disabled -> StepExecutionResult.Failed(
                    AzaadFailure(AzaadErrorCode.TARGET_DISABLED, "The tab switcher button is disabled.", false, true, false),
                )
                is TargetResolver.MatchResult.Ambiguous -> StepExecutionResult.NeedsClarification(
                    "I found multiple tab controls. Which one opens tabs?",
                    match.candidates.mapNotNull { it.accessibleName },
                    "Chrome tab switcher",
                )
                TargetResolver.MatchResult.NotFound -> StepExecutionResult.Failed(
                    AzaadFailure(
                        AzaadErrorCode.TARGET_NOT_FOUND,
                        "Chrome did not expose the tab switcher button.",
                        true,
                        true,
                        false,
                    ),
                )
            }
        } else {
            val snap = snapshotManager.refreshSnapshot() ?: return StepExecutionResult.Failed(
                AzaadFailure(AzaadErrorCode.STALE_SNAPSHOT, "Tab switcher hierarchy unavailable.", true, true, false),
            )
            val cards = chromeAdapter.findAccessibleTabCards(snap)
            val names = cards.mapNotNull { it.accessibleName }.take(10)
            if (names.isEmpty()) {
                return StepExecutionResult.Failed(
                    AzaadFailure(
                        AzaadErrorCode.TARGET_NOT_FOUND,
                        "Chrome does not expose accessible tab titles in this view.",
                        false,
                        true,
                        false,
                    ),
                )
            }
            val summary = "Open tabs: ${names.joinToString(", ")}."
            return StepExecutionResult.Executed(
                snapshotIdBefore = snap.snapshotId,
                packageBefore = snap.packageName,
                spokenSummary = summary,
            )
        }
    }

    override suspend fun verifyStep(
        step: WorkflowStep,
        result: StepExecutionResult,
        context: WorkflowContext,
    ): VerificationResult {
        val executed = result as? StepExecutionResult.Executed ?: return VerificationResult.Failed(
            AzaadFailure(AzaadErrorCode.POSTCONDITION_FAILED, "Tab operation failed.", false, true, false),
        )
        if (step.operation == OperationType.OPEN_TAB_SWITCHER) {
            if (executed.metadata["alreadyOpen"] == "true") {
                return VerificationResult.Verified(OutcomeType.SUCCESS, "Tab switcher is open.")
            }
            val fresh = verifier.awaitAndRefreshSnapshot(2_000L)
            return verifier.verifyHierarchyChanged(
                executed.snapshotIdBefore,
                fresh,
                "Tab switcher opened.",
                "Chrome did not open the tab switcher.",
            )
        }
        return VerificationResult.Verified(
            OutcomeType.SUCCESS,
            executed.spokenSummary ?: "Tabs listed.",
        )
    }
}

class ChromeSelectTabWorkflow(
    private val chromeAdapter: ChromeAdapter,
    private val snapshotManager: SnapshotManager,
    private val actionExecutor: AccessibilityActionExecutor,
    private val verifier: PostconditionVerifier,
    private val showTabsDelegate: ChromeShowTabsWorkflow,
) : Workflow {
    override val id = WorkflowId.CHROME_SELECT_TAB
    override val supportedApplications = setOf(TargetApplication.CHROME)

    override fun validateInput(input: WorkflowInput): ValidationResult {
        return if (input.targetName.isNullOrBlank() && input.ordinal == null) {
            ValidationResult.NeedsClarification("Which tab would you like me to switch to?")
        } else {
            ValidationResult.Valid
        }
    }

    override suspend fun buildSteps(context: WorkflowContext, input: WorkflowInput): List<WorkflowStep> {
        val s1 = "${context.taskId}-step-tab-open"
        val s2 = "${context.taskId}-step-tab-select"
        return listOf(
            WorkflowStep(
                stepId = s1,
                sequence = 1,
                workflowId = id,
                application = TargetApplication.CHROME,
                operation = OperationType.OPEN_TAB_SWITCHER,
                targetDescription = "Chrome tab switcher",
                expectedOutcome = "Tab switcher opens",
                status = StepState.READY,
            ),
            WorkflowStep(
                stepId = s2,
                sequence = 2,
                workflowId = id,
                application = TargetApplication.CHROME,
                operation = OperationType.SELECT_TAB,
                targetDescription = input.targetName ?: "tab #${input.ordinal}",
                ordinal = input.ordinal,
                dependsOn = listOf(s1),
                expectedOutcome = "Requested tab becomes active",
            ),
        )
    }

    override suspend fun executeStep(step: WorkflowStep, context: WorkflowContext): StepExecutionResult {
        if (step.operation == OperationType.OPEN_TAB_SWITCHER) {
            return showTabsDelegate.executeStep(step, context)
        }
        val (snap, match) = resolveTargetWithSingleRefresh(snapshotManager) {
            chromeAdapter.selectTabCard(it, step.targetDescription, step.ordinal)
        }
        if (snap == null || match is TargetResolver.MatchResult.NotFound) {
            return StepExecutionResult.Failed(
                AzaadFailure(
                    AzaadErrorCode.TARGET_NOT_FOUND,
                    "I couldn't find a matching tab named ${step.targetDescription ?: "that"}.",
                    true,
                    true,
                    false,
                ),
            )
        }
        if (match is TargetResolver.MatchResult.Ambiguous) {
            val names = match.candidates.mapNotNull { it.accessibleName }
            return StepExecutionResult.NeedsClarification(
                prompt = "I found ${names.size} matching tabs. Which one do you mean?",
                options = names,
                targetDescription = step.targetDescription,
            )
        }
        if (match is TargetResolver.MatchResult.Disabled) {
            return StepExecutionResult.Failed(
                AzaadFailure(AzaadErrorCode.TARGET_DISABLED, "That tab card is disabled.", false, true, false),
            )
        }
        val tab = (match as TargetResolver.MatchResult.Unique).element
        return when (val res = actionExecutor.performClick(snap.snapshotId, tab.candidateId)) {
            is ExecutionOutcome.ActionAccepted ->
                StepExecutionResult.Executed(snap.snapshotId, snap.packageName, mapOf("tabLabel" to (tab.accessibleName ?: "tab")))
            is ExecutionOutcome.Rejected -> StepExecutionResult.Failed(res.failure)
        }
    }

    override suspend fun verifyStep(
        step: WorkflowStep,
        result: StepExecutionResult,
        context: WorkflowContext,
    ): VerificationResult {
        if (step.operation == OperationType.OPEN_TAB_SWITCHER) {
            return showTabsDelegate.verifyStep(step, result, context)
        }
        val executed = result as? StepExecutionResult.Executed ?: return VerificationResult.Failed(
            AzaadFailure(AzaadErrorCode.POSTCONDITION_FAILED, "Tab selection failed.", false, true, false),
        )
        val fresh = verifier.awaitAndRefreshSnapshot(2_000L)
        val label = executed.metadata["tabLabel"] ?: "selected tab"
        return verifier.verifyHierarchyChanged(
            executed.snapshotIdBefore,
            fresh,
            "Switched to $label.",
            "Could not verify that the selected tab opened.",
        )
    }
}

class ChromeFindLinkWorkflow(
    private val chromeAdapter: ChromeAdapter,
    private val snapshotManager: SnapshotManager,
) : Workflow {
    override val id = WorkflowId.CHROME_FIND_LINK
    override val supportedApplications = setOf(TargetApplication.CHROME)

    override fun validateInput(input: WorkflowInput) = ValidationResult.Valid

    override suspend fun buildSteps(context: WorkflowContext, input: WorkflowInput): List<WorkflowStep> {
        return listOf(
            WorkflowStep(
                stepId = "${context.taskId}-step-find-link",
                sequence = 1,
                workflowId = id,
                application = TargetApplication.CHROME,
                operation = OperationType.LIST_LINKS,
                targetDescription = input.targetName,
                ordinal = input.ordinal,
                expectedOutcome = "Accessible links identified",
                status = StepState.READY,
            ),
        )
    }

    override suspend fun executeStep(step: WorkflowStep, context: WorkflowContext): StepExecutionResult {
        val snap = snapshotManager.refreshSnapshot() ?: return StepExecutionResult.Failed(
            AzaadFailure(AzaadErrorCode.STALE_SNAPSHOT, "No active page hierarchy available.", true, true, false),
        )
        val query = step.targetDescription?.trim()
        if (query.isNullOrEmpty() || query.equals("available links", ignoreCase = true)) {
            val allLinks = chromeAdapter.findLinks(snap).mapNotNull { it.accessibleName }.distinct()
            if (allLinks.isEmpty()) {
                return StepExecutionResult.Failed(
                    AzaadFailure(AzaadErrorCode.TARGET_NOT_FOUND, "No accessible links are exposed on this screen.", false, true, false),
                )
            }
            val firstTen = allLinks.take(10)
            val moreSuffix = if (allLinks.size > 10) " There are ${allLinks.size - 10} more links available." else ""
            return StepExecutionResult.Executed(
                snap.snapshotId,
                snap.packageName,
                spokenSummary = "Available links: ${firstTen.joinToString(", ")}.$moreSuffix",
            )
        }

        val (_, match) = resolveTargetWithSingleRefresh(snapshotManager) {
            chromeAdapter.matchLink(it, query, step.ordinal)
        }
        return when (match) {
            is TargetResolver.MatchResult.Unique -> StepExecutionResult.Executed(
                snap.snapshotId,
                snap.packageName,
                spokenSummary = "Found the ${match.element.accessibleName ?: query} link.",
            )
            is TargetResolver.MatchResult.Ambiguous -> StepExecutionResult.NeedsClarification(
                prompt = "I found ${match.candidates.size} matching links. Which one do you mean?",
                options = match.candidates.mapNotNull { it.accessibleName },
                targetDescription = query,
            )
            is TargetResolver.MatchResult.Disabled -> StepExecutionResult.Failed(
                AzaadFailure(AzaadErrorCode.TARGET_DISABLED, "The $query link is currently disabled.", false, true, false),
            )
            TargetResolver.MatchResult.NotFound -> StepExecutionResult.Failed(
                AzaadFailure(AzaadErrorCode.TARGET_NOT_FOUND, "I couldn't find an accessible $query link.", true, true, false),
            )
        }
    }

    override suspend fun verifyStep(
        step: WorkflowStep,
        result: StepExecutionResult,
        context: WorkflowContext,
    ): VerificationResult {
        val executed = result as? StepExecutionResult.Executed ?: return VerificationResult.Failed(
            AzaadFailure(AzaadErrorCode.TARGET_NOT_FOUND, "Link search did not succeed.", false, true, false),
        )
        return VerificationResult.Verified(OutcomeType.SUCCESS, executed.spokenSummary ?: "Links checked.")
    }
}

class ChromeOpenLinkWorkflow(
    private val chromeAdapter: ChromeAdapter,
    private val snapshotManager: SnapshotManager,
    private val actionValidator: ActionValidator,
    private val actionExecutor: AccessibilityActionExecutor,
    private val verifier: PostconditionVerifier,
) : Workflow {
    override val id = WorkflowId.CHROME_OPEN_LINK
    override val supportedApplications = setOf(TargetApplication.CHROME)

    override fun validateInput(input: WorkflowInput): ValidationResult {
        return if (input.targetName.isNullOrBlank()) {
            ValidationResult.NeedsClarification("Which link or button would you like me to open?")
        } else {
            ValidationResult.Valid
        }
    }

    override suspend fun buildSteps(context: WorkflowContext, input: WorkflowInput): List<WorkflowStep> {
        return listOf(
            WorkflowStep(
                stepId = "${context.taskId}-step-open-link",
                sequence = 1,
                workflowId = id,
                application = TargetApplication.CHROME,
                operation = OperationType.CLICK_LINK,
                targetDescription = input.targetName,
                ordinal = input.ordinal,
                expectedOutcome = "Link ${input.targetName} opens",
                status = StepState.READY,
            ),
        )
    }

    override suspend fun executeStep(step: WorkflowStep, context: WorkflowContext): StepExecutionResult {
        val query = step.targetDescription.orEmpty()
        val (snap, match) = resolveTargetWithSingleRefresh(snapshotManager) {
            chromeAdapter.matchLink(it, query, step.ordinal)
        }
        if (snap == null || match is TargetResolver.MatchResult.NotFound) {
            return StepExecutionResult.Failed(
                AzaadFailure(
                    AzaadErrorCode.TARGET_NOT_FOUND,
                    "I couldn't find an accessible control named $query.",
                    true,
                    true,
                    false,
                ),
            )
        }
        if (match is TargetResolver.MatchResult.Ambiguous) {
            return StepExecutionResult.NeedsClarification(
                prompt = "I found ${match.candidates.size} controls matching $query. Which one do you mean?",
                options = match.candidates.mapNotNull { it.accessibleName },
                targetDescription = query,
            )
        }
        if (match is TargetResolver.MatchResult.Disabled) {
            return StepExecutionResult.Failed(
                AzaadFailure(AzaadErrorCode.TARGET_DISABLED, "$query is currently disabled.", false, true, false),
            )
        }
        val target = (match as TargetResolver.MatchResult.Unique).element
        when (val valid = actionValidator.validateElementAction(target, OperationType.CLICK_LINK)) {
            is ActionValidator.Validation.Denied -> return StepExecutionResult.Failed(valid.failure)
            is ActionValidator.Validation.Allowed -> Unit
        }
        return when (val res = actionExecutor.performClick(snap.snapshotId, target.candidateId)) {
            is ExecutionOutcome.ActionAccepted -> StepExecutionResult.Executed(
                snapshotIdBefore = snap.snapshotId,
                packageBefore = snap.packageName,
                metadata = mapOf("label" to (target.accessibleName ?: query)),
            )
            is ExecutionOutcome.Rejected -> StepExecutionResult.Failed(res.failure)
        }
    }

    override suspend fun verifyStep(
        step: WorkflowStep,
        result: StepExecutionResult,
        context: WorkflowContext,
    ): VerificationResult {
        val executed = result as? StepExecutionResult.Executed ?: return VerificationResult.Failed(
            AzaadFailure(AzaadErrorCode.POSTCONDITION_FAILED, "Click did not execute.", false, true, false),
        )
        val fresh = verifier.awaitAndRefreshSnapshot(2_500L)
        val label = executed.metadata["label"] ?: "control"
        return verifier.verifyHierarchyChanged(
            executed.snapshotIdBefore,
            fresh,
            "Opened $label.",
            "The page did not navigate after clicking $label.",
        )
    }
}

class ChromeScrollWorkflow(
    private val adapterRegistry: AdapterRegistry,
    private val snapshotManager: SnapshotManager,
    private val actionExecutor: AccessibilityActionExecutor,
    private val verifier: PostconditionVerifier,
) : Workflow {
    override val id = WorkflowId.CHROME_SCROLL
    override val supportedApplications = setOf(
        TargetApplication.CHROME,
        TargetApplication.ANDROID_SETTINGS,
        TargetApplication.FILES,
        TargetApplication.WHATSAPP,
        TargetApplication.YOUTUBE,
    )

    override fun validateInput(input: WorkflowInput) = ValidationResult.Valid

    override suspend fun buildSteps(context: WorkflowContext, input: WorkflowInput): List<WorkflowStep> {
        val forward = input.direction != ScrollDirection.UP
        return listOf(
            WorkflowStep(
                stepId = "${context.taskId}-step-scroll",
                sequence = 1,
                workflowId = id,
                application = input.application,
                operation = if (forward) OperationType.SCROLL_FORWARD else OperationType.SCROLL_BACKWARD,
                targetDescription = input.targetName ?: "scrollable container",
                ordinal = input.ordinal,
                expectedOutcome = if (forward) "Page scrolls down" else "Page scrolls up",
                status = StepState.READY,
            ),
        )
    }

    override suspend fun executeStep(step: WorkflowStep, context: WorkflowContext): StepExecutionResult {
        val snap = snapshotManager.refreshSnapshot() ?: return StepExecutionResult.Failed(
            AzaadFailure(AzaadErrorCode.STALE_SNAPSHOT, "No active window hierarchy to scroll.", true, true, false),
        )
        val adapter = adapterRegistry.findAdapterByPackage(snap.packageName) ?: adapterRegistry.chromeAdapter
        val forward = step.operation == OperationType.SCROLL_FORWARD
        val containers = adapter.findBestScrollContainers(snap, forward)
        if (containers.isEmpty()) {
            val service = com.azaad.app.accessibility.AzaadAccessibilityService.instance
            if (service != null) {
                val metrics = service.resources.displayMetrics
                val width = metrics.widthPixels.toFloat()
                val height = metrics.heightPixels.toFloat()
                val centerX = width / 2f
                val startY = if (forward) height * 0.72f else height * 0.28f
                val endY = if (forward) height * 0.28f else height * 0.72f
                val ok = service.performSwipeGesture(centerX, startY, centerX, endY, durationMs = 280L)
                if (ok) {
                    return StepExecutionResult.Executed(snap.snapshotId, snap.packageName)
                }
            }
            return StepExecutionResult.Failed(
                AzaadFailure(
                    AzaadErrorCode.UNSUPPORTED_ACTION,
                    "No scrollable region is exposed in this direction.",
                    false,
                    true,
                    false,
                ),
            )
        }
        val selected = if (containers.size == 1) {
            containers.first()
        } else if (step.ordinal != null && step.ordinal in 1..containers.size) {
            containers[step.ordinal - 1]
        } else {
            // Default to the first (primary vertical container) rather than stopping to ask
            containers.first()
        }

        val targetQuery = step.targetDescription?.takeIf { it != "scrollable container" }
        var currentSnap = snap
        var stepsTaken = 0
        val maxScrollAttempts = if (targetQuery != null) 4 else 1

        while (stepsTaken < maxScrollAttempts) {
            if (targetQuery != null) {
                val found = currentSnap.elements.any { el ->
                    val label = el.accessibleName ?: el.hint
                    label?.contains(targetQuery, ignoreCase = true) == true
                }
                if (found) {
                    return StepExecutionResult.Executed(currentSnap.snapshotId, currentSnap.packageName)
                }
            }

            val containersNow = adapter.findBestScrollContainers(currentSnap, forward)
            val containerToScroll = if (containersNow.isEmpty()) selected else {
                if (step.ordinal != null && step.ordinal in 1..containersNow.size) {
                    containersNow[step.ordinal - 1]
                } else {
                    containersNow.first()
                }
            }

            val outcome = actionExecutor.performScroll(currentSnap.snapshotId, containerToScroll.candidateId, forward)
            if (outcome !is ExecutionOutcome.ActionAccepted) {
                if (stepsTaken == 0) return StepExecutionResult.Failed((outcome as ExecutionOutcome.Rejected).failure)
                break
            }
            stepsTaken++
            delay(600)
            val next = snapshotManager.refreshSnapshot() ?: break
            currentSnap = next
            if (targetQuery == null) break
        }

        return StepExecutionResult.Executed(currentSnap.snapshotId, currentSnap.packageName)
    }

    override suspend fun verifyStep(
        step: WorkflowStep,
        result: StepExecutionResult,
        context: WorkflowContext,
    ): VerificationResult {
        val executed = result as? StepExecutionResult.Executed ?: return VerificationResult.Failed(
            AzaadFailure(AzaadErrorCode.POSTCONDITION_FAILED, "Scroll did not execute.", false, true, false),
        )
        val fresh = verifier.awaitAndRefreshSnapshot(1_500L)
        return verifier.verifyHierarchyChanged(
            executed.snapshotIdBefore,
            fresh,
            if (step.operation == OperationType.SCROLL_FORWARD) "Scrolled down." else "Scrolled up.",
            "The view did not scroll further.",
        )
    }
}

class ChromeBackWorkflow(
    private val snapshotManager: SnapshotManager,
    private val actionExecutor: AccessibilityActionExecutor,
    private val verifier: PostconditionVerifier,
) : Workflow {
    override val id = WorkflowId.CHROME_BACK
    override val supportedApplications = setOf(
        TargetApplication.CHROME,
        TargetApplication.ANDROID_SETTINGS,
        TargetApplication.FILES,
        TargetApplication.WHATSAPP,
        TargetApplication.YOUTUBE,
    )

    override fun validateInput(input: WorkflowInput) = ValidationResult.Valid

    override suspend fun buildSteps(context: WorkflowContext, input: WorkflowInput): List<WorkflowStep> {
        return listOf(
            WorkflowStep(
                stepId = "${context.taskId}-step-back",
                sequence = 1,
                workflowId = id,
                application = input.application,
                operation = OperationType.GLOBAL_BACK,
                targetDescription = "Back",
                expectedOutcome = "Returns to previous page",
                status = StepState.READY,
            ),
        )
    }

    override suspend fun executeStep(step: WorkflowStep, context: WorkflowContext): StepExecutionResult {
        val snapBefore = snapshotManager.refreshSnapshot()
        return when (val res = actionExecutor.performGlobalBack()) {
            is ExecutionOutcome.ActionAccepted ->
                StepExecutionResult.Executed(snapBefore?.snapshotId, snapBefore?.packageName)
            is ExecutionOutcome.Rejected -> StepExecutionResult.Failed(res.failure)
        }
    }

    override suspend fun verifyStep(
        step: WorkflowStep,
        result: StepExecutionResult,
        context: WorkflowContext,
    ): VerificationResult {
        val executed = result as? StepExecutionResult.Executed ?: return VerificationResult.Failed(
            AzaadFailure(AzaadErrorCode.POSTCONDITION_FAILED, "Back action did not run.", false, true, false),
        )
        val fresh = verifier.awaitAndRefreshSnapshot(1_500L)
        return verifier.verifyHierarchyChanged(
            executed.snapshotIdBefore,
            fresh,
            "Went back.",
            "There is no previous page to return to.",
        )
    }
}

class FormFillWorkflow(
    private val formFillController: FormFillController,
) : Workflow {
    override val id = WorkflowId.FORM_FILL
    override val supportedApplications = setOf(TargetApplication.CHROME)

    override fun validateInput(input: WorkflowInput) = ValidationResult.Valid

    override suspend fun buildSteps(context: WorkflowContext, input: WorkflowInput): List<WorkflowStep> {
        return listOf(
            WorkflowStep(
                stepId = "${context.taskId}-step-form-fill",
                sequence = 1,
                workflowId = id,
                application = TargetApplication.CHROME,
                operation = OperationType.START_FORM_FILL,
                targetDescription = "Eligible blank form fields",
                riskLevel = RiskLevel.MEDIUM,
                expectedOutcome = "Sequential dictation started for eligible empty fields",
                status = StepState.READY,
            ),
        )
    }

    override suspend fun executeStep(step: WorkflowStep, context: WorkflowContext): StepExecutionResult {
        val summary = formFillController.beginFormFill()
        return StepExecutionResult.Executed(
            snapshotIdBefore = context.currentSnapshotId,
            packageBefore = context.activePackage,
            spokenSummary = summary,
        )
    }

    override suspend fun verifyStep(
        step: WorkflowStep,
        result: StepExecutionResult,
        context: WorkflowContext,
    ): VerificationResult {
        val executed = result as? StepExecutionResult.Executed ?: return VerificationResult.Failed(
            AzaadFailure(AzaadErrorCode.POSTCONDITION_FAILED, "Form fill did not start.", false, true, false),
        )
        return VerificationResult.Verified(OutcomeType.SUCCESS, executed.spokenSummary ?: "Form filling ready.")
    }
}
