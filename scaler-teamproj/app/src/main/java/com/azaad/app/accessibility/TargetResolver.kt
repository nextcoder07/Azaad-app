package com.azaad.app.accessibility

import kotlin.math.max

/**
 * Pure local ElementMatcher mapping semantic target names and interaction types
 * onto ActionableSnapshot candidates without AI or coordinate selection.
 */
class TargetResolver(
    private val fuzzyThreshold: Double = 0.85,
) {
    sealed class MatchResult {
        data class Unique(val element: ActionableElement) : MatchResult()
        data class Ambiguous(val candidates: List<ActionableElement>) : MatchResult()
        data class Disabled(val element: ActionableElement) : MatchResult()
        data object NotFound : MatchResult()
    }

    fun resolve(
        targetName: String,
        elements: List<ActionableElement>,
        requiredAction: String? = null,
        preferredRoles: Set<String> = emptySet(),
        ordinal: Int? = null,
        aliases: Map<String, List<String>> = emptyMap(),
    ): MatchResult {
        val visible = elements.filter { it.isVisible }
        val actionCompatible = visible.filter { el ->
            (requiredAction == null || requiredAction in el.supportedActions) &&
                (preferredRoles.isEmpty() || el.role in preferredRoles)
        }.ifEmpty {
            visible.filter { requiredAction == null || requiredAction in it.supportedActions }
        }

        val labelled = actionCompatible.filter { !it.isUnlabelled }
        val query = targetName.trim()
        if (query.isEmpty()) return MatchResult.NotFound

        val normalizedQuery = normalize(query)
        val searchTerms = buildList {
            add(normalizedQuery)
            DEFAULT_ALIASES[normalizedQuery]?.forEach { add(normalize(it)) }
            aliases[normalizedQuery]?.forEach { add(normalize(it)) }
        }.distinct()

        // 1. Exact accessible name (case-sensitive, then normalized)
        val exactSensitive = labelled.filter { candidateLabel(it) == query }
        resolveOrNarrow(exactSensitive, ordinal)?.let { return it }

        val exactNormalized = labelled.filter { el ->
            val lbl = normalize(candidateLabel(el).orEmpty())
            val hint = normalize(el.hint.orEmpty())
            lbl in searchTerms || hint in searchTerms
        }
        resolveOrNarrow(exactNormalized, ordinal)?.let { return it }

        // 2. Token-prefix / contains match on labelled elements
        val containsMatches = labelled.filter { el ->
            val lbl = normalize(candidateLabel(el).orEmpty())
            searchTerms.any { term ->
                term.length >= 3 && (lbl.contains(term) || term.contains(lbl))
            }
        }
        resolveOrNarrow(containsMatches, ordinal)?.let { return it }

        // 3. High-confidence fuzzy match (strict threshold)
        val scored = labelled.mapNotNull { el ->
            val lbl = normalize(candidateLabel(el).orEmpty())
            val bestScore = searchTerms.maxOf { term -> similarity(term, lbl) }
            if (bestScore >= fuzzyThreshold) el to bestScore else null
        }.sortedByDescending { it.second }

        if (scored.isNotEmpty()) {
            val topScore = scored.first().second
            val nearTop = scored.filter { topScore - it.second < 0.05 }.map { it.first }
            resolveOrNarrow(nearTop, ordinal)?.let { return it }
        }

        return MatchResult.NotFound
    }

    private fun resolveOrNarrow(
        candidates: List<ActionableElement>,
        ordinal: Int?,
    ): MatchResult? {
        if (candidates.isEmpty()) return null
        var selectedList = if (ordinal != null && ordinal >= 1) {
            val idx = ordinal - 1
            if (idx < candidates.size) listOf(candidates[idx]) else return MatchResult.NotFound
        } else {
            candidates
        }

        // Disambiguate close controls: prefer main/player close over ad/banner close unless ad is explicitly requested
        if (selectedList.size > 1) {
            val filteredNonAd = selectedList.filter { candidate ->
                val lbl = candidateLabel(candidate)?.lowercase().orEmpty()
                !lbl.contains("close ad") && !lbl.contains("ad panel") && !lbl.contains("advertisement")
            }
            if (filteredNonAd.isNotEmpty() && filteredNonAd.size < selectedList.size) {
                selectedList = filteredNonAd
            }
        }

        if (selectedList.size == 1) {
            val single = selectedList.first()
            return if (single.isEnabled) {
                MatchResult.Unique(single)
            } else {
                MatchResult.Disabled(single)
            }
        }

        val enabledOnly = selectedList.filter { it.isEnabled }
        if (enabledOnly.size == 1) {
            return MatchResult.Unique(enabledOnly.first())
        }
        return MatchResult.Ambiguous(enabledOnly.ifEmpty { selectedList })
    }

    private fun candidateLabel(element: ActionableElement): String? =
        element.accessibleName?.takeIf { it.isNotBlank() } ?: element.hint?.takeIf { it.isNotBlank() }

    private fun normalize(value: String): String =
        value.lowercase().trim().replace(Regex("\\s+"), " ")

    private fun similarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        val maxLen = max(a.length, b.length)
        val distance = levenshtein(a, b)
        return 1.0 - (distance.toDouble() / maxLen.toDouble())
    }

    private fun levenshtein(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val temp = dp[j]
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + cost)
                prev = temp
            }
        }
        return dp[b.length]
    }

    companion object {
        private val DEFAULT_ALIASES = mapOf(
            "skip" to listOf("skip ad", "skip ads", "skip video"),
            "skip ad" to listOf("skip", "skip ads"),
            "pause" to listOf("pause video", "pause playback"),
            "pause video" to listOf("pause", "pause playback"),
            "play" to listOf("play video", "resume video", "play playback"),
            "play video" to listOf("play", "resume video"),
            "full screen" to listOf("fullscreen", "enter full screen", "maximize"),
            "fullscreen" to listOf("full screen", "enter full screen", "maximize"),
            "maximize" to listOf("full screen", "fullscreen", "enter full screen"),
            "minimize" to listOf("minimise", "exit full screen", "minimise player", "minimize player"),
            "minimise" to listOf("minimize", "exit full screen", "minimise player", "minimize player"),
            "close" to listOf("close tab", "cancel", "dismiss"),
        )
    }
}
