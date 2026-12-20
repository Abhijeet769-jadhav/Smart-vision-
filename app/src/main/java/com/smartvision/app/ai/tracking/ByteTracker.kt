package com.smartvision.app.ai.tracking

import android.graphics.RectF
import com.smartvision.app.domain.models.DetectionResult
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Lightweight Kotlin ByteTrack multi-object tracker:
 * - Two-stage IoU matching (high-confidence detections first, then low-confidence detections
 *   for partially occluded objects) paired with constant-velocity smoothing.
 * - Produces stable `trackId` across frames and normalized bounding-box expansion rate (per second),
 *   helping detect approaching obstacles independently or alongside ToF closing-speed data.
 */
class ByteTracker(
    private val highScoreThreshold: Float = 0.45f,
    private val lowScoreThreshold: Float = 0.20f,
    private val matchIouThreshold: Float = 0.25f,
    private val maxLostFrames: Int = 10
) {
    private data class TrackState(
        val trackId: Int,
        var label: String,
        var box: RectF,
        var smoothedArea: Float,
        var expansionRatePerSec: Float = 0f,
        var vxPerSec: Float = 0f,
        var vyPerSec: Float = 0f,
        var lastSeenMs: Long,
        var ageFrames: Int = 1,
        var missedFrames: Int = 0
    ) {
        fun predictBox(nowTimestampMs: Long): RectF {
            val dtSec = ((nowTimestampMs - lastSeenMs).coerceIn(30L, 500L)) / 1000f
            val w = box.width()
            val h = box.height()
            val cx = (box.centerX() + vxPerSec * dtSec).coerceIn(0f, 1f)
            val cy = (box.centerY() + vyPerSec * dtSec).coerceIn(0f, 1f)
            return RectF(
                (cx - w / 2f).coerceIn(0f, 1f),
                (cy - h / 2f).coerceIn(0f, 1f),
                (cx + w / 2f).coerceIn(0f, 1f),
                (cy + h / 2f).coerceIn(0f, 1f)
            )
        }
    }

    private var nextTrackId = 1
    private val tracks = mutableListOf<TrackState>()

    @Synchronized
    fun reset() {
        tracks.clear()
        nextTrackId = 1
    }

    @Synchronized
    fun update(detections: List<DetectionResult>, timestampMs: Long): List<DetectionResult> {
        val highDets = detections.filter { it.confidence >= highScoreThreshold }
        val lowDets = detections.filter { it.confidence >= lowScoreThreshold && it.confidence < highScoreThreshold }

        val unmatchedTrackIndices = tracks.indices.toMutableSet()
        val matchedOutputs = mutableListOf<DetectionResult>()
        val unmatchedHigh = mutableListOf<DetectionResult>()

        // Stage 1: Match high-confidence detections with existing tracks using dt-aware IoU
        for (det in highDets) {
            val bestIdx = findBestTrackMatch(det, unmatchedTrackIndices, timestampMs)
            if (bestIdx != null) {
                unmatchedTrackIndices.remove(bestIdx)
                val updated = updateTrack(tracks[bestIdx], det, timestampMs)
                matchedOutputs.add(updated)
            } else {
                unmatchedHigh.add(det)
            }
        }

        // Stage 2 (ByteTrack core): Recover occluded/lower-confidence detections against remaining tracks
        for (det in lowDets) {
            val bestIdx = findBestTrackMatch(det, unmatchedTrackIndices, timestampMs)
            if (bestIdx != null) {
                unmatchedTrackIndices.remove(bestIdx)
                val updated = updateTrack(tracks[bestIdx], det, timestampMs)
                matchedOutputs.add(updated)
            }
        }

        // Mark remaining tracks as missed and expire stale ones
        val toRemove = mutableListOf<TrackState>()
        for (idx in unmatchedTrackIndices) {
            val t = tracks[idx]
            t.missedFrames++
            if (t.missedFrames > maxLostFrames) {
                toRemove.add(t)
            }
        }
        tracks.removeAll(toRemove)

        // Initialize new tracks for unmatched high-confidence detections
        for (det in unmatchedHigh) {
            val id = nextTrackId++
            val area = boxArea(det.boundingBoxNormalized)
            val created = TrackState(
                trackId = id,
                label = det.label,
                box = RectF(det.boundingBoxNormalized),
                smoothedArea = area,
                lastSeenMs = timestampMs
            )
            tracks.add(created)
            matchedOutputs.add(det.copy(trackId = id, boxExpansionRatePerSec = 0f))
        }

        return matchedOutputs.sortedByDescending { it.confidence }
    }

    @Synchronized
    fun activeTrackCount(): Int = tracks.count { it.missedFrames == 0 }

    private fun findBestTrackMatch(det: DetectionResult, candidates: Set<Int>, nowTimestampMs: Long): Int? {
        var bestIdx: Int? = null
        var bestIou = matchIouThreshold
        for (idx in candidates) {
            val track = tracks[idx]
            if (track.label != det.label) continue
            val predicted = track.predictBox(nowTimestampMs)
            val overlap = iou(predicted, det.boundingBoxNormalized)
            if (overlap >= bestIou) {
                bestIou = overlap
                bestIdx = idx
            }
        }
        return bestIdx
    }

    private fun updateTrack(track: TrackState, det: DetectionResult, timestampMs: Long): DetectionResult {
        val dtSec = ((timestampMs - track.lastSeenMs).coerceAtLeast(30L)) / 1000f
        val newBox = det.boundingBoxNormalized
        val instVx = ((newBox.centerX() - track.box.centerX()) / dtSec).coerceIn(-3f, 3f)
        val instVy = ((newBox.centerY() - track.box.centerY()) / dtSec).coerceIn(-3f, 3f)

        track.vxPerSec = 0.5f * instVx + 0.5f * track.vxPerSec
        track.vyPerSec = 0.5f * instVy + 0.5f * track.vyPerSec

        val newArea = boxArea(newBox)
        val prevSqrt = sqrt(track.smoothedArea.coerceAtLeast(1e-5f))
        val newSqrt = sqrt(newArea.coerceAtLeast(1e-5f))
        val instantExpansion = ((newSqrt - prevSqrt) / prevSqrt) / dtSec

        track.smoothedArea = 0.45f * newArea + 0.55f * track.smoothedArea
        track.expansionRatePerSec = 0.45f * instantExpansion.coerceIn(-3f, 3f) + 0.55f * track.expansionRatePerSec
        track.box = RectF(newBox)
        track.lastSeenMs = timestampMs
        track.ageFrames++
        track.missedFrames = 0

        return det.copy(
            trackId = track.trackId,
            boxExpansionRatePerSec = track.expansionRatePerSec
        )
    }

    private fun boxArea(r: RectF): Float = (r.right - r.left).coerceAtLeast(0f) * (r.bottom - r.top).coerceAtLeast(0f)

    private fun iou(a: RectF, b: RectF): Float {
        val interLeft = max(a.left, b.left)
        val interTop = max(a.top, b.top)
        val interRight = min(a.right, b.right)
        val interBottom = min(a.bottom, b.bottom)
        val interArea = (interRight - interLeft).coerceAtLeast(0f) * (interBottom - interTop).coerceAtLeast(0f)
        if (interArea <= 0f) return 0f
        val union = boxArea(a) + boxArea(b) - interArea
        return if (union <= 0f) 0f else interArea / union
    }
}
