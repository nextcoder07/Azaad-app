package com.azaad.app.execution

/**
 * One-slot pending ordinary command queue.
 * Never overwrites an occupied slot and never runs two tasks concurrently.
 */
class ExecutionQueue {
    enum class EnqueueResult {
        ACCEPTED,
        OCCUPIED,
    }

    @Volatile
    private var pendingCommand: String? = null

    fun hasPending(): Boolean = pendingCommand != null

    fun peek(): String? = pendingCommand

    @Synchronized
    fun tryEnqueue(transcript: String): EnqueueResult {
        if (pendingCommand != null) {
            return EnqueueResult.OCCUPIED
        }
        pendingCommand = transcript
        return EnqueueResult.ACCEPTED
    }

    @Synchronized
    fun poll(): String? {
        val next = pendingCommand
        pendingCommand = null
        return next
    }

    @Synchronized
    fun clear() {
        pendingCommand = null
    }
}
