package com.smartvision.app.ai

import android.os.SystemClock
import com.smartvision.app.core.config.CameraToTofCalibration
import com.smartvision.app.core.config.DistanceThresholdsCm
import com.smartvision.app.core.config.WarningVerbosity
import com.smartvision.app.domain.models.AudioPriority
import com.smartvision.app.domain.models.DataProvenance
import com.smartvision.app.domain.models.DetectionResult
import com.smartvision.app.domain.models.ImuSample
import com.smartvision.app.domain.models.ObstacleHazard
import com.smartvision.app.domain.models.ObstacleRiskLevel
import com.smartvision.app.domain.models.RelativeDirection
import com.smartvision.app.domain.models.TofFrame
import com.smartvision.app.domain.models.TofRegionSummary
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Spatial-temporal sensor fusion and dynamic risk assessment engine:
 * - Grades ALL three regions (CENTRE, LEFT, RIGHT) independently BEFORE picking the winner,
 *   ensuring a static CRITICAL obstacle can never be hidden by a faster-moving WARNING obstacle.
 * - Includes an opt-in calibrated 2D projection candidate ([evaluateCalibratedShadow]) behind
 *   a reversible switch for shadow-mode comparison against the 3-region heuristic baseline.
 * - Withholds side labels during rapid head turns and never claims a path is clear/safe.
 */
@Singleton
class ObstacleAnalyzer @Inject constructor() {

    private var previousRiskLevel: ObstacleRiskLevel = ObstacleRiskLevel.NONE
    private var previousDirection: RelativeDirection? = null

    fun resetHysteresis() {
        previousRiskLevel = ObstacleRiskLevel.NONE
        previousDirection = null
    }

    private data class GradedCandidate(
        val direction: RelativeDirection,
        val distMm: Int,
        val closingMps: Float,
        val ttcSec: Float?,
        val effectiveDistMm: Int,
        val risk: ObstacleRiskLevel
    )

    fun associateAndAnalyze(
        detections: List<DetectionResult>,
        tofSummary: TofRegionSummary?,
        imuSample: ImuSample?,
        thresholdsCm: DistanceThresholdsCm,
        cameraProvenance: DataProvenance,
        verbosity: WarningVerbosity = WarningVerbosity.DETAILED,
        calibration: CameraToTofCalibration = CameraToTofCalibration(),
        frameTimestampElapsedMs: Long = 0L,
        nowElapsedMs: Long = SystemClock.elapsedRealtime()
    ): Pair<List<DetectionResult>, ObstacleHazard?> {
        val rapidHeadTurn = imuSample != null && abs(imuSample.gyroZ) > MAX_STABLE_HEAD_YAW_RATE_DPS
        val tofFresh = tofSummary != null && tofSummary.isFresh && tofSummary.validZoneCount > 0
        val temporalSyncOk = tofFresh && (
            frameTimestampElapsedMs <= 0L ||
                tofSummary!!.timestampElapsedMs <= 0L ||
                abs(frameTimestampElapsedMs - tofSummary.timestampElapsedMs) <= calibration.timeSyncToleranceMs
            )

        // Spatial FOV ratio guard: baseline VL53L5CX ~45 deg inside camera's ~62 deg horizontal FOV
        val fovCoverageHalfWidth = ((calibration.tofHorizontalFovDeg / calibration.cameraHorizontalFovDeg) * 0.5f)
            .coerceIn(0.25f, 0.5f)
        val tofFovMinX = (0.5f - fovCoverageHalfWidth + calibration.horizontalOffsetFraction).coerceIn(0f, 0.35f)
        val tofFovMaxX = (0.5f + fovCoverageHalfWidth + calibration.horizontalOffsetFraction).coerceIn(0.65f, 1.0f)

        val associatedDetections = detections.map { det ->
            val regionDistMm = if (temporalSyncOk) regionDistanceFor(tofSummary!!, det.direction) else null
            val closingMps = if (temporalSyncOk) regionClosingSpeedFor(tofSummary!!, det.direction) else 0f
            val sameDirCount = detections.count { it.direction == det.direction }
            val boxLargeEnough = (det.boundingBoxNormalized.width() * det.boundingBoxNormalized.height()) >= 0.025f
            val insideCalibratedTofFov = det.boundingBoxNormalized.centerX() in tofFovMinX..tofFovMaxX ||
                det.direction == RelativeDirection.CENTRE

            val reliable = temporalSyncOk &&
                !rapidHeadTurn &&
                insideCalibratedTofFov &&
                regionDistMm != null &&
                regionDistMm <= thresholdsCm.awarenessCm * 10 + 500 &&
                sameDirCount == 1 &&
                boxLargeEnough

            val ttc = if (reliable && closingMps >= 0.25f) {
                ((regionDistMm!! / 1000f) / closingMps).coerceIn(0.1f, 20f)
            } else null

            val qualityLabel = when {
                !reliable -> "Unassociated"
                tofSummary?.hasPerZoneStatus == true -> "Valid (ST status)"
                else -> "Unknown quality (legacy)"
            }

            det.copy(
                associatedDistanceMm = if (reliable) regionDistMm else null,
                distanceCertain = reliable,
                rangeConfidence = if (reliable) (if (tofSummary?.hasPerZoneStatus == true) 0.85f else 0.45f) else 0f,
                rangeQualityLabel = qualityLabel,
                closingSpeedMps = if (reliable && closingMps > 0.1f) closingMps else null,
                timeToCollisionSec = ttc
            )
        }

        // Grade ALL 3 regions independently BEFORE selecting the winning hazard (prevents WARNING from hiding CRITICAL)
        val critMm = thresholdsCm.criticalCm * 10
        val warnMm = thresholdsCm.warningCm * 10
        val awareMm = thresholdsCm.awarenessCm * 10
        val warnExitMm = warnMm + HYSTERESIS_MM
        val critExitMm = critMm + HYSTERESIS_MM

        val candidates: List<GradedCandidate> = if (tofFresh) {
            listOfNotNull(
                tofSummary!!.centreMinMm?.let { gradeRegion(RelativeDirection.CENTRE, it, tofSummary.centreClosingSpeedMps, critMm, warnMm, awareMm, critExitMm, warnExitMm) },
                tofSummary.leftMinMm?.let { gradeRegion(RelativeDirection.LEFT, it, tofSummary.leftClosingSpeedMps, critMm, warnMm, awareMm, critExitMm, warnExitMm) },
                tofSummary.rightMinMm?.let { gradeRegion(RelativeDirection.RIGHT, it, tofSummary.rightClosingSpeedMps, critMm, warnMm, awareMm, critExitMm, warnExitMm) }
            )
        } else emptyList()

        val winner = candidates
            .filter { it.risk != ObstacleRiskLevel.NONE }
            .sortedWith(
                compareByDescending<GradedCandidate> { riskRank(it.risk) }
                    .thenBy { it.effectiveDistMm }
            )
            .firstOrNull()

        val suppressed = candidates
            .filter { it != winner && it.risk != ObstacleRiskLevel.NONE }
            .map { "${it.direction.name}:${it.risk.name}@${it.distMm}mm" }

        val hazard = if (winner != null) {
            previousRiskLevel = winner.risk
            previousDirection = winner.direction
            val matchingDet = associatedDetections
                .filter { it.direction == winner.direction && it.distanceCertain }
                .maxByOrNull { it.confidence }

            val directionReliable = !rapidHeadTurn
            val message = formatHazardMessage(
                risk = winner.risk,
                direction = winner.direction,
                directionReliable = directionReliable,
                matchedObject = matchingDet?.label,
                distanceMm = winner.distMm,
                distanceReliable = matchingDet != null && directionReliable,
                closingSpeedMps = winner.closingMps,
                ttcSec = winner.ttcSec,
                verbosity = verbosity
            )

            val priority = when (winner.risk) {
                ObstacleRiskLevel.CRITICAL -> AudioPriority.P0_CRITICAL
                ObstacleRiskLevel.WARNING -> AudioPriority.P1_OBSTACLE_WARNING
                ObstacleRiskLevel.AWARENESS -> AudioPriority.P4_STATUS
                ObstacleRiskLevel.NONE -> AudioPriority.P4_STATUS
            }

            // Corridor relevance: CENTRE is relevant; approaching side obstacles are relevant;
            // stationary distant side AWARENESS is marked non-corridor so calm speech suppresses it.
            val corridorRelevant = winner.direction == RelativeDirection.CENTRE ||
                winner.risk != ObstacleRiskLevel.AWARENESS ||
                winner.closingMps >= 0.25f

            val assocReason = when {
                rapidHeadTurn -> "rapid_head_turn_side_withheld"
                matchingDet != null -> "region_heuristic_matched_${matchingDet.label}"
                else -> "tof_independent_depth"
            }

            ObstacleHazard(
                riskLevel = winner.risk,
                direction = if (directionReliable) winner.direction else null,
                objectLabel = matchingDet?.label,
                distanceMm = winner.distMm,
                distanceReliable = matchingDet != null && directionReliable,
                closingSpeedMps = winner.closingMps.takeIf { it >= 0.25f },
                timeToCollisionSec = winner.ttcSec,
                spokenMessage = message,
                priority = priority,
                sourceProvenance = tofSummary!!.provenance,
                timestampElapsedMs = nowElapsedMs,
                trackId = matchingDet?.trackId,
                associationReason = assocReason,
                suppressedCandidates = suppressed,
                isCorridorRelevant = corridorRelevant,
                rangeConfidence = matchingDet?.rangeConfidence ?: if (tofSummary.hasPerZoneStatus) 0.7f else 0.4f
            )
        } else {
            previousRiskLevel = ObstacleRiskLevel.NONE
            previousDirection = null
            buildCameraOnlyHazard(associatedDetections, cameraProvenance, nowElapsedMs, rapidHeadTurn)
        }

        return associatedDetections to hazard
    }

    /**
     * Candidate calibrated 2D zone-projection fusion (shadow mode only; never produces live audio
     * unless explicitly enabled after physical verification). Removes the CENTRE FOV bypass and
     * checks both X and Y overlap against valid 8x8 zones, abstaining on ambiguous multi-object overlap.
     */
    fun evaluateCalibratedShadow(
        detections: List<DetectionResult>,
        tofFrame: TofFrame?,
        calibration: CameraToTofCalibration,
        frameTimestampElapsedMs: Long
    ): Pair<List<DetectionResult>, String> {
        if (tofFrame == null) return detections to "shadow_no_tof"
        val timeGap = abs(frameTimestampElapsedMs - tofFrame.receivedAtElapsedMs)
        if (timeGap > calibration.timeSyncToleranceMs) return detections to "shadow_time_skew_${timeGap}ms"

        val halfW = ((calibration.tofHorizontalFovDeg / calibration.cameraHorizontalFovDeg) * 0.5f).coerceIn(0.15f, 0.5f)
        val halfH = ((calibration.tofVerticalFovDeg / calibration.cameraVerticalFovDeg) * 0.5f).coerceIn(0.15f, 0.5f)
        val minX = 0.5f - halfW + calibration.horizontalOffsetFraction
        val maxX = 0.5f + halfW + calibration.horizontalOffsetFraction
        val minY = 0.5f - halfH + calibration.verticalOffsetFraction
        val maxY = 0.5f + halfH + calibration.verticalOffsetFraction
        val cellW = (maxX - minX) / tofFrame.columns
        val cellH = (maxY - minY) / tofFrame.rows

        val results = detections.map { det ->
            val box = det.boundingBoxNormalized
            val overlappingZones = mutableListOf<Pair<Int, Int>>() // (zoneIdx, distMm)
            for (r in 0 until tofFrame.rows) {
                for (c in 0 until tofFrame.columns) {
                    val mappedR = if (calibration.zoneMapping.flipVertical) tofFrame.rows - 1 - r else r
                    val mappedC = if (calibration.zoneMapping.flipHorizontal) tofFrame.columns - 1 - c else c
                    val idx = mappedR * tofFrame.columns + mappedC
                    if (!tofFrame.isZoneValid(idx)) continue
                    val zx = minX + (c + 0.5f) * cellW
                    val zy = minY + (r + 0.5f) * cellH
                    if (zx in box.left..box.right && zy in box.top..box.bottom) {
                        overlappingZones.add(idx to tofFrame.distancesMm[idx])
                    }
                }
            }
            val competing = detections.any { other ->
                other !== det &&
                    android.graphics.RectF.intersects(other.boundingBoxNormalized, box)
            }
            val sortedDepths = overlappingZones.map { it.second }.sorted()
            val coherent = sortedDepths.isNotEmpty() && (sortedDepths.last() - sortedDepths.first()) <= 400
            if (!competing && coherent) {
                val medianMm = sortedDepths[sortedDepths.size / 2]
                det.copy(
                    associatedDistanceMm = medianMm,
                    distanceCertain = true,
                    associatedZones = overlappingZones.map { it.first },
                    rangeConfidence = if (tofFrame.hasPerZoneStatus) 0.9f else 0.5f,
                    rangeQualityLabel = "Shadow 2D projection (${overlappingZones.size} zones)"
                )
            } else {
                val why = if (competing) "ambiguous_overlap" else if (sortedDepths.isEmpty()) "outside_tof_projection" else "incoherent_depth_spread"
                det.copy(
                    associatedDistanceMm = null,
                    distanceCertain = false,
                    associatedZones = overlappingZones.map { it.first },
                    rangeConfidence = 0f,
                    rangeQualityLabel = "Shadow abstained ($why)"
                )
            }
        }
        val matchedCount = results.count { it.distanceCertain }
        return results to "shadow_2d_matched=$matchedCount/${results.size}"
    }

    private fun gradeRegion(
        direction: RelativeDirection,
        distMm: Int,
        closingMps: Float,
        critMm: Int,
        warnMm: Int,
        awareMm: Int,
        critExitMm: Int,
        warnExitMm: Int
    ): GradedCandidate {
        val effectiveDist = distMm - (closingMps.coerceAtLeast(0f) * 350f).toInt()
        val ttcSec = if (closingMps >= 0.25f) ((distMm / 1000f) / closingMps).coerceIn(0.1f, 20f) else null
        val dynamicCritical = (ttcSec != null && ttcSec <= 1.2f && distMm <= warnMm + 300) ||
            (closingMps >= 1.6f && distMm <= warnMm)
        val dynamicWarning = ttcSec != null && ttcSec <= 2.2f && distMm <= awareMm

        val risk = when {
            distMm < critMm ||
                dynamicCritical ||
                (previousRiskLevel == ObstacleRiskLevel.CRITICAL && previousDirection == direction && distMm < critExitMm) ->
                ObstacleRiskLevel.CRITICAL
            distMm < warnMm ||
                dynamicWarning ||
                (previousRiskLevel == ObstacleRiskLevel.WARNING && previousDirection == direction && distMm < warnExitMm) ->
                ObstacleRiskLevel.WARNING
            distMm < awareMm ->
                ObstacleRiskLevel.AWARENESS
            else -> ObstacleRiskLevel.NONE
        }
        return GradedCandidate(direction, distMm, closingMps, ttcSec, effectiveDist, risk)
    }

    private fun buildCameraOnlyHazard(
        detections: List<DetectionResult>,
        cameraProvenance: DataProvenance,
        nowElapsedMs: Long,
        rapidHeadTurn: Boolean
    ): ObstacleHazard? {
        val prioritized = detections
            .sortedWith(
                compareByDescending<DetectionResult> { it.boxExpansionRatePerSec >= 0.35f }
                    .thenByDescending { it.label in PRIORITY_CLASSES }
                    .thenByDescending { it.direction == RelativeDirection.CENTRE }
                    .thenByDescending { it.confidence }
            )
            .firstOrNull() ?: return null

        val prettyLabel = prioritized.label.replaceFirstChar { it.uppercase() }
        val fastApproach = prioritized.boxExpansionRatePerSec >= 0.40f &&
            (prioritized.boundingBoxNormalized.width() * prioritized.boundingBoxNormalized.height()) >= 0.08f
        val sideText = if (rapidHeadTurn) "nearby" else prioritized.direction.spokenLabel
        val msg = if (fastApproach) {
            "Caution. $prettyLabel approaching $sideText."
        } else {
            "$prettyLabel $sideText."
        }
        return ObstacleHazard(
            riskLevel = if (fastApproach) ObstacleRiskLevel.WARNING else ObstacleRiskLevel.AWARENESS,
            direction = if (rapidHeadTurn) null else prioritized.direction,
            objectLabel = prioritized.label,
            distanceMm = null,
            distanceReliable = false,
            spokenMessage = msg,
            priority = if (fastApproach) AudioPriority.P1_OBSTACLE_WARNING else AudioPriority.P4_STATUS,
            sourceProvenance = cameraProvenance,
            timestampElapsedMs = nowElapsedMs,
            trackId = prioritized.trackId,
            associationReason = "camera_only_no_fresh_tof",
            isCorridorRelevant = prioritized.direction == RelativeDirection.CENTRE || fastApproach
        )
    }

    private fun formatHazardMessage(
        risk: ObstacleRiskLevel,
        direction: RelativeDirection,
        directionReliable: Boolean,
        matchedObject: String?,
        distanceMm: Int,
        distanceReliable: Boolean,
        closingSpeedMps: Float,
        ttcSec: Float?,
        verbosity: WarningVerbosity
    ): String {
        val metres = distanceMm / 1000.0
        val distText = String.format(Locale.US, "%.1f metres", metres)
        val objPretty = matchedObject?.replaceFirstChar { it.uppercase() }
        val sidePhrase = if (directionReliable) direction.spokenLabel else "nearby"
        val fastApproach = closingSpeedMps >= 0.85f || (ttcSec != null && ttcSec <= 1.5f)

        // SV-13: concise mode includes reliable metres, omits side when head-turn makes side uncertain
        if (verbosity == WarningVerbosity.CONCISE) {
            val labelWithDist = if (objPretty != null && distanceReliable) {
                "$objPretty $distText"
            } else {
                objPretty ?: "Obstacle"
            }
            return when (risk) {
                ObstacleRiskLevel.CRITICAL -> "Stop. $labelWithDist $sidePhrase."
                ObstacleRiskLevel.WARNING -> "Caution. $labelWithDist $sidePhrase."
                ObstacleRiskLevel.AWARENESS -> "$labelWithDist $sidePhrase."
                ObstacleRiskLevel.NONE -> ""
            }
        }

        val approachSuffix = if (fastApproach && objPretty != null) " Approaching." else ""
        return when (risk) {
            ObstacleRiskLevel.CRITICAL -> {
                if (objPretty != null && distanceReliable) {
                    "Stop. $objPretty very close $sidePhrase.$approachSuffix"
                } else {
                    "Stop. Obstacle very close $sidePhrase."
                }
            }
            ObstacleRiskLevel.WARNING -> {
                if (objPretty != null && distanceReliable) {
                    "Caution. $objPretty approximately $distText $sidePhrase.$approachSuffix"
                } else if (fastApproach) {
                    "Caution. Approaching obstacle $sidePhrase."
                } else {
                    "Caution. Obstacle $sidePhrase."
                }
            }
            ObstacleRiskLevel.AWARENESS -> {
                if (objPretty != null && distanceReliable) {
                    "$objPretty approximately $distText $sidePhrase."
                } else {
                    "Obstacle $sidePhrase."
                }
            }
            ObstacleRiskLevel.NONE -> ""
        }
    }

    private fun riskRank(r: ObstacleRiskLevel): Int = when (r) {
        ObstacleRiskLevel.NONE -> 0
        ObstacleRiskLevel.AWARENESS -> 1
        ObstacleRiskLevel.WARNING -> 2
        ObstacleRiskLevel.CRITICAL -> 3
    }

    private fun regionDistanceFor(summary: TofRegionSummary, direction: RelativeDirection): Int? =
        when (direction) {
            RelativeDirection.LEFT -> summary.leftMinMm
            RelativeDirection.CENTRE -> summary.centreMinMm
            RelativeDirection.RIGHT -> summary.rightMinMm
        }

    private fun regionClosingSpeedFor(summary: TofRegionSummary, direction: RelativeDirection): Float =
        when (direction) {
            RelativeDirection.LEFT -> summary.leftClosingSpeedMps
            RelativeDirection.CENTRE -> summary.centreClosingSpeedMps
            RelativeDirection.RIGHT -> summary.rightClosingSpeedMps
        }

    companion object {
        private const val HYSTERESIS_MM = 150
        private const val MAX_STABLE_HEAD_YAW_RATE_DPS = 120f
        val PRIORITY_CLASSES = setOf(
            "person", "car", "bus", "truck", "motorcycle", "bicycle",
            "dog", "chair", "bench", "dining table", "stop sign", "traffic light"
        )
    }
}
