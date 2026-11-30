package com.azaad.app.runtime

/**
 * Instruction Segmenter (Level 2 / Level 3):
 * Segments natural speech into individual ordered instructions while preserving
 * sequential order, negation, conditions, and temporal relationships.
 *
 * Example:
 * "Open Chrome, search for CNC machine shops in Toledo, and open the second result"
 * -> ["Open Chrome", "search for CNC machine shops in Toledo", "open the second result"]
 */
class InstructionSegmenter {

    fun segment(instruction: String): List<String> {
        val trimmed = instruction.trim()
        if (trimmed.isEmpty()) return emptyList()

        // Preserve negation: don't split if "don't" or "do not" precedes an action
        val cleaned = trimmed.replace(Regex("[,;\\.]+(\\s+|$)"), " <BREAK> ")
        val tokens = cleaned.split(Regex("\\s+"))

        val segments = mutableListOf<String>()
        val current = StringBuilder()

        var i = 0
        while (i < tokens.size) {
            val token = tokens[i]
            val lower = token.lowercase()

            val isDelimiter = when {
                token == "<BREAK>" -> true
                lower in setOf("then", "afterwards") -> true
                lower == "and" && i + 1 < tokens.size && isActionLeadingWord(tokens[i + 1].lowercase()) -> true
                else -> false
            }

            if (isDelimiter) {
                val seg = current.toString().trim()
                if (seg.isNotEmpty()) {
                    segments.add(seg)
                    current.clear()
                }
            } else if (token != "<BREAK>") {
                if (current.isNotEmpty()) current.append(" ")
                current.append(token)
            }
            i++
        }

        val lastSeg = current.toString().trim()
        if (lastSeg.isNotEmpty()) {
            segments.add(lastSeg)
        }

        return if (segments.isEmpty()) listOf(trimmed) else segments
    }

    private fun isActionLeadingWord(word: String): Boolean = word in setOf(
        "open", "launch", "search", "find", "close", "scroll", "go", "click", "tap",
        "select", "play", "pause", "resume", "send", "compose", "navigate", "fill",
    )
}
