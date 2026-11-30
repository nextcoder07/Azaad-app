package com.azaad.app.core

import com.azaad.app.ai.ScrollDirection

enum class ProtectedCommandType {
    TYPE_TEXT,
    CLICK_TARGET,
    CLICK_FOCUSED,
    CLICK_LOGICAL_TARGET,
    FOCUS_TARGET,
    NEXT_FIELD,
    PREVIOUS_FIELD,
    CLEAR_FIELD,
    SELECT_ALL,
    SCROLL_STEP,
    KEEP_SCROLLING,
    STOP_SCROLL,
    NAVIGATE_BACK,
    NAVIGATE_HOME,
    LAUNCH_AZAAD,
    SEARCH_GOOGLE_APP,
    SESSION_CONTROL,
    REJECTED,
}

data class ProtectedCommand(
    val type: ProtectedCommandType,
    val exactPayload: String? = null,
    val targetName: String? = null,
    val ordinal: Int? = null,
    val direction: ScrollDirection? = null,
    val sessionControl: SessionControlAction? = null,
    val rejectReason: String? = null,
)

/**
 * Strictly prefix-anchored local command parser for PROTECTED_INTERACTION
 * and UNKNOWN_RESTRICTED modes (AI disabled).
 *
 * Guarantees:
 * - Commands match at the start of the utterance on token boundaries only.
 * - Rejects negated instructions and compound multi-step sentences rather than partially executing.
 * - Preserves exact characters/punctuation/case for TYPE_TEXT payloads.
 */
class ProtectedCommandParser {

    private val negationPrefixRegex = Regex("""^(?:don'?t|do not|never|stop trying to|please don'?t)\b""")

    fun parse(originalTranscript: String): ProtectedCommand {
        val trimmed = originalTranscript.trim()
        if (trimmed.isEmpty()) {
            return ProtectedCommand(
                type = ProtectedCommandType.REJECTED,
                rejectReason = "Command not supported on this protected screen.",
            )
        }

        val norm = normalizeStart(trimmed)
        if (negationPrefixRegex.containsMatchIn(norm)) {
            return ProtectedCommand(
                type = ProtectedCommandType.REJECTED,
                rejectReason = "Negated instructions are not supported on protected screens.",
            )
        }

        // Session / task controls first
        when (norm) {
            "stop listening", "end session", "stop session", "stop azaad" ->
                return ProtectedCommand(ProtectedCommandType.SESSION_CONTROL, sessionControl = SessionControlAction.END_SESSION)
            "pause listening", "pause session", "pause" ->
                return ProtectedCommand(ProtectedCommandType.SESSION_CONTROL, sessionControl = SessionControlAction.PAUSE_SESSION)
            "resume listening", "resume session", "resume" ->
                return ProtectedCommand(ProtectedCommandType.SESSION_CONTROL, sessionControl = SessionControlAction.RESUME_SESSION)
            "cancel", "cancel task", "stop task" ->
                return ProtectedCommand(ProtectedCommandType.SESSION_CONTROL, sessionControl = SessionControlAction.CANCEL_TASK)
        }

        // Stop continuous scroll
        if (norm in setOf("stop scroll", "stop scrolling", "stop")) {
            return ProtectedCommand(ProtectedCommandType.STOP_SCROLL)
        }

        // Exact text entry into currently focused editable node
        extractExactTypePayload(trimmed, norm)?.let { payload ->
            val digitConverted = convertSpokenDigits(payload)
            return ProtectedCommand(ProtectedCommandType.TYPE_TEXT, exactPayload = digitConverted ?: payload)
        }

        // Bare numeric or spoken digit input (e.g. PIN / OTP entry without saying "type")
        convertSpokenDigits(norm)?.let { digits ->
            return ProtectedCommand(ProtectedCommandType.TYPE_TEXT, exactPayload = digits)
        }

        // Focus traversal
        if (norm in setOf("next field", "move to next field", "next box", "next input")) {
            return ProtectedCommand(ProtectedCommandType.NEXT_FIELD)
        }
        if (norm in setOf("previous field", "move to previous field", "prev field", "previous box")) {
            return ProtectedCommand(ProtectedCommandType.PREVIOUS_FIELD)
        }
        if (norm in setOf("clear field", "clear text", "clear input")) {
            return ProtectedCommand(ProtectedCommandType.CLEAR_FIELD)
        }
        if (norm in setOf("select all", "select all text")) {
            return ProtectedCommand(ProtectedCommandType.SELECT_ALL)
        }

        // Scroll controls (prefix-anchored)
        if (norm in setOf("keep scrolling", "keep scrolling down", "continue scrolling", "scroll continuously")) {
            return ProtectedCommand(ProtectedCommandType.KEEP_SCROLLING, direction = ScrollDirection.DOWN)
        }
        if (norm in setOf("keep scrolling up", "continue scrolling up")) {
            return ProtectedCommand(ProtectedCommandType.KEEP_SCROLLING, direction = ScrollDirection.UP)
        }
        if (norm in setOf("scroll little", "scroll a little", "scroll down", "scroll little down", "scroll down a little", "page down")) {
            return ProtectedCommand(ProtectedCommandType.SCROLL_STEP, direction = ScrollDirection.DOWN)
        }
        if (norm in setOf("scroll up", "scroll little up", "scroll up a little", "page up")) {
            return ProtectedCommand(ProtectedCommandType.SCROLL_STEP, direction = ScrollDirection.UP)
        }

        // Back & Home navigation
        if (norm in setOf("go back", "back")) {
            return ProtectedCommand(ProtectedCommandType.NAVIGATE_BACK)
        }
        if (norm in setOf("open azaad", "open azad", "launch azaad", "launch azad", "show azaad", "open azaad app", "open azad app", "open the app", "open assistant", "bring back azaad")) {
            return ProtectedCommand(ProtectedCommandType.LAUNCH_AZAAD)
        }
        val closeAppRegex = Regex("""^(?:close|exit|quit|leave|dismiss|minimize|minimise)\s+(?:the\s+)?(?:whole\s+)?(?:current\s+)?(app|application|window|youtube|you\s*tube|chrome|google\s+chrome|whatsapp|whats\s*app|settings|files|azaad|azad)(?:\s+app|\s+application)?$""")
        if (closeAppRegex.matches(norm)) {
            return ProtectedCommand(ProtectedCommandType.NAVIGATE_HOME)
        }
        if (norm in setOf(
            "go home", "show home", "show home screen", "home screen", "go to home screen",
            "close app", "close the app", "close this app", "exit app", "exit the app", "exit this app",
            "quit app", "quit the app", "close window", "close the window", "close current app",
            "close it", "close this", "exit", "exit now",
        )) {
            return ProtectedCommand(ProtectedCommandType.NAVIGATE_HOME)
        }

        // Reject compound instructions outside TYPE_TEXT so partial matches aren't swallowed
        if (containsCompoundSeparator(norm)) {
            return ProtectedCommand(
                type = ProtectedCommandType.REJECTED,
                rejectReason = "Use one simple command at a time on protected screens.",
            )
        }

        // Click / Tap / Focus
        if (norm in setOf("click it", "click that", "tap it", "tap that")) {
            return ProtectedCommand(ProtectedCommandType.CLICK_LOGICAL_TARGET)
        }
        if (norm in setOf("click", "tap", "press")) {
            return ProtectedCommand(ProtectedCommandType.CLICK_FOCUSED)
        }
        extractFocusTarget(trimmed, norm)?.let { target ->
            return ProtectedCommand(ProtectedCommandType.FOCUS_TARGET, targetName = target)
        }
        extractClickTarget(trimmed, norm)?.let { (target, ordinal) ->
            return ProtectedCommand(ProtectedCommandType.CLICK_TARGET, targetName = target, ordinal = ordinal)
        }

        return ProtectedCommand(
            type = ProtectedCommandType.REJECTED,
            rejectReason = "Command not supported on this protected screen.",
        )
    }

    private fun extractExactTypePayload(original: String, norm: String): String? {
        val collapsed = original.trim().replace(Regex("\\s+"), " ")
        val prefixes = listOf("type:", "type ", "enter:", "enter ")
        for (prefix in prefixes) {
            if (norm.startsWith(prefix) || collapsed.lowercase().startsWith(prefix)) {
                val raw = collapsed.substring(prefix.length).trim()
                if (raw.isNotEmpty()) {
                    return raw
                }
            }
        }
        return null
    }

    private fun extractFocusTarget(original: String, norm: String): String? {
        val m = Regex("""^focus (?:on )?(?:the )?(.+?)(?: field| box| input)?$""").find(norm) ?: return null
        val fragment = m.groupValues[1].trim()
        if (fragment.isEmpty()) return null
        return restoreCase(original, fragment)
    }

    private fun extractClickTarget(original: String, norm: String): Pair<String, Int?>? {
        val ordinalMatch = Regex("""^(?:click|tap|press) (?:the )?(first|second|third|fourth|fifth) (.+?)(?: button| link| option)?$""").find(norm)
        if (ordinalMatch != null) {
            val ord = when (ordinalMatch.groupValues[1]) {
                "first" -> 1
                "second" -> 2
                "third" -> 3
                "fourth" -> 4
                "fifth" -> 5
                else -> null
            }
            return restoreCase(original, ordinalMatch.groupValues[2].trim()) to ord
        }
        val simple = Regex("""^(?:click|tap|press) (?:the )?(.+?)(?: button| link| option)?$""").find(norm) ?: return null
        val target = restoreCase(original, simple.groupValues[1].trim())
        return target.takeIf { it.isNotEmpty() }?.let { it to null }
    }

    private fun convertSpokenDigits(input: String): String? {
        val digitWordMap = mapOf(
            "zero" to "0", "oh" to "0", "one" to "1", "two" to "2", "to" to "2", "too" to "2",
            "three" to "3", "four" to "4", "for" to "4", "five" to "5",
            "six" to "6", "seven" to "7", "eight" to "8", "ate" to "8", "nine" to "9",
        )
        val clean = input.lowercase().replace(Regex("[^a-z0-9\\s]"), " ")
        val tokens = clean.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null

        val isAllDigitsOrWords = tokens.all { token ->
            token in digitWordMap || token.all { it.isDigit() }
        }
        if (!isAllDigitsOrWords) return null

        val sb = StringBuilder()
        for (token in tokens) {
            val mapped = digitWordMap[token]
            if (mapped != null) {
                sb.append(mapped)
            } else {
                sb.append(token)
            }
        }
        return sb.toString().takeIf { it.isNotEmpty() }
    }

    private fun containsCompoundSeparator(norm: String): Boolean {
        return norm.contains(" and then ") || norm.contains(" then ") || norm.contains(", then ")
    }

    private fun normalizeStart(raw: String): String {
        return raw.lowercase()
            .trim()
            .replace(Regex("[.?!,;]+$"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun restoreCase(original: String, fragment: String): String {
        val idx = original.lowercase().indexOf(fragment.lowercase())
        return if (idx >= 0) original.substring(idx, idx + fragment.length).trim() else fragment
    }
}
