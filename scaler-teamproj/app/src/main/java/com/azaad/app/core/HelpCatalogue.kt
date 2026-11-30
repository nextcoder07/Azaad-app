package com.azaad.app.core

/**
 * Local offline help catalogue. Questions matched here never invoke the AI interpreter.
 */
object HelpCatalogue {
    data class HelpTopic(
        val id: String,
        val title: String,
        val keywords: List<String>,
        val answer: String,
    )

    val topics: List<HelpTopic> = listOf(
        HelpTopic(
            id = "what_azaad_does",
            title = "What Azaad does",
            keywords = listOf("what does azaad do", "what can you do", "help", "capabilities"),
            answer = "Azaad is a voice-operated accessibility assistant. You can open Chrome, search, switch tabs, open accessible links, scroll, fill supported empty form fields, and navigate Android Settings, Files by Google, or limited WhatsApp actions.",
        ),
        HelpTopic(
            id = "start_session",
            title = "Starting a session",
            keywords = listOf("start session", "how do i start", "begin listening"),
            answer = "Press Start Voice Session on the Home screen after enabling Microphone permission and Accessibility Service.",
        ),
        HelpTopic(
            id = "end_session",
            title = "Ending a session",
            keywords = listOf("end session", "stop listening", "turn off microphone"),
            answer = "Say stop listening, or tap End Session in the notification or active session screen.",
        ),
        HelpTopic(
            id = "pause_resume",
            title = "Pausing and resuming",
            keywords = listOf("pause", "resume", "pause listening", "resume listening"),
            answer = "Say pause listening or tap Pause to release the microphone while keeping your current task in memory. Tap Resume to continue.",
        ),
        HelpTopic(
            id = "chrome_search",
            title = "Chrome search",
            keywords = listOf("search chrome", "how do i search", "search google"),
            answer = "Say Search for followed by your exact search words, or say Go to followed by a website address.",
        ),
        HelpTopic(
            id = "chrome_tabs",
            title = "Chrome tabs",
            keywords = listOf("switch tabs", "open tabs", "show tabs", "tab switcher"),
            answer = "Say Show tabs to list exposed tab titles, or say Open the GitHub tab or Open the second tab.",
        ),
        HelpTopic(
            id = "chrome_links",
            title = "Chrome links",
            keywords = listOf("open links", "find link", "click link"),
            answer = "Say Show available links to hear up to ten accessible links, or say Open Documentation to click a uniquely named link.",
        ),
        HelpTopic(
            id = "scrolling",
            title = "Scrolling",
            keywords = listOf("scroll", "scroll down", "scroll up"),
            answer = "Say Scroll down or Scroll up to scroll the active accessible container without coordinate swipes.",
        ),
        HelpTopic(
            id = "form_fill",
            title = "How form filling works",
            keywords = listOf("form fill", "fill form", "form filling"),
            answer = "Say Fill form. Azaad inspects eligible empty fields one by one, asks for your spoken English value, displays it for confirmation, and stops before submission.",
        ),
        HelpTopic(
            id = "passwords_skipped",
            title = "Why passwords are skipped",
            keywords = listOf("password", "otp", "pin", "payment", "why passwords"),
            answer = "For your security, Azaad never reads or enters passwords, OTPs, PINs, captchas, or payment details. You enter those manually.",
        ),
        HelpTopic(
            id = "supported_apps",
            title = "Supported applications",
            keywords = listOf("supported apps", "which apps", "applications supported"),
            answer = "Azaad supports Google Chrome as primary, plus Android Settings, Files by Google, and limited WhatsApp actions.",
        ),
        HelpTopic(
            id = "unsupported_content",
            title = "Unsupported screen content",
            keywords = listOf("read webpage", "read article", "summarise", "summarize", "read message", "read document", "ocr", "screenshot"),
            answer = "I can operate accessible controls, but I don't read general screen content, articles, documents, or messages in this version.",
        ),
        HelpTopic(
            id = "inaccessible_button",
            title = "Inaccessible controls",
            keywords = listOf("inaccessible", "cannot operate", "custom ui", "button not found"),
            answer = "Azaad uses system accessibility information only and never uses screenshots or OCR. If an app or website hides a control from accessibility, Azaad reports that it cannot operate it.",
        ),
        HelpTopic(
            id = "microphone",
            title = "How the microphone works",
            keywords = listOf("microphone", "listening", "always listening", "echo"),
            answer = "The microphone stays off until you start a session, discards audio while Azaad is speaking, and turns off completely when paused or ended.",
        ),
        HelpTopic(
            id = "confirmations",
            title = "Confirmation rules",
            keywords = listOf("confirm", "confirmation", "send message", "toggle"),
            answer = "Azaad always asks for explicit confirmation before sending WhatsApp messages, changing Settings toggles, or entering dictated form values.",
        ),
        HelpTopic(
            id = "error_recovery",
            title = "Error recovery",
            keywords = listOf("error", "stuck", "failed", "retry", "accessibility setup", "enable accessibility"),
            answer = "If a control is not found or a step fails, Azaad stops dependent steps and tells you what happened. You can enable Azaad in Android Accessibility Settings from the Setup screen.",
        ),
    )

    fun findAnswer(normalizedQuery: String): String? {
        for (topic in topics) {
            if (topic.keywords.any { normalizedQuery.contains(it) }) {
                return topic.answer
            }
        }
        return null
    }
}
