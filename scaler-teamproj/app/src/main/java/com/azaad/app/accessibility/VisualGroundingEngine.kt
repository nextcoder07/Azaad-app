package com.azaad.app.accessibility

import android.graphics.Bitmap
import android.os.Build
import com.azaad.app.core.AzaadLogger
import com.azaad.app.security.SecurityClassifier
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

data class VisualDetection(
    val textOrConcept: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val confidence: Float,
    val source: String = "MLKIT_OCR",
) {
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
    val bounds: ElementBounds get() = ElementBounds(right - left, bottom - top, left, top, right, bottom)
}

/**
 * Secondary perception channel using AccessibilityService.takeScreenshot (API 30+)
 * and on-device ML Kit OCR to extract text regions and screen bounding boxes when
 * UI controls lack accessible labels.
 *
 * Platform constraint:
 * - On Android 8-10 (API 26-29), AccessibilityService.takeScreenshot() is unavailable
 *   without MediaProjection consent, so captureScreenOcrRegions returns empty cleanly.
 * - Protected / banking screens (SecurityClassifier.blocksExternalAi) are never captured.
 */
class VisualGroundingEngine {

    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    suspend fun extractOcrDetections(snapshot: ActionableSnapshot?): List<VisualDetection> {
        val classification = SecurityClassifier.classifyScreen(snapshot?.packageName, snapshot)
        if (classification.securityMode.blocksExternalAi) {
            AzaadLogger.w(AzaadLogger.TAG_SCREEN, "Visual grounding skipped: protected interaction screen.")
            return emptyList()
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            AzaadLogger.d(AzaadLogger.TAG_SCREEN, "AccessibilityService.takeScreenshot requires API 30+; OCR fallback skipped on API ${Build.VERSION.SDK_INT}.")
            return emptyList()
        }
        val service = AzaadAccessibilityService.instance ?: return emptyList()
        val bitmap = service.captureScreenshotBitmap() ?: return emptyList()
        return try {
            runMlKitOcr(bitmap)
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    suspend fun runMlKitOcr(bitmap: Bitmap): List<VisualDetection> = suspendCancellableCoroutine { cont ->
        val image = InputImage.fromBitmap(bitmap, 0)
        recognizer.process(image)
            .addOnSuccessListener { result ->
                val detections = mutableListOf<VisualDetection>()
                for (block in result.textBlocks) {
                    for (line in block.lines) {
                        val box = line.boundingBox ?: continue
                        val txt = line.text.trim()
                        if (txt.isEmpty()) continue
                        detections.add(
                            VisualDetection(
                                textOrConcept = txt,
                                left = box.left,
                                top = box.top,
                                right = box.right,
                                bottom = box.bottom,
                                confidence = line.confidence ?: 0.75f,
                                source = "MLKIT_OCR",
                            ),
                        )
                    }
                }
                if (cont.isActive) cont.resume(detections)
            }
            .addOnFailureListener { err ->
                AzaadLogger.w(AzaadLogger.TAG_SCREEN, "ML Kit OCR failed: ${err.message}")
                if (cont.isActive) cont.resume(emptyList())
            }
    }
}
