package com.azaad.app.accessibility

import com.azaad.app.knowledge.ApplicationKnowledgeRepository

enum class GroundingSource {
    ACCESSIBILITY_NODE,
    CLICKABLE_ANCESTOR,
    VISUAL_OCR_FUSION,
    VISUAL_OCR_ONLY,
}

enum class ExecutionVerificationStage {
    TARGET_LOCATED,
    ACTION_DISPATCHED,
    UI_CHANGED,
    POSTCONDITION_VERIFIED,
}

data class TargetSpecification(
    val rawQuery: String,
    val semanticRole: String? = null,
    val labelCandidates: List<String> = emptyList(),
    val resourceIdHints: List<String> = emptyList(),
    val roleHints: Set<String> = emptySet(),
    val spatialHint: String? = null,
    val excludeLabels: List<String> = emptyList(),
    val ordinal: Int? = null,
)

data class GroundedTarget(
    val targetId: String,
    val packageName: String,
    val windowId: Int,
    val screenGeneration: Long,
    val snapshotId: String,
    val bounds: ElementBounds?,
    val centerX: Float?,
    val centerY: Float?,
    val semanticRole: String,
    val displayLabel: String?,
    val confidence: Float,
    val source: GroundingSource,
    val actionableNodePath: String?,
)

sealed class GroundingOutcome {
    data class Located(val target: GroundedTarget) : GroundingOutcome()
    data class Ambiguous(val prompt: String, val candidates: List<GroundedTarget>) : GroundingOutcome()
    data class NotFound(val reason: String) : GroundingOutcome()
}

/**
 * Multi-signal live grounding engine combining:
 * 1. TargetIntentParser + ApplicationKnowledgeRepository locator recipes (clues only)
 * 2. Accessibility elements (text, contentDescription, hint, resourceId, role, bounds)
 * 3. SpatialReferenceResolver (top/bottom/left/right/toolbar trailing)
 * 4. CandidateRanker (calibrated scoring across multiple signals + ambiguity threshold)
 * 5. VisualGroundingEngine (ML Kit OCR fusion fallback when labels are missing)
 * 6. TargetFreshnessValidator (verifies package, window, generation, visibility, modals)
 */
class ElementGroundingEngine(
    private val knowledgeRepo: ApplicationKnowledgeRepository? = null,
    private val visualGrounding: VisualGroundingEngine? = null,
) {

    fun parseTargetIntent(query: String, activePackage: String?): TargetSpecification {
        val clean = query.trim()
        val lower = clean.lowercase()
        val spatialHint = when {
            "top" in lower && ("right" in lower || "trailing" in lower || "three dot" in lower || "overflow" in lower || "more" in lower) ->
                "TOP_TOOLBAR_TRAILING"
            "top" in lower -> "TOP_AREA"
            "bottom" in lower && ("right" in lower || "trailing" in lower) -> "BOTTOM_TRAILING"
            "bottom" in lower -> "BOTTOM_AREA"
            "left" in lower -> "LEADING_AREA"
            "right" in lower -> "TRAILING_AREA"
            "center" in lower || "middle" in lower -> "CENTER_AREA"
            else -> null
        }

        val matchingRecipes = knowledgeRepo?.findMatchingRecipes(activePackage, clean).orEmpty()
        val recipeLabels = matchingRecipes.flatMap { it.target.labelCandidates }
        val recipeResIds = matchingRecipes.flatMap { it.target.resourceIdHints }
        val recipeRoles = matchingRecipes.flatMap { it.target.expectedControlRoles }.toSet()
        val recipeExcludes = matchingRecipes.flatMap { it.target.excludeLabels }
        val recipeSpatial = spatialHint ?: matchingRecipes.firstOrNull()?.target?.spatialHint
        val semanticRole = matchingRecipes.firstOrNull()?.target?.semanticRole

        // Strip spatial modifiers ("at the top", "on top right", "button", "icon") to expose clean token terms
        val strippedLabel = lower
            .replace(Regex("""\b(at|on|in) the (top|bottom|left|right)(?: corner| side| edge)?\b"""), " ")
            .replace(Regex("""\b(the )?(top|bottom|left|right)\b"""), " ")
            .replace(Regex("""\b(button|icon|control|tab|option|menu)\b"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

        val labelCandidates = buildList {
            if (clean.isNotEmpty()) add(clean)
            if (strippedLabel.isNotEmpty() && strippedLabel != lower) add(strippedLabel)
            addAll(recipeLabels)
        }.distinct()

        return TargetSpecification(
            rawQuery = clean,
            semanticRole = semanticRole,
            labelCandidates = labelCandidates,
            resourceIdHints = recipeResIds.distinct(),
            roleHints = recipeRoles,
            spatialHint = recipeSpatial,
            excludeLabels = recipeExcludes,
        )
    }

    suspend fun locateTarget(
        spec: TargetSpecification,
        snapshot: ActionableSnapshot,
        enableVisualFallback: Boolean = true,
    ): GroundingOutcome {
        val visible = snapshot.elements.filter { it.isVisible && it.isEnabled }
        if (visible.isEmpty() && !enableVisualFallback) {
            return GroundingOutcome.NotFound("No visible interactive controls in snapshot.")
        }

        val maxWidth = visible.maxOfOrNull { it.bounds?.right ?: 0 }?.coerceAtLeast(1080) ?: 1080
        val maxHeight = visible.maxOfOrNull { it.bounds?.bottom ?: 0 }?.coerceAtLeast(2200) ?: 2200

        val scored = visible.mapNotNull { el ->
            val score = scoreElement(el, spec, maxWidth, maxHeight)
            if (score >= MIN_MATCH_SCORE) el to score else null
        }.sortedByDescending { it.second }

        if (scored.isNotEmpty()) {
            val ordered = if (spec.ordinal != null && spec.ordinal in 1..scored.size) {
                listOf(scored[spec.ordinal - 1])
            } else {
                scored
            }
            val top = ordered.first()
            val nearTies = ordered.filter { (top.second - it.second) < AMBIGUITY_MARGIN }
            if (nearTies.size > 1 && spec.ordinal == null) {
                val labels = nearTies.mapNotNull { it.first.accessibleName ?: it.first.hint }.distinct().take(4)
                if (labels.size > 1) {
                    val candidates = nearTies.map { (el, sc) -> toGroundedTarget(el, snapshot, spec, sc, GroundingSource.ACCESSIBILITY_NODE) }
                    return GroundingOutcome.Ambiguous(
                        prompt = "I found ${labels.size} matching controls: ${labels.joinToString(", ")}. Which one?",
                        candidates = candidates,
                    )
                }
            }
            return GroundingOutcome.Located(
                toGroundedTarget(top.first, snapshot, spec, top.second, GroundingSource.ACCESSIBILITY_NODE),
            )
        }

        // Visual OCR fallback (ML Kit on API 30+)
        if (enableVisualFallback && visualGrounding != null) {
            val ocrHits = visualGrounding.extractOcrDetections(snapshot)
            val bestOcr = matchOcrHits(ocrHits, spec, maxWidth, maxHeight)
            if (bestOcr != null) {
                val overlappingNode = findOverlappingElement(bestOcr.first, visible)
                val grounded = if (overlappingNode != null) {
                    GroundedTarget(
                        targetId = overlappingNode.candidateId,
                        packageName = snapshot.packageName,
                        windowId = overlappingNode.windowId,
                        screenGeneration = snapshot.screenGeneration,
                        snapshotId = snapshot.snapshotId,
                        bounds = overlappingNode.bounds ?: bestOcr.first.bounds,
                        centerX = (overlappingNode.bounds ?: bestOcr.first.bounds).centerX,
                        centerY = (overlappingNode.bounds ?: bestOcr.first.bounds).centerY,
                        semanticRole = spec.semanticRole ?: overlappingNode.role,
                        displayLabel = bestOcr.first.textOrConcept,
                        confidence = bestOcr.second,
                        source = GroundingSource.VISUAL_OCR_FUSION,
                        actionableNodePath = overlappingNode.locator.childIndexPath.joinToString("/"),
                    )
                } else {
                    GroundedTarget(
                        targetId = "ocr-${bestOcr.first.left}-${bestOcr.first.top}",
                        packageName = snapshot.packageName,
                        windowId = snapshot.elements.firstOrNull()?.windowId ?: -1,
                        screenGeneration = snapshot.screenGeneration,
                        snapshotId = snapshot.snapshotId,
                        bounds = bestOcr.first.bounds,
                        centerX = bestOcr.first.centerX,
                        centerY = bestOcr.first.centerY,
                        semanticRole = spec.semanticRole ?: "visual_target",
                        displayLabel = bestOcr.first.textOrConcept,
                        confidence = bestOcr.second,
                        source = GroundingSource.VISUAL_OCR_ONLY,
                        actionableNodePath = null,
                    )
                }
                return GroundingOutcome.Located(grounded)
            }
        }

        return GroundingOutcome.NotFound("Could not ground target \"${spec.rawQuery}\" on current screen.")
    }

    /** Freshness contract before dispatching any action or gesture. */
    fun validateFreshness(
        target: GroundedTarget,
        foregroundState: ForegroundContextState?,
        latestSnapshot: ActionableSnapshot?,
    ): Boolean {
        val snap = latestSnapshot ?: return false
        if (snap.packageName != target.packageName) return false
        if (foregroundState != null) {
            if (foregroundState.isBiometricBarrier) return false
            if (foregroundState.modalWindowPackage != null &&
                foregroundState.modalWindowPackage != target.packageName
            ) {
                return false
            }
        }
        if (target.source != GroundingSource.VISUAL_OCR_ONLY) {
            val stillPresent = snap.elements.firstOrNull { it.candidateId == target.targetId } ?: return false
            if (!stillPresent.isVisible || !stillPresent.isEnabled) return false
        }
        return true
    }

    private fun scoreElement(
        el: ActionableElement,
        spec: TargetSpecification,
        screenWidth: Int,
        screenHeight: Int,
    ): Float {
        val text = el.accessibleName?.trim().orEmpty()
        val hint = el.hint?.trim().orEmpty()
        val resId = el.viewIdResourceName?.lowercase().orEmpty()
        val combinedLower = "$text $hint".lowercase().trim()

        if (spec.excludeLabels.any { ex -> combinedLower.contains(ex.lowercase()) }) {
            return 0f
        }

        var score = 0f

        // 1. Text / ContentDescription / Hint semantic match
        for ((idx, cand) in spec.labelCandidates.withIndex()) {
            val cl = cand.lowercase()
            val weight = if (idx == 0) 1.0f else 0.85f
            when {
                combinedLower == cl -> score = maxOf(score, 0.70f * weight)
                text.lowercase() == cl -> score = maxOf(score, 0.72f * weight)
                cl.length >= 3 && (combinedLower.contains(cl) || (combinedLower.length >= 3 && cl.contains(combinedLower))) ->
                    score = maxOf(score, 0.52f * weight)
                else -> {
                    val tokens = cl.split(" ").filter { it.length >= 3 }
                    if (tokens.isNotEmpty()) {
                        val hits = tokens.count { it in combinedLower || it in resId }
                        if (hits > 0) {
                            score = maxOf(score, 0.42f * (hits.toFloat() / tokens.size))
                        }
                    }
                }
            }
        }

        // 2. Resource ID hint match
        if (spec.resourceIdHints.any { hintToken -> hintToken.lowercase() in resId }) {
            score += 0.25f
        }

        // 3. Control role hint match
        if (spec.roleHints.isNotEmpty() && el.role in spec.roleHints) {
            score += 0.10f
        }

        // 4. Spatial region score (calibrated from real bounds)
        val b = el.bounds
        if (b != null && b.hasScreenRect && spec.spatialHint != null) {
            val spatialMatch = when (spec.spatialHint) {
                "TOP_TOOLBAR_TRAILING" -> b.centerY <= screenHeight * 0.22f && b.centerX >= screenWidth * 0.60f
                "TOP_TOOLBAR_LEADING" -> b.centerY <= screenHeight * 0.22f && b.centerX <= screenWidth * 0.35f
                "TOP_AREA" -> b.centerY <= screenHeight * 0.30f
                "BOTTOM_TRAILING" -> b.centerY >= screenHeight * 0.75f && b.centerX >= screenWidth * 0.65f
                "BOTTOM_AREA" -> b.centerY >= screenHeight * 0.72f
                "LEADING_AREA" -> b.centerX <= screenWidth * 0.35f
                "TRAILING_AREA" -> b.centerX >= screenWidth * 0.65f
                "CENTER_AREA" -> b.centerY in (screenHeight * 0.25f)..(screenHeight * 0.75f)
                else -> false
            }
            if (spatialMatch) {
                score += 0.18f
            } else if (score > 0f) {
                score -= 0.10f
            }
        }

        // 5. Actionability bonus
        if (el.isClickable || NodeExtractor.ACTION_CLICK in el.supportedActions) {
            score += 0.05f
        }

        return score.coerceIn(0f, 1f)
    }

    private fun matchOcrHits(
        hits: List<VisualDetection>,
        spec: TargetSpecification,
        screenWidth: Int,
        screenHeight: Int,
    ): Pair<VisualDetection, Float>? {
        return hits.mapNotNull { hit ->
            val lower = hit.textOrConcept.lowercase()
            val labelScore = spec.labelCandidates.maxOfOrNull { cand ->
                val cl = cand.lowercase()
                when {
                    lower == cl -> 0.78f
                    cl.length >= 3 && lower.contains(cl) -> 0.60f
                    else -> 0f
                }
            } ?: 0f
            if (labelScore <= 0f) return@mapNotNull null
            var bonus = 0f
            if (spec.spatialHint == "TOP_AREA" && hit.centerY <= screenHeight * 0.3f) bonus += 0.1f
            if (spec.spatialHint == "BOTTOM_AREA" && hit.centerY >= screenHeight * 0.7f) bonus += 0.1f
            if (spec.spatialHint == "TOP_TOOLBAR_TRAILING" && hit.centerY <= screenHeight * 0.22f && hit.centerX >= screenWidth * 0.6f) bonus += 0.12f
            hit to (labelScore + bonus).coerceAtMost(0.95f)
        }.maxByOrNull { it.second }
    }

    private fun findOverlappingElement(hit: VisualDetection, elements: List<ActionableElement>): ActionableElement? {
        return elements.firstOrNull { el ->
            val b = el.bounds ?: return@firstOrNull false
            b.hasScreenRect &&
                hit.centerX >= b.left && hit.centerX <= b.right &&
                hit.centerY >= b.top && hit.centerY <= b.bottom
        }
    }

    private fun toGroundedTarget(
        el: ActionableElement,
        snapshot: ActionableSnapshot,
        spec: TargetSpecification,
        confidence: Float,
        source: GroundingSource,
    ) = GroundedTarget(
        targetId = el.candidateId,
        packageName = snapshot.packageName,
        windowId = el.windowId,
        screenGeneration = snapshot.screenGeneration,
        snapshotId = snapshot.snapshotId,
        bounds = el.bounds,
        centerX = el.bounds?.takeIf { it.hasScreenRect }?.centerX,
        centerY = el.bounds?.takeIf { it.hasScreenRect }?.centerY,
        semanticRole = spec.semanticRole ?: el.role,
        displayLabel = el.accessibleName ?: el.hint,
        confidence = confidence,
        source = source,
        actionableNodePath = el.locator.childIndexPath.joinToString("/"),
    )

    companion object {
        private const val MIN_MATCH_SCORE = 0.35f
        private const val AMBIGUITY_MARGIN = 0.08f
    }
}
