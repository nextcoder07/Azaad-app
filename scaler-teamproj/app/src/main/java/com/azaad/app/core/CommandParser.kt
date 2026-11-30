package com.azaad.app.core

import com.azaad.app.adapters.ChromeAdapter
import com.azaad.app.adapters.FilesAdapter
import com.azaad.app.adapters.WhatsAppAdapter
import com.azaad.app.ai.ScrollDirection
import com.azaad.app.ai.TargetApplication
import com.azaad.app.ai.WorkflowId
import com.azaad.app.workflows.WorkflowInput

enum class IntentMode {
    COMMAND,
    DICTATION,
    CONFIRMATION,
    CLARIFICATION_ANSWER,
    QUESTION,
    HELP_REQUEST,
    SESSION_CONTROL,
}

enum class SessionControlAction {
    END_SESSION,
    PAUSE_SESSION,
    RESUME_SESSION,
    CANCEL_TASK,
    ENTER_STANDBY,
    WAKE_FROM_STANDBY,
}

sealed class ParseResult {
    data class SessionControl(val action: SessionControlAction) : ParseResult()
    data class LocalWorkflow(
        val goalEnglish: String,
        val workflows: List<WorkflowInput>,
    ) : ParseResult()

    data class QuestionOrHelp(
        val mode: IntentMode,
        val normalizedQuery: String,
    ) : ParseResult()

    data class UnsupportedContentRequest(val reason: String) : ParseResult()
    data class DirectFocusAction(val command: ProtectedCommand) : ParseResult()
    data class NeedsClarification(val prompt: String) : ParseResult()
    data object NeedsInterpretation : ParseResult()
}

/**
 * Deterministic English CommandParser.
 * Always keeps originalTranscript unchanged and normalizes only a temporary comparison copy.
 * Enforces explicit rule precedence (e.g. "search for" before generic "open").
 */
class CommandParser {

    fun parseSessionControl(originalTranscript: String): SessionControlAction? {
        val norm = normalizeForMatching(originalTranscript)
        return when {
            norm in setOf("stop listening", "end session", "stop session", "stop azaad", "quit listening") ->
                SessionControlAction.END_SESSION
            norm in setOf("pause listening", "pause session", "pause") ->
                SessionControlAction.PAUSE_SESSION
            norm in setOf("resume listening", "resume session", "resume", "continue listening") ->
                SessionControlAction.RESUME_SESSION
            norm in setOf("cancel task", "cancel current task", "cancel the current task", "cancel", "stop task") ->
                SessionControlAction.CANCEL_TASK
            norm in setOf("enter standby", "voice standby", "standby", "stand by", "go to sleep", "sleep") ->
                SessionControlAction.ENTER_STANDBY
            norm in setOf("wake up", "wake", "hey azaad", "azaad", "hello azaad") ->
                SessionControlAction.WAKE_FROM_STANDBY
            else -> null
        }
    }

    fun parseConfirmation(originalTranscript: String): ConfirmationDecision {
        val norm = normalizeForMatching(originalTranscript)
        return when {
            norm in setOf("yes", "yeah", "yep", "confirm", "confirmed", "ok", "okay", "sure", "do it", "proceed", "go ahead", "send it") ->
                ConfirmationDecision.CONFIRMED
            norm in setOf("repeat", "try again", "say again", "re-enter", "redo") ->
                ConfirmationDecision.REPEAT
            norm in setOf("no", "nope", "cancel", "stop", "don't", "do not", "abort", "never mind") ->
                ConfirmationDecision.DENIED
            else -> ConfirmationDecision.AMBIGUOUS
        }
    }

    enum class ConfirmationDecision {
        CONFIRMED,
        DENIED,
        REPEAT,
        AMBIGUOUS,
    }

    fun parse(
        originalTranscript: String,
        activePackage: String?,
    ): ParseResult {
        val norm = normalizeForMatching(originalTranscript)
        if (norm.isEmpty()) return ParseResult.NeedsInterpretation

        parseSessionControl(originalTranscript)?.let {
            return ParseResult.SessionControl(it)
        }

        // Unsupported content-reading requests must never go to AI or try to scrape content.
        if (isUnsupportedContentRequest(norm)) {
            return ParseResult.UnsupportedContentRequest(ResponsePolicyEngine.UNSUPPORTED_CONTENT_READING)
        }

        // Task status questions & Help requests
        if (isStatusQuestion(norm)) {
            return ParseResult.QuestionOrHelp(IntentMode.QUESTION, norm)
        }
        if (isHelpRequest(norm)) {
            return ParseResult.QuestionOrHelp(IntentMode.HELP_REQUEST, norm)
        }

        // Bare yes/no outside pending confirmation must not trigger an action.
        if (norm in setOf("yes", "no", "confirm", "okay", "ok")) {
            return ParseResult.NeedsClarification("There is no pending confirmation right now. What would you like me to do?")
        }

        // Reject negated sentences ("Don't open Chrome, open Files") from partial local matching; defer to AI interpreter
        if (Regex("""^(?:don'?t|do not|never|please don'?t)\b""").containsMatchIn(norm)) {
            return ParseResult.NeedsInterpretation
        }

        // Direct focus, continuous scroll, field-stepping, and selection controls (local deterministic)
        when (norm) {
            "stop scroll", "stop scrolling" ->
                return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.STOP_SCROLL))
            "keep scrolling", "keep scrolling down", "continue scrolling", "scroll continuously" ->
                return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.KEEP_SCROLLING, direction = ScrollDirection.DOWN))
            "keep scrolling up", "continue scrolling up" ->
                return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.KEEP_SCROLLING, direction = ScrollDirection.UP))
            "scroll little", "scroll a little", "scroll little down", "scroll down a little" ->
                return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.SCROLL_STEP, direction = ScrollDirection.DOWN))
            "scroll little up", "scroll up a little" ->
                return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.SCROLL_STEP, direction = ScrollDirection.UP))
            "next field", "move to next field", "next box", "next input" ->
                return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.NEXT_FIELD))
            "previous field", "move to previous field", "prev field", "previous box" ->
                return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.PREVIOUS_FIELD))
            "clear field", "clear text", "clear input" ->
                return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.CLEAR_FIELD))
            "select all", "select all text" ->
                return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.SELECT_ALL))
            "click it", "click that", "tap it", "tap that" ->
                return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.CLICK_LOGICAL_TARGET))
            "click", "tap" ->
                return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.CLICK_FOCUSED))
            "skip", "skip ad", "skip the ad", "skip this", "skip this ad" ->
                return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.CLICK_TARGET, targetName = "Skip ad"))
            "pause video", "pause the video", "pause this video", "pause playback" ->
                return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.CLICK_TARGET, targetName = "Pause video"))
            "play video", "play the video", "play this video", "resume video", "resume playback" ->
                return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.CLICK_TARGET, targetName = "Play video"))
            "maximize video", "maximize the video", "maximize this video", "full screen", "fullscreen", "make it full screen", "go full screen", "enter full screen" ->
                return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.CLICK_TARGET, targetName = "Full screen"))
            "minimize video", "minimize the video", "minimize this video", "minimise video", "minimise the video", "exit full screen" ->
                return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.CLICK_TARGET, targetName = "Minimise"))
            "go home", "show home", "show home screen", "home screen", "go to home screen",
            "go to the home screen", "go to home page of phone", "home page of phone",
            "phone home screen", "go to phone home screen", "take me home", "take me to home screen",
            "take me to the home screen", "back to home", "back to home screen", "return to home screen",
            "close app", "close the app", "close this app", "exit app", "exit the app", "exit this app",
            "quit app", "quit the app", "quit this app", "close application", "exit application",
            "close window", "close the window", "close current app", "exit current app",
            "minimize app", "minimise app", "minimize the app", "minimise the app",
            "close youtube", "close you tube", "exit youtube", "exit you tube",
            "close chrome", "exit chrome", "close google chrome", "exit google chrome",
            "close whatsapp", "exit whatsapp",
            "close settings", "exit settings",
            "close files", "exit files",
            "close it", "close this", "close now", "exit now", "exit" ->
                return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.NAVIGATE_HOME))
        }

        if (norm in setOf("open azaad", "open azad", "launch azaad", "launch azad", "show azaad", "open azaad app", "open azad app", "open the app", "open assistant", "bring back azaad")) {
            return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.LAUNCH_AZAAD))
        }

        val closeAppRegex = Regex("""^(?:close|exit|quit|leave|dismiss|minimize|minimise)\s+(?:the\s+)?(?:whole\s+)?(?:current\s+)?(app|application|window|youtube|you\s*tube|chrome|google\s+chrome|whatsapp|whats\s*app|settings|files|azaad|azad)(?:\s+app|\s+application)?$""")
        if (closeAppRegex.matches(norm)) {
            return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.NAVIGATE_HOME))
        }

        if (norm.startsWith("the window is still not closed") ||
            norm.startsWith("the app is still not closed") ||
            norm.startsWith("window is still not closed") ||
            norm.startsWith("app is still not closed") ||
            norm == "still not closed"
        ) {
            return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.NAVIGATE_HOME))
        }

        val currentApp = resolveActiveApplication(activePackage)

        // 1. Form filling
        if (norm in setOf("fill form", "fill the form", "fill my form", "start form fill", "fill my details")) {
            return ParseResult.LocalWorkflow(
                goalEnglish = "Fill supported empty form fields",
                workflows = listOf(WorkflowInput(WorkflowId.FORM_FILL, TargetApplication.CHROME)),
            )
        }

        // 2. Context-aware Search (respects active platform FIRST: Google App, YouTube, Chrome, or in-app AI search)
        extractSearchIntent(originalTranscript, norm, currentApp, activePackage)?.let { search ->
            val query = search.cleanQuery
            if (query.isEmpty()) return@let

            val isGoogleApp = activePackage?.contains("googlequicksearchbox", ignoreCase = true) == true ||
                activePackage?.contains("searchlite", ignoreCase = true) == true
            val isYouTubeApp = currentApp == TargetApplication.YOUTUBE ||
                activePackage == com.azaad.app.adapters.YouTubeAdapter.PACKAGE_NAME
            val isChromeApp = activePackage == ChromeAdapter.PACKAGE_NAME
            val isThirdParty = isOtherThirdPartyApp(activePackage)

            val scope = search.explicitScope

            // Context evaluation: Check active application FIRST
            when {
                // User is inside the Google Search App: STAY IN GOOGLE APP!
                isGoogleApp -> {
                    if (scope == "chrome") {
                        val workflows = listOf(
                            WorkflowInput(WorkflowId.OPEN_APP, TargetApplication.CHROME),
                            WorkflowInput(WorkflowId.CHROME_SEARCH, TargetApplication.CHROME, literalPayload = query),
                        )
                        return ParseResult.LocalWorkflow("Search Chrome for $query", workflows)
                    }
                    if (scope in setOf("youtube", "youtub")) {
                        val workflows = listOf(
                            WorkflowInput(WorkflowId.OPEN_APP, TargetApplication.YOUTUBE),
                            WorkflowInput(WorkflowId.CHROME_SEARCH, TargetApplication.YOUTUBE, literalPayload = query),
                        )
                        return ParseResult.LocalWorkflow("Search YouTube for $query", workflows)
                    }
                    // Default inside Google App: search directly within Google App!
                    return ParseResult.DirectFocusAction(
                        ProtectedCommand(ProtectedCommandType.SEARCH_GOOGLE_APP, exactPayload = query),
                    )
                }

                // User is inside YouTube: STAY IN YOUTUBE!
                isYouTubeApp -> {
                    if (scope == "chrome") {
                        val workflows = listOf(
                            WorkflowInput(WorkflowId.OPEN_APP, TargetApplication.CHROME),
                            WorkflowInput(WorkflowId.CHROME_SEARCH, TargetApplication.CHROME, literalPayload = query),
                        )
                        return ParseResult.LocalWorkflow("Search Chrome for $query", workflows)
                    }
                    if (scope == "google") {
                        return ParseResult.DirectFocusAction(
                            ProtectedCommand(ProtectedCommandType.SEARCH_GOOGLE_APP, exactPayload = query),
                        )
                    }
                    // Default inside YouTube: search in YouTube!
                    val workflows = listOf(
                        WorkflowInput(WorkflowId.CHROME_SEARCH, TargetApplication.YOUTUBE, literalPayload = query),
                    )
                    return ParseResult.LocalWorkflow("Search YouTube for $query", workflows)
                }

                // User is inside Chrome: STAY IN CHROME!
                isChromeApp -> {
                    if (scope in setOf("youtube", "youtub")) {
                        val workflows = listOf(
                            WorkflowInput(WorkflowId.OPEN_APP, TargetApplication.YOUTUBE),
                            WorkflowInput(WorkflowId.CHROME_SEARCH, TargetApplication.YOUTUBE, literalPayload = query),
                        )
                        return ParseResult.LocalWorkflow("Search YouTube for $query", workflows)
                    }
                    if (scope == "google") {
                        return ParseResult.DirectFocusAction(
                            ProtectedCommand(ProtectedCommandType.SEARCH_GOOGLE_APP, exactPayload = query),
                        )
                    }
                    val workflows = listOf(
                        WorkflowInput(WorkflowId.CHROME_SEARCH, TargetApplication.CHROME, literalPayload = query),
                    )
                    return ParseResult.LocalWorkflow("Search Chrome for $query", workflows)
                }

                // User is inside other third-party app (WhatsApp, Spotify, Play Store, Instagram, Settings, Files, etc.):
                isThirdParty -> {
                    if (scope in setOf("youtube", "youtub")) {
                        val workflows = listOf(
                            WorkflowInput(WorkflowId.OPEN_APP, TargetApplication.YOUTUBE),
                            WorkflowInput(WorkflowId.CHROME_SEARCH, TargetApplication.YOUTUBE, literalPayload = query),
                        )
                        return ParseResult.LocalWorkflow("Search YouTube for $query", workflows)
                    }
                    if (scope == "chrome") {
                        val workflows = listOf(
                            WorkflowInput(WorkflowId.OPEN_APP, TargetApplication.CHROME),
                            WorkflowInput(WorkflowId.CHROME_SEARCH, TargetApplication.CHROME, literalPayload = query),
                        )
                        return ParseResult.LocalWorkflow("Search Chrome for $query", workflows)
                    }
                    if (scope == "google") {
                        return ParseResult.DirectFocusAction(
                            ProtectedCommand(ProtectedCommandType.SEARCH_GOOGLE_APP, exactPayload = query),
                        )
                    }
                    // Inside active app: Let AI perform in-app search without kicking user out!
                    return ParseResult.NeedsInterpretation
                }

                // Default (Launcher / Home Screen / Azaad app):
                else -> {
                    if (scope in setOf("youtube", "youtub")) {
                        val workflows = listOf(
                            WorkflowInput(WorkflowId.OPEN_APP, TargetApplication.YOUTUBE),
                            WorkflowInput(WorkflowId.CHROME_SEARCH, TargetApplication.YOUTUBE, literalPayload = query),
                        )
                        return ParseResult.LocalWorkflow("Search YouTube for $query", workflows)
                    }
                    if (scope == "google") {
                        return ParseResult.DirectFocusAction(
                            ProtectedCommand(ProtectedCommandType.SEARCH_GOOGLE_APP, exactPayload = query),
                        )
                    }
                    val workflows = buildList {
                        if (activePackage != ChromeAdapter.PACKAGE_NAME) {
                            add(WorkflowInput(WorkflowId.OPEN_APP, TargetApplication.CHROME))
                        }
                        add(WorkflowInput(WorkflowId.CHROME_SEARCH, TargetApplication.CHROME, literalPayload = query))
                    }
                    return ParseResult.LocalWorkflow("Search Chrome for $query", workflows)
                }
            }
        }

        // Multi-step compound commands with conjunctions are deferred to AI fallback if not simple single rule
        if (looksLikeMultiStepInstruction(norm)) {
            return ParseResult.NeedsInterpretation
        }

        // 2b. Bare "type / enter / write <text>" types directly into the focused input field across all apps
        val inSearchTypeMatch = Regex("""^(?:in|into|inside)\s+(?:the\s+)?(?:search|text|input|search\s*box|search\s*bar|insert\s*box)?\s*(?:type|enter|write)\s+(.+)$""").find(norm)
        if (inSearchTypeMatch != null) {
            val payload = restoreCaseFromOriginal(originalTranscript, inSearchTypeMatch.groupValues[1].trim())
            if (payload.isNotEmpty()) {
                return ParseResult.DirectFocusAction(
                    ProtectedCommand(
                        type = ProtectedCommandType.TYPE_TEXT,
                        exactPayload = payload,
                    ),
                )
            }
        }
        if (!norm.startsWith("type message ")) {
            val bareTypePrefixes = listOf("type ", "enter ", "write ")
            for (prefix in bareTypePrefixes) {
                if (norm.startsWith(prefix)) {
                    val payload = extractOriginalSuffix(originalTranscript, prefix.length)
                    if (payload.isNotEmpty()) {
                        return ParseResult.DirectFocusAction(
                            ProtectedCommand(
                                type = ProtectedCommandType.TYPE_TEXT,
                                exactPayload = payload,
                            ),
                        )
                    }
                }
            }
        }

        // 3. Open Supported Apps (matched before URL & tab/link rules so "go to Chrome" or "switch to Chrome" never becomes a URL or tab click)
        extractOpenApp(norm)?.let { targetApp ->
            return ParseResult.LocalWorkflow(
                goalEnglish = "Open ${targetApp.name.lowercase().replace('_', ' ')}",
                workflows = listOf(WorkflowInput(WorkflowId.OPEN_APP, targetApp)),
            )
        }

        // 3b. Chrome URL navigation
        extractUrlCommand(originalTranscript, norm)?.let { rawTarget ->
            val lower = rawTarget.lowercase()
            if (lower.startsWith("javascript:") || lower.startsWith("file:") || lower.startsWith("content:")) {
                return ParseResult.NeedsClarification("That URL scheme is not permitted.")
            }
            val workflows = buildList {
                if (activePackage != ChromeAdapter.PACKAGE_NAME) {
                    add(WorkflowInput(WorkflowId.OPEN_APP, TargetApplication.CHROME))
                }
                add(
                    WorkflowInput(
                        workflowId = WorkflowId.CHROME_OPEN_URL,
                        application = TargetApplication.CHROME,
                        literalPayload = rawTarget,
                    ),
                )
            }
            return ParseResult.LocalWorkflow("Open $rawTarget in Chrome", workflows)
        }

        // 4. Chrome Tabs
        if (norm in setOf("show tabs", "show my open tabs", "open tabs", "show open tabs", "list tabs")) {
            return ParseResult.LocalWorkflow(
                goalEnglish = "Show Chrome tabs",
                workflows = listOf(WorkflowInput(WorkflowId.CHROME_SHOW_TABS, TargetApplication.CHROME)),
            )
        }
        val isNewTabCommand = norm in setOf(
            "new tab", "create tab", "create a tab", "open tab", "open a tab",
            "create new tab", "open new tab", "open a new tab", "create a new tab", "make a new tab",
        )
        if (isNewTabCommand) {
            return if (activePackage == ChromeAdapter.PACKAGE_NAME || currentApp == TargetApplication.CHROME) {
                ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.CLICK_TARGET, targetName = "New tab"))
            } else {
                ParseResult.LocalWorkflow(
                    goalEnglish = "Open new tab in Chrome",
                    workflows = listOf(
                        WorkflowInput(WorkflowId.OPEN_APP, TargetApplication.CHROME),
                        WorkflowInput(
                            workflowId = WorkflowId.CHROME_OPEN_URL,
                            application = TargetApplication.CHROME,
                            literalPayload = "chrome://newtab",
                        ),
                    ),
                )
            }
        }
        if (activePackage == ChromeAdapter.PACKAGE_NAME || currentApp == TargetApplication.CHROME) {
            when (norm) {
                "new incognito tab", "create incognito tab", "create a incognito tab", "create an incognito tab",
                "open incognito tab", "open a incognito tab", "open an incognito tab", "incognito tab" ->
                    return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.CLICK_TARGET, targetName = "New Incognito tab"))
                "close tab", "close this tab", "close current tab" ->
                    return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.CLICK_TARGET, targetName = "Close tab"))
            }
        }
        extractTabSelection(originalTranscript, norm)?.let { (tabName, ordinal) ->
            return ParseResult.LocalWorkflow(
                goalEnglish = "Switch Chrome tab",
                workflows = listOf(
                    WorkflowInput(
                        workflowId = WorkflowId.CHROME_SELECT_TAB,
                        application = TargetApplication.CHROME,
                        targetName = tabName,
                        ordinal = ordinal,
                    ),
                ),
            )
        }

        // 5. Chrome Links
        if (norm in setOf("show available links", "list links", "show links", "what links are here")) {
            return ParseResult.LocalWorkflow(
                goalEnglish = "Show available Chrome links",
                workflows = listOf(WorkflowInput(WorkflowId.CHROME_FIND_LINK, TargetApplication.CHROME)),
            )
        }
        extractFindLink(originalTranscript, norm)?.let { (linkName, ordinal) ->
            return ParseResult.LocalWorkflow(
                goalEnglish = "Find link $linkName",
                workflows = listOf(
                    WorkflowInput(
                        workflowId = WorkflowId.CHROME_FIND_LINK,
                        application = TargetApplication.CHROME,
                        targetName = linkName,
                        ordinal = ordinal,
                    ),
                ),
            )
        }

        // 6. Scrolling & Back (handles all apps including Chrome with fast direct actions and gesture fallback)
        val isScrollDown = norm in setOf("scroll down", "page down", "scroll forward", "scroll", "swipe down") ||
            norm.startsWith("scroll down ") || norm.startsWith("scroll to ") || norm.startsWith("scroll down to ")
        if (isScrollDown) {
            val rawTarget = when {
                norm.startsWith("scroll down to ") -> originalTranscript.substring("scroll down to ".length).trim()
                norm.startsWith("scroll to ") -> originalTranscript.substring("scroll to ".length).trim()
                norm.startsWith("scroll down ") -> originalTranscript.substring("scroll down ".length).trim()
                else -> null
            }
            val targetName = rawTarget?.let { cleanScrollTarget(it) }
            if (targetName == null) {
                return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.SCROLL_STEP, direction = ScrollDirection.DOWN))
            }
            if (isOtherThirdPartyApp(activePackage)) {
                return ParseResult.NeedsInterpretation
            }
            return ParseResult.LocalWorkflow(
                goalEnglish = "Scroll to $targetName",
                workflows = listOf(
                    WorkflowInput(
                        workflowId = WorkflowId.CHROME_SCROLL,
                        application = currentApp,
                        direction = ScrollDirection.DOWN,
                        targetName = targetName,
                    ),
                ),
            )
        }
        val isScrollUp = norm in setOf("scroll up", "page up", "scroll backward") ||
            norm.startsWith("scroll up to ") || norm.startsWith("scroll up ")
        if (isScrollUp) {
            val rawTarget = when {
                norm.startsWith("scroll up to ") -> originalTranscript.substring("scroll up to ".length).trim()
                norm.startsWith("scroll up ") -> originalTranscript.substring("scroll up ".length).trim()
                else -> null
            }
            val targetName = rawTarget?.let { cleanScrollTarget(it) }
            if (targetName == null) {
                return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.SCROLL_STEP, direction = ScrollDirection.UP))
            }
            if (isOtherThirdPartyApp(activePackage)) {
                return ParseResult.NeedsInterpretation
            }
            return ParseResult.LocalWorkflow(
                goalEnglish = "Scroll up to $targetName",
                workflows = listOf(
                    WorkflowInput(
                        workflowId = WorkflowId.CHROME_SCROLL,
                        application = currentApp,
                        direction = ScrollDirection.UP,
                        targetName = targetName,
                    ),
                ),
            )
        }
        if (norm in setOf("go back", "back", "return to previous page", "previous page")) {
            if (isOtherThirdPartyApp(activePackage)) {
                return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.NAVIGATE_BACK))
            }
            return ParseResult.LocalWorkflow(
                goalEnglish = "Go back",
                workflows = listOf(WorkflowInput(WorkflowId.CHROME_BACK, currentApp)),
            )
        }

        // 8. Android Settings specific commands
        extractSettingsToggle(originalTranscript, norm)?.let { (settingName, desiredState) ->
            return ParseResult.LocalWorkflow(
                goalEnglish = "Toggle $settingName in Settings",
                workflows = listOf(
                    WorkflowInput(
                        workflowId = WorkflowId.SETTINGS_TOGGLE,
                        application = TargetApplication.ANDROID_SETTINGS,
                        targetName = settingName,
                        desiredToggleState = desiredState,
                    ),
                ),
            )
        }
        extractSettingsNavigate(originalTranscript, norm)?.let { section ->
            return ParseResult.LocalWorkflow(
                goalEnglish = "Open $section settings",
                workflows = listOf(
                    WorkflowInput(
                        workflowId = WorkflowId.SETTINGS_NAVIGATE,
                        application = TargetApplication.ANDROID_SETTINGS,
                        targetName = section,
                    ),
                ),
            )
        }

        // 9. WhatsApp specific commands
        if (norm in setOf("send message", "send the message") ||
            (currentApp == TargetApplication.WHATSAPP && norm in setOf("send", "send it", "send this"))
        ) {
            return ParseResult.LocalWorkflow(
                goalEnglish = "Send WhatsApp message",
                workflows = listOf(WorkflowInput(WorkflowId.WHATSAPP_SEND, TargetApplication.WHATSAPP)),
            )
        }
        extractWhatsAppCompose(originalTranscript, norm)?.let { msg ->
            return ParseResult.LocalWorkflow(
                goalEnglish = "Compose WhatsApp message",
                workflows = listOf(
                    WorkflowInput(
                        workflowId = WorkflowId.WHATSAPP_COMPOSE,
                        application = TargetApplication.WHATSAPP,
                        literalPayload = msg,
                    ),
                ),
            )
        }

        // 10. Files by Google specific commands
        extractFilesOpen(originalTranscript, norm)?.let { (targetName, isFile, ordinal) ->
            val wfId = if (isFile) WorkflowId.FILES_OPEN else WorkflowId.FILES_NAVIGATE
            return ParseResult.LocalWorkflow(
                goalEnglish = "Open $targetName in Files",
                workflows = listOf(
                    WorkflowInput(
                        workflowId = wfId,
                        application = TargetApplication.FILES,
                        targetName = targetName,
                        ordinal = ordinal,
                    ),
                ),
            )
        }

        // 11. Generic "click / tap / select / press / create <target>" -> DirectFocusAction, and "open <target>" -> app workflow
        if (norm.startsWith("launch ") || norm.endsWith(" app") || norm.endsWith(" application")) {
            return ParseResult.NeedsInterpretation
        }
        if (activePackage != null && activePackage != "com.azaad.app") {
            extractOpenTarget(originalTranscript, norm)?.let { (target, ordinal) ->
                if (norm.startsWith("click ") || norm.startsWith("tap ") || norm.startsWith("select ") ||
                    norm.startsWith("press ") || norm.startsWith("create ")) {
                    return ParseResult.DirectFocusAction(
                        ProtectedCommand(
                            type = ProtectedCommandType.CLICK_TARGET,
                            targetName = target,
                            ordinal = ordinal,
                        ),
                    )
                }
                // Check if target is an application name first before assuming it's an in-app link or contact
                if (target.lowercase().trim() in setOf("azaad", "azad")) {
                    return ParseResult.DirectFocusAction(ProtectedCommand(ProtectedCommandType.LAUNCH_AZAAD))
                }
                val targetAsApp = when (target.lowercase().trim()) {
                    "youtube", "you tube" -> TargetApplication.YOUTUBE
                    "whatsapp" -> TargetApplication.WHATSAPP
                    "chrome", "google chrome", "browser" -> TargetApplication.CHROME
                    "settings", "android settings" -> TargetApplication.ANDROID_SETTINGS
                    "files", "files by google" -> TargetApplication.FILES
                    else -> null
                }
                if (targetAsApp != null) {
                    return ParseResult.LocalWorkflow(
                        goalEnglish = "Open ${targetAsApp.name.lowercase().replace('_', ' ')}",
                        workflows = listOf(WorkflowInput(WorkflowId.OPEN_APP, targetAsApp)),
                    )
                }

                if (isOtherThirdPartyApp(activePackage) || currentApp == TargetApplication.YOUTUBE) {
                    return ParseResult.DirectFocusAction(
                        ProtectedCommand(
                            type = ProtectedCommandType.CLICK_TARGET,
                            targetName = target,
                            ordinal = ordinal,
                        ),
                    )
                }

                val workflow = when (currentApp) {
                    TargetApplication.CHROME -> WorkflowInput(
                        WorkflowId.CHROME_OPEN_LINK,
                        TargetApplication.CHROME,
                        targetName = target,
                        ordinal = ordinal,
                    )
                    TargetApplication.ANDROID_SETTINGS -> WorkflowInput(
                        WorkflowId.SETTINGS_NAVIGATE,
                        TargetApplication.ANDROID_SETTINGS,
                        targetName = target,
                        ordinal = ordinal,
                    )
                    TargetApplication.FILES -> WorkflowInput(
                        WorkflowId.FILES_NAVIGATE,
                        TargetApplication.FILES,
                        targetName = target,
                        ordinal = ordinal,
                    )
                    TargetApplication.WHATSAPP -> WorkflowInput(
                        WorkflowId.WHATSAPP_OPEN_CONTACT,
                        TargetApplication.WHATSAPP,
                        targetName = target,
                        ordinal = ordinal,
                    )
                    TargetApplication.YOUTUBE -> WorkflowInput(
                        WorkflowId.CHROME_OPEN_LINK,
                        TargetApplication.YOUTUBE,
                        targetName = target,
                        ordinal = ordinal,
                    )
                }
                return ParseResult.LocalWorkflow("Open $target", listOf(workflow))
            }
        }

        return ParseResult.NeedsInterpretation
    }

    fun normalizeForMatching(text: String): String {
        var cleaned = text
            .lowercase()
            .trim()
            .replace(Regex("[,;:!?]+"), " ")
            .replace(Regex("[.]+(?=\\s|$)"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        val leadIns = listOf(
            "okay now ", "ok now ", "okay ", "ok ", "alright now ", "alright ",
            "please ", "can you ", "could you ", "now ",
        )
        for (lead in leadIns) {
            if (cleaned.startsWith(lead) && cleaned.length > lead.length + 2) {
                cleaned = cleaned.substring(lead.length).trim()
                break
            }
        }
        return cleaned
    }

    private fun resolveActiveApplication(activePackage: String?): TargetApplication = when {
        activePackage == FilesAdapter.PACKAGE_NAME -> TargetApplication.FILES
        activePackage == WhatsAppAdapter.PACKAGE_NAME || activePackage == "com.whatsapp.w4b" -> TargetApplication.WHATSAPP
        activePackage == com.azaad.app.adapters.YouTubeAdapter.PACKAGE_NAME -> TargetApplication.YOUTUBE
        activePackage != null && activePackage.contains("settings", ignoreCase = true) -> TargetApplication.ANDROID_SETTINGS
        else -> TargetApplication.CHROME
    }

    private fun isOtherThirdPartyApp(activePackage: String?): Boolean {
        if (activePackage.isNullOrBlank()) return false
        if (activePackage == "com.azaad.app") return false
        if (activePackage.contains("launcher", ignoreCase = true)) return false
        return activePackage != ChromeAdapter.PACKAGE_NAME &&
            activePackage != FilesAdapter.PACKAGE_NAME &&
            activePackage != WhatsAppAdapter.PACKAGE_NAME &&
            activePackage != "com.whatsapp.w4b" &&
            activePackage != com.azaad.app.adapters.YouTubeAdapter.PACKAGE_NAME &&
            !activePackage.contains("settings", ignoreCase = true)
    }

    private fun isUnsupportedContentRequest(norm: String): Boolean {
        return norm.contains("what does this article say") ||
            norm.contains("what does the article say") ||
            norm.contains("read this webpage") ||
            norm.contains("read the webpage") ||
            norm.contains("read this page") ||
            norm.contains("read this document") ||
            norm.contains("summarise this pdf") ||
            norm.contains("summarize this pdf") ||
            norm.contains("summarize this") ||
            norm.contains("summarise this") ||
            norm.contains("what is the message in the conversation") ||
            norm.contains("read my messages") ||
            norm.contains("read the messages")
    }

    private fun isStatusQuestion(norm: String): Boolean {
        return norm.contains("what is azaad doing") ||
            norm.contains("what are you doing") ||
            norm.contains("what's left") ||
            norm.contains("what is left") ||
            norm.contains("did you open") ||
            norm.contains("did it work") ||
            norm.contains("is the task complete") ||
            norm.contains("is it done")
    }

    private fun isHelpRequest(norm: String): Boolean {
        if (norm == "help" || norm.startsWith("how do i ") || norm.startsWith("how does ")) return true
        if (norm.startsWith("why ") && (norm.contains("password") || norm.contains("inaccessible") || norm.contains("button"))) {
            return true
        }
        return HelpCatalogue.findAnswer(norm) != null &&
            (norm.startsWith("what ") || norm.startsWith("which ") || norm.startsWith("how ") || norm.startsWith("why "))
    }

    private fun looksLikeMultiStepInstruction(norm: String): Boolean {
        return norm.contains(" and then ") ||
            norm.contains(", then ") ||
            norm.contains(" then ") ||
            (norm.contains(" and ") && (norm.contains("open ") || norm.contains("switch ") || norm.contains("search ")))
    }

    private fun extractSearchQuery(
        original: String,
        norm: String,
        currentApp: TargetApplication,
        activePackage: String?,
    ): String? {
        val prefixes = listOf(
            "open youtube and search for ",
            "open youtube and search ",
            "open you tube and search for ",
            "open you tube and search ",
            "open chrome and search for ",
            "open chrome and search ",
            "open google and search for ",
            "open google and search ",
            "search on youtube for ",
            "search in youtube for ",
            "search youtube for ",
            "search on youtube ",
            "search in youtube ",
            "search youtube ",
            "search on google for ",
            "search in chrome for ",
            "search on chrome for ",
            "search google for ",
            "search chrome for ",
            "search the web for ",
            "search for ",
            "search on google ",
            "search in chrome ",
            "search on chrome ",
            "search google ",
            "search chrome ",
            "type in the search bar ",
            "type into the search bar ",
            "type in search bar ",
            "type into search bar ",
            "type in the address bar ",
            "type into the address bar ",
            "type in address bar ",
            "type into address bar ",
            "enter in the search bar ",
            "enter in search bar ",
            "look up ",
            "find information about ",
            "google ",
            "search ",
        )
        for (prefix in prefixes) {
            if (norm.startsWith(prefix)) {
                return extractOriginalSuffix(original, prefix.length).takeIf { it.isNotEmpty() }
            }
        }

        val compoundSearchMatch = Regex("""^(?:open|launch|go to|switch to) (?:youtube|you tube|chrome|google) (?:and|then) search (?:for )?(.+)$""").find(norm)
        if (compoundSearchMatch != null) {
            return restoreCaseFromOriginal(original, compoundSearchMatch.groupValues[1].trim()).takeIf { it.isNotEmpty() }
        }

        val trailingSearchMatch = Regex("""^search (.+?) (?:on|in) (?:youtube|you tube|chrome|google)$""").find(norm)
        if (trailingSearchMatch != null) {
            return restoreCaseFromOriginal(original, trailingSearchMatch.groupValues[1].trim()).takeIf { it.isNotEmpty() }
        }

        val explicitBarMatch = Regex(
            """^(?:type|enter|write) (.+?) (?:in|into|on) (?:the )?(?:chrome )?(?:search bar|address bar|search box|url bar|chrome)$""",
        ).find(norm)
        if (explicitBarMatch != null) {
            return restoreCaseFromOriginal(original, explicitBarMatch.groupValues[1].trim())
                .takeIf { it.isNotEmpty() }
        }

        if (activePackage == ChromeAdapter.PACKAGE_NAME &&
            currentApp == TargetApplication.CHROME &&
            !norm.startsWith("type message ")
        ) {
            val bareTypePrefixes = listOf("type ", "enter ", "write ")
            for (prefix in bareTypePrefixes) {
                if (norm.startsWith(prefix)) {
                    return extractOriginalSuffix(original, prefix.length).takeIf { it.isNotEmpty() }
                }
            }
        }
        return null
    }

    data class ParsedSearch(
        val cleanQuery: String,
        val explicitScope: String? = null,
    )

    private fun extractSearchIntent(
        original: String,
        norm: String,
        currentApp: TargetApplication,
        activePackage: String?,
    ): ParsedSearch? {
        val rawQuery = extractSearchQuery(original, norm, currentApp, activePackage) ?: return null

        // Strip trailing app scope like "within google", "in google", "on google", "within youtube", "in chrome", etc.
        val trailingScopeRegex = Regex(
            """\s+(?:within|in|on|inside)\s+(?:the\s+)?(google|chrome|youtube|you\s*tube|whatsapp|files|settings)$""",
            RegexOption.IGNORE_CASE,
        )
        val match = trailingScopeRegex.find(rawQuery)
        val (cleaned, scope) = if (match != null) {
            val sc = match.groupValues[1].lowercase().replace(Regex("\\s+"), "")
            val text = rawQuery.substring(0, match.range.first).trim()
            text to sc
        } else {
            rawQuery.trim() to null
        }

        val prefixScope = when {
            Regex("""^(?:open|launch|go to|switch to) you\s?tube (?:and|then) search\b""").containsMatchIn(norm) ||
                norm.startsWith("search on youtube") || norm.startsWith("search in youtube") || norm.startsWith("search youtube") -> "youtube"
            Regex("""^(?:open|launch|go to|switch to) chrome (?:and|then) search\b""").containsMatchIn(norm) ||
                norm.startsWith("search on chrome") || norm.startsWith("search in chrome") || norm.startsWith("search chrome") -> "chrome"
            Regex("""^(?:open|launch|go to|switch to) google (?:and|then) search\b""").containsMatchIn(norm) ||
                norm.startsWith("search on google") || norm.startsWith("search in google") || norm.startsWith("search google") -> "google"
            else -> null
        }

        return ParsedSearch(
            cleanQuery = cleaned,
            explicitScope = scope ?: prefixScope,
        )
    }

    private fun extractUrlCommand(original: String, norm: String): String? {
        val prefixes = listOf("go to ", "navigate to ", "open website ")
        for (prefix in prefixes) {
            if (norm.startsWith(prefix)) {
                return extractOriginalSuffix(original, prefix.length).takeIf { it.isNotEmpty() }
            }
        }
        if (norm.startsWith("open ")) {
            val candidate = extractOriginalSuffix(original, "open ".length)
            if (candidate.contains(".") && !candidate.contains(" ")) {
                return candidate
            }
        }
        return null
    }

    private fun extractTabSelection(original: String, norm: String): Pair<String?, Int?>? {
        val ordinalOnly = Regex("""^(?:open|switch to) (?:the )?(first|second|third|fourth|fifth|\d+(?:st|nd|rd|th)?) tab$""")
        ordinalOnly.find(norm)?.let { match ->
            return null to parseOrdinalWord(match.groupValues[1])
        }

        val namedTab = Regex("""^(?:open|switch to) (?:the )?(.+?) tab$""")
        namedTab.find(norm)?.let { match ->
            val rawName = match.groupValues[1].trim()
            if (rawName.lowercase() in setOf("new", "a new", "another", "incognito", "a incognito", "an incognito", "new incognito", "current", "this", "my")) {
                return null
            }
            val cleanOrig = restoreCaseFromOriginal(original, rawName)
            return cleanOrig to null
        }

        if (norm.startsWith("switch to ")) {
            val rawName = extractOriginalSuffix(original, "switch to ".length)
            return rawName to null
        }
        return null
    }

    private fun extractFindLink(original: String, norm: String): Pair<String, Int?>? {
        val regex = Regex("""^find (?:the )?(?:(first|second|third|fourth|fifth) )?(.+?) link$""")
        val match = regex.find(norm) ?: return null
        val ord = match.groupValues[1].takeIf { it.isNotBlank() }?.let(::parseOrdinalWord)
        val name = restoreCaseFromOriginal(original, match.groupValues[2].trim())
        return name to ord
    }

    private fun extractOpenApp(norm: String): TargetApplication? {
        val regex = Regex(
            """^(?:open|launch|start|switch to|go to) (?:the )?(chrome|google chrome|browser|settings|android settings|files|files by google|whatsapp|youtube|you tube)(?: app| application)?$""",
        )
        val appToken = regex.find(norm)?.groupValues?.get(1) ?: return null
        return when (appToken) {
            "chrome", "google chrome", "browser" -> TargetApplication.CHROME
            "settings", "android settings" -> TargetApplication.ANDROID_SETTINGS
            "files", "files by google" -> TargetApplication.FILES
            "whatsapp" -> TargetApplication.WHATSAPP
            "youtube", "you tube" -> TargetApplication.YOUTUBE
            else -> null
        }
    }

    private fun extractSettingsToggle(original: String, norm: String): Pair<String, Boolean?>? {
        val turnOff = Regex("""^(?:turn|switch) (.+?) off$""").find(norm)
            ?: Regex("""^(?:turn off|disable) (.+)$""").find(norm)
        if (turnOff != null) {
            return restoreCaseFromOriginal(original, turnOff.groupValues[1].trim()) to false
        }
        val turnOn = Regex("""^(?:turn|switch) (.+?) on$""").find(norm)
            ?: Regex("""^(?:turn on|enable) (.+)$""").find(norm)
        if (turnOn != null) {
            return restoreCaseFromOriginal(original, turnOn.groupValues[1].trim()) to true
        }
        val toggle = Regex("""^toggle (.+)$""").find(norm)
        if (toggle != null) {
            return restoreCaseFromOriginal(original, toggle.groupValues[1].trim()) to null
        }
        return null
    }

    private fun extractSettingsNavigate(original: String, norm: String): String? {
        val match = Regex("""^open (.+?) settings$""").find(norm) ?: return null
        return restoreCaseFromOriginal(original, match.groupValues[1].trim())
    }

    private fun extractWhatsAppCompose(original: String, norm: String): String? {
        val prefixes = listOf("compose a message saying ", "compose message ", "send a message saying ", "type message ")
        for (prefix in prefixes) {
            if (norm.startsWith(prefix)) {
                return extractOriginalSuffix(original, prefix.length).takeIf { it.isNotEmpty() }
            }
        }
        return null
    }

    private fun extractFilesOpen(original: String, norm: String): Triple<String, Boolean, Int?>? {
        val fileNamed = Regex("""^open (?:the )?file (?:named )?(.+)$""").find(norm)
        if (fileNamed != null) {
            return Triple(restoreCaseFromOriginal(original, fileNamed.groupValues[1].trim()), true, null)
        }
        val folder = Regex("""^open (?:the )?(.+?) folder$""").find(norm)
        if (folder != null) {
            return Triple(restoreCaseFromOriginal(original, folder.groupValues[1].trim()), false, null)
        }
        if (norm in setOf("open downloads", "open documents", "open images", "open videos", "open audio")) {
            val target = restoreCaseFromOriginal(original, norm.removePrefix("open "))
            return Triple(target, false, null)
        }
        return null
    }

    private fun extractOpenTarget(original: String, norm: String): Pair<String, Int?>? {
        // e.g. "open chat with Rahul", "open conversation with Mom", "click on chat with John"
        val chatWith = Regex("""^(?:open|click|tap|select|press|create) (?:on |at )?(?:a |the )?(?:chat|conversation|message) (?:with|to|from) (.+)$""").find(norm)
        if (chatWith != null) {
            val target = cleanTargetName(restoreCaseFromOriginal(original, chatWith.groupValues[1].trim()))
            return target to null
        }

        // Support "open the video on the top", "click top video", "play video at the top"
        val topPattern = Regex("""^(?:open|click|tap|select|press|play) (?:on |at )?(?:the )?(?:first |top )?(.+?) (?:on |at )?(?:the )?top$""").find(norm)
        if (topPattern != null) {
            val raw = topPattern.groupValues[1].trim()
            val target = cleanTargetName(restoreCaseFromOriginal(original, raw))
            return target to 1
        }
        val topTargetPattern = Regex("""^(?:open|click|tap|select|press|play) (?:on |at )?(?:the )?top (.+)$""").find(norm)
        if (topTargetPattern != null) {
            val raw = topTargetPattern.groupValues[1].trim()
            val target = cleanTargetName(restoreCaseFromOriginal(original, raw))
            return target to 1
        }

        val patterns = listOf(
            Regex("""^(?:open|click|tap|select|press|create|play) (?:on |at )?(?:the )?(first|second|third|fourth|fifth) (.+?)(?: link| button| option)?(?:\s+again)?$"""),
            Regex("""^(?:open|click|tap|select|press|create|play) (?:on |at )?(?:the )?(.+?)(?:'s)?(?: link| button| option| chat| conversation)?(?:\s+again)?$"""),
        )
        patterns[0].find(norm)?.let { m ->
            val ord = parseOrdinalWord(m.groupValues[1])
            val target = cleanTargetName(restoreCaseFromOriginal(original, m.groupValues[2].trim()))
            return target to ord
        }
        patterns[1].find(norm)?.let { m ->
            val target = cleanTargetName(restoreCaseFromOriginal(original, m.groupValues[1].trim()))
            return target to null
        }
        return null
    }

    private fun cleanTargetName(raw: String): String {
        var t = raw.trim().replace(Regex("""[.?!,;:]+$"""), "").trim()
        val trailingContext = listOf(
            " in this minimized video", " in minimized video", " in this video", " in video",
            " on this screen", " on screen", " on this page", " on page",
            " on the screen", " on the page",
        )
        for (ctx in trailingContext) {
            if (t.endsWith(ctx, ignoreCase = true)) {
                t = t.substring(0, t.length - ctx.length).trim()
            }
        }
        val trailingControls = listOf(" button", " icon", " option", " link", " control")
        for (ctrl in trailingControls) {
            if (t.endsWith(ctrl, ignoreCase = true) && t.length > ctrl.length) {
                t = t.substring(0, t.length - ctrl.length).trim()
            }
        }
        if (t.startsWith("the ", ignoreCase = true) && t.length > 4) {
            t = t.substring(4).trim()
        }
        return t
    }

    private fun parseOrdinalWord(token: String): Int? = when (token.lowercase()) {
        "first", "1st", "1" -> 1
        "second", "2nd", "2" -> 2
        "third", "3rd", "3" -> 3
        "fourth", "4th", "4" -> 4
        "fifth", "5th", "5" -> 5
        else -> null
    }

    private fun extractOriginalSuffix(original: String, normalizedPrefixLength: Int): String {
        val trimmed = original.trim().replace(Regex("[.?!,;:]+$"), "").trim()
        val collapsed = trimmed.replace(Regex("\\s+"), " ")
        return if (collapsed.length > normalizedPrefixLength) {
            collapsed.substring(normalizedPrefixLength).trim()
        } else {
            ""
        }
    }

    private fun restoreCaseFromOriginal(original: String, loweredFragment: String): String {
        val cleanOrig = original.trim().replace(Regex("[.?!,;:]+$"), "").trim()
        val cleanFragment = loweredFragment.trim().replace(Regex("[.?!,;:]+$"), "")
        val idx = cleanOrig.lowercase().indexOf(cleanFragment.lowercase())
        return if (idx >= 0) {
            cleanOrig.substring(idx, idx + cleanFragment.length).trim()
        } else {
            cleanFragment
        }
    }

    private fun cleanScrollTarget(raw: String): String? {
        val trimmed = raw.trim().replace(Regex("[.?!,;:]+$"), "").trim()
        val lower = trimmed.lowercase()
        val fillerPatterns = listOf(
            Regex("""^(?:on|in|to)?\s*(?:the\s+)?(?:this\s+)?(?:screen|page|window)(?:\s+page|\s+screen)?$"""),
            Regex("""^(?:a\s+)?(?:bit|little|more|further)$"""),
            Regex("""^(?:in\s+this|on\s+this|here|this|please|down|up|it)$"""),
        )
        if (fillerPatterns.any { it.matches(lower) } || lower.isEmpty()) return null
        return trimmed
    }
}
