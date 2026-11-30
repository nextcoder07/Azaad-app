package com.azaad.app.accessibility

import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class SnapshotManager(
    private val snapshotBuilder: ActionableSnapshotBuilder = ActionableSnapshotBuilder(),
    private val nodeExtractor: NodeExtractor = NodeExtractor(),
) {
    @Volatile
    private var currentSnapshot: ActionableSnapshot? = null

    private val isDirty = AtomicBoolean(true)
    private val generationCounter = AtomicLong(0L)

    fun currentGeneration(): Long = generationCounter.get()

    fun markDirty() {
        isDirty.set(true)
    }

    fun clear() {
        isDirty.set(true)
        currentSnapshot = null
    }

    fun getCurrentOrBuild(): ActionableSnapshot? {
        val existing = currentSnapshot
        if (existing != null && !isDirty.get()) {
            return existing
        }
        return refreshSnapshot()
    }

    fun refreshSnapshot(): ActionableSnapshot? {
        val service = AzaadAccessibilityService.instance ?: return null
        val root = service.activeRootNode() ?: return null
        val nextGen = generationCounter.incrementAndGet()
        val windows = service.collectWindowTopology()
        val snapshot = snapshotBuilder.build(root, root.packageName?.toString(), nextGen, windows)
        currentSnapshot = snapshot
        isDirty.set(false)
        return snapshot
    }

    fun findCandidate(snapshotId: String, candidateId: String): ActionableElement? {
        val snapshot = currentSnapshot ?: return null
        if (snapshot.snapshotId != snapshotId) return null
        return snapshot.elements.firstOrNull { it.candidateId == candidateId }
    }

    fun reacquireLiveNode(snapshotId: String, candidateId: String): AccessibilityNodeInfo? {
        val snapshot = currentSnapshot ?: return null
        if (snapshot.snapshotId != snapshotId) return null
        val element = snapshot.elements.firstOrNull { it.candidateId == candidateId } ?: return null
        val root = AzaadAccessibilityService.instance?.activeRootNode() ?: return null
        val livePkg = root.packageName?.toString()
        if (livePkg != null && livePkg != snapshot.packageName) {
            return null
        }
        return element.locator.reacquireFromRoot(root) { node ->
            nodeExtractor.extractOwnLabel(node)
        }
    }
}
