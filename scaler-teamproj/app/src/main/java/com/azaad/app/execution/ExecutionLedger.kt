package com.azaad.app.execution

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * Serializes all UI-mutating operations across workflows, tools, and direct controls
 * so overlapping click/type/scroll/back actions cannot mutate the same screen concurrently.
 */
object UiMutationSerializer {
    private val uiMutex = Mutex()

    suspend fun <T> withUiLock(block: suspend () -> T): T = uiMutex.withLock { block() }
}

enum class LedgerOperationState {
    PENDING,
    VALIDATING,
    READY,
    EXECUTING,
    VERIFYING,
    VERIFIED,
    FAILED,
    UNCERTAIN,
    BLOCKED,
    CANCELLED,
    SKIPPED,
}

data class ExecutionLedgerEntry(
    val operationId: String = "op-${UUID.randomUUID().toString().take(8)}",
    val taskId: String,
    val toolCallId: String?,
    val toolName: String,
    val argumentsSummary: String,
    val idempotencyKey: String,
    val state: LedgerOperationState,
    val startedAtMs: Long = System.currentTimeMillis(),
    val completedAtMs: Long? = null,
    val verificationNote: String? = null,
    val errorMessage: String? = null,
)

/**
 * Bounded per-runtime execution ledger tracking tool/operation lifecycle and
 * blocking duplicate dispatch of already-verified mutating calls within the same generation.
 */
class ExecutionLedger(
    private val maxEntries: Int = 200,
) {
    private val entries = ArrayDeque<ExecutionLedgerEntry>(maxEntries + 1)
    private val verifiedIdempotencyKeys = LinkedHashMap<String, ExecutionLedgerEntry>()

    @Synchronized
    fun findDuplicateVerified(idempotencyKey: String): ExecutionLedgerEntry? =
        verifiedIdempotencyKeys[idempotencyKey]

    @Synchronized
    fun record(entry: ExecutionLedgerEntry) {
        val existingIdx = entries.indexOfFirst { it.operationId == entry.operationId }
        if (existingIdx >= 0) {
            entries[existingIdx] = entry
        } else {
            if (entries.size >= maxEntries) {
                entries.removeFirst()
            }
            entries.addLast(entry)
        }
        if (entry.state == LedgerOperationState.VERIFIED) {
            verifiedIdempotencyKeys[entry.idempotencyKey] = entry
            if (verifiedIdempotencyKeys.size > maxEntries) {
                val oldestKey = verifiedIdempotencyKeys.keys.firstOrNull()
                if (oldestKey != null) verifiedIdempotencyKeys.remove(oldestKey)
            }
        }
    }

    @Synchronized
    fun snapshot(): List<ExecutionLedgerEntry> = entries.toList()

    @Synchronized
    fun clear() {
        entries.clear()
        verifiedIdempotencyKeys.clear()
    }
}
