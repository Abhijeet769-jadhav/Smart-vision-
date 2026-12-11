package com.smartvision.app.ai

import android.os.SystemClock
import com.smartvision.app.core.config.DistanceThresholdsCm
import com.smartvision.app.core.config.WarningVerbosity
import com.smartvision.app.domain.models.AudioPriority
import com.smartvision.app.domain.models.DataProvenance
import com.smartvision.app.domain.models.DetectionResult
import com.smartvision.app.domain.models.ImuSample
import com.smartvision.app.domain.models.ObstacleHazard
import com.smartvision.app.domain.models.ObstacleRiskLevel
import com.smartvision.app.domain.models.RelativeDirection
import com.smartvision.app.domain.models.TofRegionSummary
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Combines YOLO detections, VL53L5CX region distances, and LSM6DS0 motion state
 * into conservative obstacle risk evaluations.
 *
 * Safety invariants:
 * 1. Never assign the nearest ToF reading to every detected object.
 * 2. If camera-ToF association is uncertain (stale ToF, rapid head rotation, multi-object ambiguity),
 *    fall back to generic proximity or direction-only announcements without specific metres.
 * 3. Independent ToF proximity alerts trigger even when AI model is missing or detects nothing.
 * 4. Never emit "path is safe" or "clear ahead".
 */
@Singleton
class ObstacleAnalyzer @Inject constructor() {

    private var previousRiskLevel: ObstacleRiskLevel = ObstacleRiskLevel.NONE
    private var previousDirection: RelativeDirection? = null

    fun resetHysteresis() {
        previousRiskLevel = ObstacleRiskLevel.NONE
        previousDirection = null
    }

    fun associateAndAnalyze(
        detections: List<DetectionResult>,
        tofSummary: TofRegionSummary?,
        imuSample: ImuSample?,
        thresholdsCm: DistanceThresholdsCm,
        cameraProvenance: DataProvenance,
        verbosity: WarningVerbosity = WarningVerbosity.DETAILED,
        nowElapsedMs: Long = SystemClock.elapsedRealtime()
    ): Pair<List<DetectionResult>, ObstacleHazard?> {
        val rapidHeadTurn = imuSample != null && abs(imuSample.gyroZ) > MAX_STABLE_HEAD_YAW_RATE_DPS
        val tofFresh = tofSummary != null && tofSummary.isFresh && tofSummary.validZoneCount > 0

        // 1. Associate detections with directional ToF zones conservatively
        val associatedDetections = detections.map { det ->
            val regionDistMm = if (tofFresh) regionDistanceFor(tofSummary!!, det.direction) else null
            val sameDirCount = detections.count { it.direction == det.direction }
            val boxLargeEnough = (det.boundingBoxNormalized.width() * det.boundingBoxNormalized.height()) >= 0.025f
            val reliable = tofFresh &&
                !rapidHeadTurn &&
                regionDistMm != null &&
                regionDistMm <= thresholdsCm.awarenessCm * 10 + 500 &&
                sameDirCount == 1 &&
                boxLargeEnough

            det.copy(
                associatedDistanceMm = if (reliable) regionDistMm else null,
                distanceCertain = reliable
            )
        }

        // 2. Find closest independent ToF hazard across Left / Centre / Right
        val closestToF: Pair<RelativeDirection, Int>? = if (tofFresh) {
            listOfNotNull(
                tofSummary!!.centreMinMm?.let { RelativeDirection.CENTRE to it },
                tofSummary.leftMinMm?.let { RelativeDirection.LEFT to it },
                tofSummary.rightMinMm?.let { RelativeDirection.RIGHT to it }
            ).minByOrNull { it.second }
        } else null

        val critMm = thresholdsCm.criticalCm * 10
        val warnMm = thresholdsCm.warningCm * 10
        val awareMm = thresholdsCm.awarenessCm * 10

        // Apply hysteresis on exit from WARNING/CRITICAL
        val warnExitMm = warnMm + HYSTERESIS_MM
        val critExitMm = critMm + HYSTERESIS_MM

        val hazard = if (closestToF != null) {
            val (dir, distMm) = closestToF
            val risk = when {
                distMm < critMm || (previousRiskLevel == ObstacleRiskLevel.CRITICAL && previousDirection == dir && distMm < critExitMm) ->
                    ObstacleRiskLevel.CRITICAL
                distMm < warnMm || (previousRiskLevel == ObstacleRiskLevel.WARNING && previousDirection == dir && distMm < warnExitMm) ->
                    ObstacleRiskLevel.WARNING
                distMm < awareMm ->
                    ObstacleRiskLevel.AWARENESS
                else -> ObstacleRiskLevel.NONE
            }

            if (risk == ObstacleRiskLevel.NONE) {
                previousRiskLevel = ObstacleRiskLevel.NONE
                previousDirection = null
                buildCameraOnlyAwareness(associatedDetections, cameraProvenance, nowElapsedMs)
            } else {
                previousRiskLevel = risk
                previousDirection = dir
                val matchingDet = associatedDetections
                    .filter { it.direction == dir && it.distanceCertain }
                    .maxByOrNull { it.confidence }

                val provenance = if (tofSummary!!.provenance == DataProvenance.REAL_HARDWARE) {
                    DataProvenance.REAL_HARDWARE
                } else {
                    tofSummary.provenance
                }

                val message = formatHazardMessage(
                    risk = risk,
                    direction = dir,
                    matchedObject = matchingDet?.label,
                    distanceMm = distMm,
                    distanceReliable = matchingDet != null && !rapidHeadTurn,
                    verbosity = verbosity
                )

                val priority = when (risk) {
                    ObstacleRiskLevel.CRITICAL -> AudioPriority.P0_CRITICAL
                    ObstacleRiskLevel.WARNING -> AudioPriority.P1_OBSTACLE_WARNING
                    ObstacleRiskLevel.AWARENESS -> AudioPriority.P3_OBJECT_AWARENESS
                    ObstacleRiskLevel.NONE -> AudioPriority.P4_STATUS
                }

                ObstacleHazard(
                    riskLevel = risk,
                    direction = dir,
                    objectLabel = matchingDet?.label,
                    distanceMm = distMm,
                    distanceReliable = matchingDet != null && !rapidHeadTurn,
                    spokenMessage = message,
                    priority = priority,
                    sourceProvenance = provenance,
                    timestampElapsedMs = nowElapsedMs
                )
            }
        } else {
            previousRiskLevel = ObstacleRiskLevel.NONE
            previousDirection = null
            buildCameraOnlyAwareness(associatedDetections, cameraProvenance, nowElapsedMs)
        }

        return associatedDetections to hazard
    }

    private fun buildCameraOnlyAwareness(
        detections: List<DetectionResult>,
        cameraProvenance: DataProvenance,
        nowElapsedMs: Long
    ): ObstacleHazard? {
        val prioritized = detections
            .sortedWith(
                compareByDescending<DetectionResult> { it.label in PRIORITY_CLASSES }
                    .thenByDescending { it.direction == RelativeDirection.CENTRE }
                    .thenByDescending { it.confidence }
            )
            .firstOrNull() ?: return null

        val prettyLabel = prioritized.label.replaceFirstChar { it.uppercase() }
        val msg = "$prettyLabel ${prioritized.direction.spokenLabel}."
        return ObstacleHazard(
            riskLevel = ObstacleRiskLevel.AWARENESS,
            direction = prioritized.direction,
            objectLabel = prioritized.label,
            distanceMm = null,
            distanceReliable = false,
            spokenMessage = msg,
            priority = AudioPriority.P3_OBJECT_AWARENESS,
            sourceProvenance = cameraProvenance,
            timestampElapsedMs = nowElapsedMs
        )
    }

    private fun formatHazardMessage(
        risk: ObstacleRiskLevel,
        direction: RelativeDirection,
        matchedObject: String?,
        distanceMm: Int,
        distanceReliable: Boolean,
        verbosity: WarningVerbosity
    ): String {
        val metres = distanceMm / 1000.0
        val distText = String.format(Locale.US, "%.1f metres", metres)
        val objPretty = matchedObject?.replaceFirstChar { it.uppercase() }

        if (verbosity == WarningVerbosity.CONCISE) {
            return when (risk) {
                ObstacleRiskLevel.CRITICAL -> "Stop. ${objPretty ?: "Obstacle"} ${direction.spokenLabel}."
                ObstacleRiskLevel.WARNING -> "Caution. ${objPretty ?: "Obstacle"} ${direction.spokenLabel}."
                ObstacleRiskLevel.AWARENESS -> "${objPretty ?: "Obstacle"} ${direction.spokenLabel}."
                ObstacleRiskLevel.NONE -> ""
            }
        }

        return when (risk) {
            ObstacleRiskLevel.CRITICAL -> {
                if (objPretty != null && distanceReliable) {
                    "Stop. $objPretty very close ${direction.spokenLabel}."
                } else {
                    "Stop. Obstacle very close ${direction.spokenLabel}."
                }
            }
            ObstacleRiskLevel.WARNING -> {
                if (objPretty != null && distanceReliable) {
                    "Caution. $objPretty approximately $distText ${direction.spokenLabel}."
                } else {
                    "Caution. Obstacle ${direction.spokenLabel}."
                }
            }
            ObstacleRiskLevel.AWARENESS -> {
                if (objPretty != null && distanceReliable) {
                    "$objPretty approximately $distText ${direction.spokenLabel}."
                } else {
                    "Obstacle ${direction.spokenLabel}."
                }
            }
            ObstacleRiskLevel.NONE -> ""
        }
    }

    private fun regionDistanceFor(summary: TofRegionSummary, direction: RelativeDirection): Int? =
        when (direction) {
            RelativeDirection.LEFT -> summary.leftMinMm
            RelativeDirection.CENTRE -> summary.centreMinMm
            RelativeDirection.RIGHT -> summary.rightMinMm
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
