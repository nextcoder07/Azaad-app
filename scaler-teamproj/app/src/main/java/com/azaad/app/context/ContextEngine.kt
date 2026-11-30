package com.azaad.app.context

import com.azaad.app.accessibility.ActionableSnapshot
import com.azaad.app.accessibility.LogicalTargetRecord
import com.azaad.app.security.DataTransmissionGuard
import com.azaad.app.security.PromptInjectionGuard
import com.azaad.app.security.ScreenClassification
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

data class ConversationTurn(
    val userText: String,
    val outcomeSummary: String,
    val timestampMs: Long = System.currentTimeMillis(),
)

data class RecordedOperationOutcome(
    val toolName: String,
    val summary: String,
    val verified: Boolean,
    val timestampMs: Long = System.currentTimeMillis(),
)

enum class DraftState {
    CREATED,
    TARGET_RESOLVED,
    COMPOSING,
    ENTERED,
    VERIFIED,
    READY_TO_SEND,
    SENDING,
    SENT,
    FAILED,
    UNCERTAIN,
    CANCELLED,
}

data class DraftRecord(
    val draftId: String,
    val appPackage: String,
    val recipient: String?,
    val targetElementId: String?,
    val textContent: String,
    val contentHash: Int = textContent.hashCode(),
    val state: DraftState = DraftState.ENTERED,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

data class SearchResultEntity(
    val resultId: String,
    val rank: Int,
    val title: String,
    val url: String? = null,
    val domain: String? = null,
    val isSponsored: Boolean = false,
)

/**
 * Maintains structured non-sensitive session, task, screen, and conversation context.
 * Never persists passwords, OTPs, payment details, or protected screen text.
 * Automatically clears/invalidates stale entities on app transitions or security lockouts.
 */
class ContextEngine {
    private val recentTurns = ArrayDeque<ConversationTurn>(MAX_CONVERSATION_TURNS + 1)
    private val completedOps = ArrayDeque<RecordedOperationOutcome>(MAX_OPERATION_HISTORY + 1)
    private val searchResults = mutableListOf<SearchResultEntity>()

    @Volatile
    var currentObjective: String? = null
        private set

    @Volatile
    var lastSearchQuery: String? = null
        private set

    @Volatile
    var activeDraft: DraftRecord? = null
        private set

    @Volatile
    var lastObservedPackage: String? = null
        private set

    @Volatile
    var lastObservedScreenGeneration: Long = 0L
        private set

    @Synchronized
    fun onSecurityOrPackageTransition(
        newPackage: String?,
        securityContext: ScreenClassification,
    ) {
        if (securityContext.securityMode.blocksExternalAi) {
            // Never retain sensitive task/conversation context across protected screens.
            clearSensitiveTaskState()
            return
        }
        if (newPackage != null && lastObservedPackage != null && newPackage != lastObservedPackage) {
            lastObservedPackage = newPackage
            lastObservedScreenGeneration = securityContext.screenGeneration
        } else if (newPackage != null) {
            lastObservedPackage = newPackage
        }
    }

    @Synchronized
    fun beginTask(objective: String, securityContext: ScreenClassification) {
        if (securityContext.securityMode.blocksExternalAi) return
        currentObjective = PromptInjectionGuard.sanitizeUntrustedText(objective, 300)
        completedOps.clear()
    }

    @Synchronized
    fun recordSearchQuery(query: String, securityContext: ScreenClassification) {
        if (securityContext.securityMode.blocksExternalAi) return
        lastSearchQuery = query.take(200)
    }

    @Synchronized
    fun recordDraft(
        appPackage: String,
        recipient: String?,
        targetElementId: String?,
        textContent: String,
        state: DraftState = DraftState.ENTERED,
        securityContext: ScreenClassification,
    ) {
        if (securityContext.securityMode.blocksExternalAi) return
        val sanitizedText = PromptInjectionGuard.sanitizeUntrustedText(textContent, 500)
        val sanitizedRecipient = recipient?.let { PromptInjectionGuard.sanitizeUntrustedText(it, 120) }
        activeDraft = DraftRecord(
            draftId = activeDraft?.draftId ?: "draft-${System.currentTimeMillis()}",
            appPackage = appPackage,
            recipient = sanitizedRecipient,
            targetElementId = targetElementId,
            textContent = sanitizedText,
            state = state,
        )
    }

    @Synchronized
    fun updateDraftState(newState: DraftState) {
        val current = activeDraft ?: return
        activeDraft = current.copy(state = newState, updatedAtMs = System.currentTimeMillis())
    }

    @Synchronized
    fun recordSearchResults(results: List<SearchResultEntity>, securityContext: ScreenClassification) {
        if (securityContext.securityMode.blocksExternalAi) return
        searchResults.clear()
        searchResults.addAll(results.take(10))
    }

    @Synchronized
    fun resolveSearchResultByOrdinal(ordinal: Int): SearchResultEntity? {
        if (ordinal < 1) return null
        return searchResults.firstOrNull { it.rank == ordinal } ?: searchResults.getOrNull(ordinal - 1)
    }

    @Synchronized
    fun getSearchResultsSnapshot(): List<SearchResultEntity> = searchResults.toList()

    @Synchronized
    fun recordOperation(
        toolName: String,
        summary: String,
        verified: Boolean,
        securityContext: ScreenClassification,
    ) {
        if (securityContext.securityMode.blocksExternalAi) return
        if (completedOps.size >= MAX_OPERATION_HISTORY) {
            completedOps.removeFirst()
        }
        completedOps.addLast(
            RecordedOperationOutcome(
                toolName = toolName,
                summary = PromptInjectionGuard.sanitizeUntrustedText(summary, 240),
                verified = verified,
            ),
        )
    }

    @Synchronized
    fun recordCompletedTurn(
        userText: String,
        outcomeSummary: String,
        securityContext: ScreenClassification,
    ) {
        if (securityContext.securityMode.blocksExternalAi) return
        if (recentTurns.size >= MAX_CONVERSATION_TURNS) {
            recentTurns.removeFirst()
        }
        recentTurns.addLast(
            ConversationTurn(
                userText = PromptInjectionGuard.sanitizeUntrustedText(userText, 240),
                outcomeSummary = PromptInjectionGuard.sanitizeUntrustedText(outcomeSummary, 240),
            ),
        )
    }

    @Synchronized
    fun clearAll() {
        currentObjective = null
        lastSearchQuery = null
        activeDraft = null
        searchResults.clear()
        lastObservedPackage = null
        lastObservedScreenGeneration = 0L
        recentTurns.clear()
        completedOps.clear()
    }

    @Synchronized
    private fun clearSensitiveTaskState() {
        currentObjective = null
        lastSearchQuery = null
        activeDraft = null
        searchResults.clear()
        completedOps.clear()
        recentTurns.clear()
    }

    @Synchronized
    fun buildAgentContextJson(
        latestTranscript: String,
        activePackage: String?,
        securityContext: ScreenClassification,
        snapshot: ActionableSnapshot?,
        logicalTarget: LogicalTargetRecord?,
    ): String {
        if (securityContext.securityMode.blocksExternalAi) {
            return "{}"
        }
        val elements = if (snapshot != null) {
            DataTransmissionGuard.redactSnapshotElements(snapshot, securityContext, maxElements = 35)
        } else {
            emptyList()
        }

        val payload = buildJsonObject {
            put("latestInstruction", JsonPrimitive(latestTranscript))
            put("activePackage", activePackage?.let(::JsonPrimitive) ?: kotlinx.serialization.json.JsonNull)
            put("screenGeneration", JsonPrimitive(snapshot?.screenGeneration ?: securityContext.screenGeneration))
            put("securityMode", JsonPrimitive(securityContext.securityMode.name))
            currentObjective?.let { put("activeObjective", JsonPrimitive(it)) }
            lastSearchQuery?.let { put("previousSearchQuery", JsonPrimitive(it)) }
            activeDraft?.let { draft ->
                put(
                    "activeDraft",
                    buildJsonObject {
                        put("appPackage", JsonPrimitive(draft.appPackage))
                        draft.recipient?.let { put("recipient", JsonPrimitive(it)) }
                        put("state", JsonPrimitive(draft.state.name))
                        put("textContent", JsonPrimitive(draft.textContent))
                    },
                )
            }
            if (searchResults.isNotEmpty()) {
                put(
                    "recentSearchResults",
                    buildJsonArray {
                        searchResults.forEach { res ->
                            add(
                                buildJsonObject {
                                    put("rank", JsonPrimitive(res.rank))
                                    put("title", JsonPrimitive(res.title))
                                    res.domain?.let { put("domain", JsonPrimitive(it)) }
                                    if (res.isSponsored) put("sponsored", JsonPrimitive(true))
                                },
                            )
                        }
                    },
                )
            }
            if (logicalTarget != null && logicalTarget.packageName == activePackage) {
                put(
                    "recentLogicalTarget",
                    buildJsonObject {
                        put("elementId", JsonPrimitive(logicalTarget.candidateId))
                        put("role", JsonPrimitive(logicalTarget.role))
                        logicalTarget.label?.let { put("label", JsonPrimitive(it)) }
                    },
                )
            }
            if (completedOps.isNotEmpty()) {
                put(
                    "recentOperations",
                    buildJsonArray {
                        completedOps.forEach { op ->
                            add(
                                buildJsonObject {
                                    put("tool", JsonPrimitive(op.toolName))
                                    put("verified", JsonPrimitive(op.verified))
                                    put("summary", JsonPrimitive(op.summary))
                                },
                            )
                        }
                    },
                )
            }
            if (recentTurns.isNotEmpty()) {
                put(
                    "recentConversation",
                    buildJsonArray {
                        recentTurns.forEach { t ->
                            add(
                                buildJsonObject {
                                    put("user", JsonPrimitive(t.userText))
                                    put("outcome", JsonPrimitive(t.outcomeSummary))
                                },
                            )
                        }
                    },
                )
            }
            if (elements.isNotEmpty()) {
                put(
                    "visibleElementsPreview",
                    buildJsonArray {
                        elements.forEach { el ->
                            add(
                                buildJsonObject {
                                    put("id", JsonPrimitive(el.elementId))
                                    put("role", JsonPrimitive(el.role))
                                    el.label?.let { put("label", JsonPrimitive(it)) }
                                    put("clickable", JsonPrimitive(el.clickable))
                                    put("editable", JsonPrimitive(el.editable))
                                    put("scrollable", JsonPrimitive(el.scrollable))
                                    if (el.focused) put("focused", JsonPrimitive(true))
                                },
                            )
                        }
                    },
                )
            }
        }
        return payload.toString()
    }

    companion object {
        private const val MAX_CONVERSATION_TURNS = 6
        private const val MAX_OPERATION_HISTORY = 10
    }
}
