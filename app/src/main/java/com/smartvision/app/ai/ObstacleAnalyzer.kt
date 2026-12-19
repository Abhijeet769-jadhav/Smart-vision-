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
import com.smartvision.app.domain.models.TofRegionSummary
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Calibrated spatial-temporal sensor fusion and dynamic risk assessment engine:
 * - Aligns ByteTrack detections, VL53L5CX directional distances + closing speeds, and Madgwick IMU motion.
 * - Dynamically escalates obstacle risk when relative closing speed yields low Time-To-Collision (TTC).
 * - Never assigns nearest ToF distances blindly to all objects and never claims a walking path is safe.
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

        // Spatial FOV ratio guard: VL53L5CX covers ~45 deg within camera's ~62 deg horizontal FOV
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

            val ttc = if (reliable && regionDistMm != null && closingMps >= 0.25f) {
                ((regionDistMm / 1000f) / closingMps).coerceIn(0.1f, 20f)
            } else null

            det.copy(
                associatedDistanceMm = if (reliable) regionDistMm else null,
                distanceCertain = reliable,
                closingSpeedMps = if (reliable && closingMps > 0.1f) closingMps else null,
                timeToCollisionSec = ttc
            )
        }

        // Dynamic Risk Assessment across Left / Centre / Right independent ToF zones
        val closestToF: Triple<RelativeDirection, Int, Float>? = if (tofFresh) {
            listOfNotNull(
                tofSummary!!.centreMinMm?.let { Triple(RelativeDirection.CENTRE, it, tofSummary.centreClosingSpeedMps) },
                tofSummary.leftMinMm?.let { Triple(RelativeDirection.LEFT, it, tofSummary.leftClosingSpeedMps) },
                tofSummary.rightMinMm?.let { Triple(RelativeDirection.RIGHT, it, tofSummary.rightClosingSpeedMps) }
            ).minByOrNull { (_, distMm, speedMps) ->
                // Prioritize closer distance, shifted earlier when closing rapidly
                val effectiveDist = distMm - (speedMps.coerceAtLeast(0f) * 350f).toInt()
                effectiveDist
            }
        } else null

        val critMm = thresholdsCm.criticalCm * 10
        val warnMm = thresholdsCm.warningCm * 10
        val awareMm = thresholdsCm.awarenessCm * 10
        val warnExitMm = warnMm + HYSTERESIS_MM
        val critExitMm = critMm + HYSTERESIS_MM

        val hazard = if (closestToF != null) {
            val (dir, distMm, closingMps) = closestToF
            val ttcSec = if (closingMps >= 0.25f) ((distMm / 1000f) / closingMps).coerceIn(0.1f, 20f) else null

            // Dynamic escalation when closing speed creates low Time-To-Collision
            val dynamicCritical = (ttcSec != null && ttcSec <= 1.2f && distMm <= warnMm + 300) ||
                (closingMps >= 1.6f && distMm <= warnMm)
            val dynamicWarning = (ttcSec != null && ttcSec <= 2.2f && distMm <= awareMm)

            val risk = when {
                distMm < critMm ||
                    dynamicCritical ||
                    (previousRiskLevel == ObstacleRiskLevel.CRITICAL && previousDirection == dir && distMm < critExitMm) ->
                    ObstacleRiskLevel.CRITICAL
                distMm < warnMm ||
                    dynamicWarning ||
                    (previousRiskLevel == ObstacleRiskLevel.WARNING && previousDirection == dir && distMm < warnExitMm) ->
                    ObstacleRiskLevel.WARNING
                distMm < awareMm ->
                    ObstacleRiskLevel.AWARENESS
                else -> ObstacleRiskLevel.NONE
            }

            if (risk == ObstacleRiskLevel.NONE) {
                previousRiskLevel = ObstacleRiskLevel.NONE
                previousDirection = null
                buildCameraOnlyHazard(associatedDetections, cameraProvenance, nowElapsedMs)
            } else {
                previousRiskLevel = risk
                previousDirection = dir
                val matchingDet = associatedDetections
                    .filter { it.direction == dir && it.distanceCertain }
                    .maxByOrNull { it.confidence }

                val message = formatHazardMessage(
                    risk = risk,
                    direction = dir,
                    matchedObject = matchingDet?.label,
                    distanceMm = distMm,
                    distanceReliable = matchingDet != null && !rapidHeadTurn,
                    closingSpeedMps = closingMps,
                    ttcSec = ttcSec,
                    verbosity = verbosity
                )

                val priority = when (risk) {
                    ObstacleRiskLevel.CRITICAL -> AudioPriority.P0_CRITICAL
                    ObstacleRiskLevel.WARNING -> AudioPriority.P1_OBSTACLE_WARNING
                    ObstacleRiskLevel.AWARENESS -> AudioPriority.P4_STATUS
                    ObstacleRiskLevel.NONE -> AudioPriority.P4_STATUS
                }

                ObstacleHazard(
                    riskLevel = risk,
                    direction = dir,
                    objectLabel = matchingDet?.label,
                    distanceMm = distMm,
                    distanceReliable = matchingDet != null && !rapidHeadTurn,
                    closingSpeedMps = closingMps.takeIf { it >= 0.25f },
                    timeToCollisionSec = ttcSec,
                    spokenMessage = message,
                    priority = priority,
                    sourceProvenance = tofSummary!!.provenance,
                    timestampElapsedMs = nowElapsedMs
                )
            }
        } else {
            previousRiskLevel = ObstacleRiskLevel.NONE
            previousDirection = null
            buildCameraOnlyHazard(associatedDetections, cameraProvenance, nowElapsedMs)
        }

        return associatedDetections to hazard
    }

    private fun buildCameraOnlyHazard(
        detections: List<DetectionResult>,
        cameraProvenance: DataProvenance,
        nowElapsedMs: Long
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
        val msg = if (fastApproach) {
            "Caution. $prettyLabel approaching ${prioritized.direction.spokenLabel}."
        } else {
            "$prettyLabel ${prioritized.direction.spokenLabel}."
        }
        return ObstacleHazard(
            riskLevel = if (fastApproach) ObstacleRiskLevel.WARNING else ObstacleRiskLevel.AWARENESS,
            direction = prioritized.direction,
            objectLabel = prioritized.label,
            distanceMm = null,
            distanceReliable = false,
            spokenMessage = msg,
            priority = if (fastApproach) AudioPriority.P1_OBSTACLE_WARNING else AudioPriority.P4_STATUS,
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
        closingSpeedMps: Float,
        ttcSec: Float?,
        verbosity: WarningVerbosity
    ): String {
        val metres = distanceMm / 1000.0
        val distText = String.format(Locale.US, "%.1f metres", metres)
        val objPretty = matchedObject?.replaceFirstChar { it.uppercase() }
        val fastApproach = closingSpeedMps >= 0.85f || (ttcSec != null && ttcSec <= 1.5f)

        // SV-13 fix: include reliable distance in metres in CONCISE mode while keeping
        // phrasing short and withholding numeric distance when unreliably associated.
        if (verbosity == WarningVerbosity.CONCISE) {
            val labelWithDist = if (objPretty != null && distanceReliable) {
                "$objPretty $distText"
            } else {
                objPretty ?: "Obstacle"
            }
            return when (risk) {
                ObstacleRiskLevel.CRITICAL -> "Stop. $labelWithDist ${direction.spokenLabel}."
                ObstacleRiskLevel.WARNING -> "Caution. $labelWithDist ${direction.spokenLabel}."
                ObstacleRiskLevel.AWARENESS -> "$labelWithDist ${direction.spokenLabel}."
                ObstacleRiskLevel.NONE -> ""
            }
        }

        val approachSuffix = if (fastApproach && objPretty != null) " Approaching." else ""
        return when (risk) {
            ObstacleRiskLevel.CRITICAL -> {
                if (objPretty != null && distanceReliable) {
                    "Stop. $objPretty very close ${direction.spokenLabel}.$approachSuffix"
                } else {
                    "Stop. Obstacle very close ${direction.spokenLabel}."
                }
            }
            ObstacleRiskLevel.WARNING -> {
                if (objPretty != null && distanceReliable) {
                    "Caution. $objPretty approximately $distText ${direction.spokenLabel}.$approachSuffix"
                } else if (fastApproach) {
                    "Caution. Approaching obstacle ${direction.spokenLabel}."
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
