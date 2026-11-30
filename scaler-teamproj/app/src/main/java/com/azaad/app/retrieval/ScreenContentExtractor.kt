package com.azaad.app.retrieval

import android.view.accessibility.AccessibilityNodeInfo
import com.azaad.app.accessibility.AzaadAccessibilityService
import com.azaad.app.security.PromptInjectionGuard
import com.azaad.app.security.ScreenClassification

data class ExtractedScreenContent(
    val packageName: String?,
    val wrappedTextBlock: String,
    val passageCount: Int,
)

/**
 * Extracts sanitized visible text and headings from the active window root
 * for information retrieval and question-answering in STANDARD mode only.
 * Never reads password nodes or protected interactions.
 */
class ScreenContentExtractor {

    fun extractFromActiveWindow(securityContext: ScreenClassification): ExtractedScreenContent? {
        if (securityContext.securityMode.blocksExternalAi || securityContext.securityMode.requiresRedaction) {
            return null
        }
        val service = AzaadAccessibilityService.instance ?: return null
        val root = service.activeRootNode() ?: return null
        val pkg = root.packageName?.toString()
        val collected = LinkedHashSet<String>()
        traverseText(root, collected, depth = 0)
        if (collected.isEmpty()) return null
        val joined = collected.joinToString("\n")
        return ExtractedScreenContent(
            packageName = pkg,
            wrappedTextBlock = PromptInjectionGuard.wrapUntrustedBlock("screen_content", joined, MAX_CHARS),
            passageCount = collected.size,
        )
    }

    private fun traverseText(
        node: AccessibilityNodeInfo,
        out: MutableSet<String>,
        depth: Int,
    ) {
        if (depth > MAX_DEPTH || out.size >= MAX_PASSAGES) return
        if (!node.isVisibleToUser || node.isPassword || node.isEditable) return

        val text = node.text?.toString()?.trim()
        val desc = node.contentDescription?.toString()?.trim()
        val candidate = when {
            !text.isNullOrBlank() -> text
            !desc.isNullOrBlank() -> desc
            else -> null
        }
        if (candidate != null && candidate.length in 2..400) {
            out.add(candidate)
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            traverseText(child, out, depth + 1)
        }
    }

    companion object {
        private const val MAX_DEPTH = 40
        private const val MAX_PASSAGES = 120
        private const val MAX_CHARS = 3_200
    }
}
