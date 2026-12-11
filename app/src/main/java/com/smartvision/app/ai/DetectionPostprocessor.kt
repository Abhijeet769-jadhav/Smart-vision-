package com.smartvision.app.ai

import android.graphics.RectF
import com.smartvision.app.domain.models.DetectionResult
import com.smartvision.app.domain.models.RelativeDirection
import kotlin.math.max
import kotlin.math.min

/**
 * Classifies a normalized bounding box [0..1] into LEFT (0-33%), CENTRE (33-66%), or RIGHT (66-100%)
 * based on horizontal overlap and box center.
 *
 * NOTE: This represents camera-relative direction and is fused separately with ToF zone direction
 * and head motion in [SensorFusionEngine].
 */
object DirectionClassifier {
    fun classify(normalizedBox: RectF, horizontalOffsetFraction: Float = 0f): RelativeDirection {
        val leftBoundary = (0.333f + horizontalOffsetFraction).coerceIn(0.15f, 0.45f)
        val rightBoundary = (0.667f + horizontalOffsetFraction).coerceIn(0.55f, 0.85f)

        val leftOverlap = overlap(normalizedBox.left, normalizedBox.right, 0f, leftBoundary)
        val centreOverlap = overlap(normalizedBox.left, normalizedBox.right, leftBoundary, rightBoundary)
        val rightOverlap = overlap(normalizedBox.left, normalizedBox.right, rightBoundary, 1.0f)

        val cx = normalizedBox.centerX().coerceIn(0f, 1f)
        return when {
            cx in leftBoundary..rightBoundary && centreOverlap >= 0.10f -> RelativeDirection.CENTRE
            centreOverlap >= leftOverlap && centreOverlap >= rightOverlap -> RelativeDirection.CENTRE
            leftOverlap >= rightOverlap -> RelativeDirection.LEFT
            else -> RelativeDirection.RIGHT
        }
    }

    private fun overlap(aStart: Float, aEnd: Float, bStart: Float, bEnd: Float): Float =
        (min(aEnd, bEnd) - max(aStart, bStart)).coerceAtLeast(0f)
}

/**
 * Decodes Ultralytics YOLOv8n TFLite output tensors ([1, 84, N] or [1, N, 84] or [1, N, 6]),
 * applies confidence filtering, coordinate un-letterboxing, and IoU Non-Maximum Suppression.
 */
class DetectionPostprocessor {

    data class RawBox(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val classIndex: Int,
        val confidence: Float
    )

    fun decodeYoloOutput(
        outputTensor: Array<FloatArray>,
        transposedChannelsFirst: Boolean,
        labels: List<String>,
        transform: LetterboxTransform,
        confidenceThreshold: Float,
        iouThreshold: Float = 0.45f,
        maxDetections: Int = 20,
        timestampElapsedMs: Long = 0L,
        horizontalOffsetFraction: Float = 0f
    ): List<DetectionResult> {
        val rawBoxes = mutableListOf<RawBox>()

        if (transposedChannelsFirst) {
            // Shape [84, 8400] (channels x anchors)
            val channels = outputTensor.size
            if (channels < 5) return emptyList()
            val numAnchors = outputTensor[0].size
            val numClasses = channels - 4

            for (a in 0 until numAnchors) {
                var bestClass = -1
                var bestScore = confidenceThreshold
                for (c in 0 until numClasses) {
                    val score = outputTensor[4 + c][a]
                    if (score > bestScore) {
                        bestScore = score
                        bestClass = c
                    }
                }
                if (bestClass >= 0) {
                    val cx = outputTensor[0][a]
                    val cy = outputTensor[1][a]
                    val w = outputTensor[2][a]
                    val h = outputTensor[3][a]
                    rawBoxes.add(toNormalizedBox(cx, cy, w, h, bestClass, bestScore, transform))
                }
            }
        } else {
            // Shape [N, 84] or [N, 6]
            val rows = outputTensor.size
            if (rows == 0) return emptyList()
            val cols = outputTensor[0].size
            if (cols == 6) {
                for (r in 0 until rows) {
                    val row = outputTensor[r]
                    val conf = row[4]
                    if (conf >= confidenceThreshold) {
                        val clsIdx = row[5].toInt()
                        val box = unletterboxCorners(row[0], row[1], row[2], row[3], transform)
                        rawBoxes.add(RawBox(box.left, box.top, box.right, box.bottom, clsIdx, conf))
                    }
                }
            } else if (cols > 4) {
                val numClasses = cols - 4
                for (r in 0 until rows) {
                    val row = outputTensor[r]
                    var bestClass = -1
                    var bestScore = confidenceThreshold
                    for (c in 0 until numClasses) {
                        val score = row[4 + c]
                        if (score > bestScore) {
                            bestScore = score
                            bestClass = c
                        }
                    }
                    if (bestClass >= 0) {
                        rawBoxes.add(toNormalizedBox(row[0], row[1], row[2], row[3], bestClass, bestScore, transform))
                    }
                }
            }
        }

        val isPreNmsOutput = !transposedChannelsFirst && outputTensor.isNotEmpty() && outputTensor[0].size == 6
        val kept = if (isPreNmsOutput) {
            rawBoxes.sortedByDescending { it.confidence }.take(maxDetections)
        } else {
            applyClassAwareNms(rawBoxes, iouThreshold, maxDetections)
        }
        return kept.mapIndexed { idx, box ->
            val rect = RectF(box.left, box.top, box.right, box.bottom)
            val label = labels.getOrElse(box.classIndex) { "object_${box.classIndex}" }
            DetectionResult(
                id = idx + 1,
                label = label,
                confidence = box.confidence,
                boundingBoxNormalized = rect,
                direction = DirectionClassifier.classify(rect, horizontalOffsetFraction),
                timestampElapsedMs = timestampElapsedMs
            )
        }
    }

    private fun toNormalizedBox(
        rawCx: Float,
        rawCy: Float,
        rawW: Float,
        rawH: Float,
        classIndex: Int,
        confidence: Float,
        transform: LetterboxTransform
    ): RawBox {
        // Ultralytics TFLite exports typically emit normalized 0..1 coordinates; handle pixel coords too
        val isNormalized = rawCx <= 2.0f && rawCy <= 2.0f && rawW <= 2.0f && rawH <= 2.0f
        val scaleToInput = if (isNormalized) transform.inputSize.toFloat() else 1.0f
        val cx = rawCx * scaleToInput
        val cy = rawCy * scaleToInput
        val w = rawW * scaleToInput
        val h = rawH * scaleToInput
        val rect = unletterboxCorners(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f, transform)
        return RawBox(rect.left, rect.top, rect.right, rect.bottom, classIndex, confidence)
    }

    private fun unletterboxCorners(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        transform: LetterboxTransform
    ): RectF {
        val scaleToInput = if (x2 <= 2.0f && y2 <= 2.0f && x1 >= -0.5f) transform.inputSize.toFloat() else 1.0f
        val lx1 = x1 * scaleToInput
        val ly1 = y1 * scaleToInput
        val lx2 = x2 * scaleToInput
        val ly2 = y2 * scaleToInput

        val origX1 = ((lx1 - transform.padX) / transform.scale) / transform.sourceWidth
        val origY1 = ((ly1 - transform.padY) / transform.scale) / transform.sourceHeight
        val origX2 = ((lx2 - transform.padX) / transform.scale) / transform.sourceWidth
        val origY2 = ((ly2 - transform.padY) / transform.scale) / transform.sourceHeight

        return RectF(
            origX1.coerceIn(0f, 1f),
            origY1.coerceIn(0f, 1f),
            origX2.coerceIn(0f, 1f),
            origY2.coerceIn(0f, 1f)
        )
    }

    internal fun applyClassAwareNms(
        boxes: List<RawBox>,
        iouThreshold: Float,
        maxDetections: Int
    ): List<RawBox> {
        if (boxes.isEmpty()) return emptyList()
        val sorted = boxes.sortedByDescending { it.confidence }
        val selected = mutableListOf<RawBox>()

        for (candidate in sorted) {
            if (selected.size >= maxDetections) break
            val suppressed = selected.any { kept ->
                kept.classIndex == candidate.classIndex && iou(kept, candidate) > iouThreshold
            }
            if (!suppressed) {
                selected.add(candidate)
            }
        }
        return selected
    }

    private fun iou(a: RawBox, b: RawBox): Float {
        val interLeft = max(a.left, b.left)
        val interTop = max(a.top, b.top)
        val interRight = min(a.right, b.right)
        val interBottom = min(a.bottom, b.bottom)
        val interArea = (interRight - interLeft).coerceAtLeast(0f) * (interBottom - interTop).coerceAtLeast(0f)
        if (interArea <= 0f) return 0f
        val areaA = (a.right - a.left).coerceAtLeast(0f) * (a.bottom - a.top).coerceAtLeast(0f)
        val areaB = (b.right - b.left).coerceAtLeast(0f) * (b.bottom - b.top).coerceAtLeast(0f)
        val union = areaA + areaB - interArea
        return if (union <= 0f) 0f else interArea / union
    }
}
