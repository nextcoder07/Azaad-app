package com.azaad.app.security

import com.azaad.app.accessibility.SnapshotManager
import com.azaad.app.core.ConversationManager
import com.azaad.app.core.StateController
import com.azaad.app.voice.AudioUploadQueue

/**
 * Clears all transient transcripts, literal payloads, snapshots, and task state when a session ends.
 */
class SessionDataCleaner(
    private val stateController: StateController,
    private val conversationManager: ConversationManager,
    private val snapshotManager: SnapshotManager,
    private val audioUploadQueue: AudioUploadQueue,
) {
    fun clearAllTransientData() {
        audioUploadQueue.clearPendingAndCancel()
        snapshotManager.clear()
        conversationManager.clearAll()
        stateController.clearTransientSessionState()
    }
}
