package com.smartvision.app.connectivity

import android.os.SystemClock
import com.smartvision.app.core.config.TofZoneMappingConfig
import com.smartvision.app.domain.models.SensorHealthStatus
import com.smartvision.app.domain.models.TofFrame
import com.smartvision.app.domain.models.TofRegionSummary
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Processes VL53L5CX 8x8 distance frames:
 * - Filters invalid zones and isolated single-zone spikes
 * - Applies configurable left/centre/right mapping and orientation flips
 * - Applies Adaptive EMA smoothing (responsive on rapid approach, steady when stationary)
 * - Estimates relative closing speed (m/s) and Time-To-Collision (TTC)
 */
class TofProcessor(
    private val staleThresholdMs: Long = 2_000L,
    private val minAlpha: Float = 0.28f,
    private val maxAlpha: Float = 0.85f,
    private val maxMissingRegionFrames: Int = 3
) {
    private var emaLeftMm: Float? = null
    private var emaCentreMm: Float? = null
    private var emaRightMm: Float? = null

    private var missingLeftFrames: Int = 0
    private var missingCentreFrames: Int = 0
    private var missingRightFrames: Int = 0

    private var prevTimestampMs: Long? = null
    private var prevLeftMm: Float? = null
    private var prevCentreMm: Float? = null
    private var prevRightMm: Float? = null

    private var smoothLeftSpeed: Float = 0f
    private var smoothCentreSpeed: Float = 0f
    private var smoothRightSpeed: Float = 0f

    fun reset() {
        emaLeftMm = null
        emaCentreMm = null
        emaRightMm = null
        missingLeftFrames = 0
        missingCentreFrames = 0
        missingRightFrames = 0
        prevTimestampMs = null
        prevLeftMm = null
        prevCentreMm = null
        prevRightMm = null
        smoothLeftSpeed = 0f
        smoothCentreSpeed = 0f
        smoothRightSpeed = 0f
    }

    fun summarize(
        frame: TofFrame,
        mapping: TofZoneMappingConfig = TofZoneMappingConfig(),
        nowElapsedMs: Long = SystemClock.elapsedRealtime()
    ): TofRegionSummary {
        val isFresh = (nowElapsedMs - frame.receivedAtElapsedMs) <= staleThresholdMs &&
            frame.sensorStatus == SensorHealthStatus.OK

        val validValues = mutableListOf<Int>()
        val leftValues = mutableListOf<Int>()
        val centreValues = mutableListOf<Int>()
        val rightValues = mutableListOf<Int>()

        for (r in 0 until frame.rows) {
            for (c in 0 until frame.columns) {
                val mappedRow = if (mapping.flipVertical) (frame.rows - 1 - r) else r
                val mappedCol = if (mapping.flipHorizontal) (frame.columns - 1 - c) else c
                val idx = mappedRow * frame.columns + mappedCol
                if (!frame.isZoneValid(idx)) continue

                val dist = frame.distancesMm[idx]
                validValues.add(dist)
                when (c) {
                    in mapping.leftCols -> leftValues.add(dist)
                    in mapping.centreCols -> centreValues.add(dist)
                    in mapping.rightCols -> rightValues.add(dist)
                }
            }
        }

        val leftFiltered = robustRegionMin(leftValues)
        val centreFiltered = robustRegionMin(centreValues)
        val rightFiltered = robustRegionMin(rightValues)

        // SV-02 fix: expire regional EMA & closing speed when a region is completely invalid
        // for maxMissingRegionFrames consecutive frames so vanished obstacles do not persist.
        if (leftFiltered == null) {
            missingLeftFrames++
            if (missingLeftFrames >= maxMissingRegionFrames) {
                emaLeftMm = null
                prevLeftMm = null
                smoothLeftSpeed = 0f
            }
        } else {
            missingLeftFrames = 0
            emaLeftMm = adaptiveSmooth(emaLeftMm, leftFiltered)
        }
        if (centreFiltered == null) {
            missingCentreFrames++
            if (missingCentreFrames >= maxMissingRegionFrames) {
                emaCentreMm = null
                prevCentreMm = null
                smoothCentreSpeed = 0f
            }
        } else {
            missingCentreFrames = 0
            emaCentreMm = adaptiveSmooth(emaCentreMm, centreFiltered)
        }
        if (rightFiltered == null) {
            missingRightFrames++
            if (missingRightFrames >= maxMissingRegionFrames) {
                emaRightMm = null
                prevRightMm = null
                smoothRightSpeed = 0f
            }
        } else {
            missingRightFrames = 0
            emaRightMm = adaptiveSmooth(emaRightMm, rightFiltered)
        }

        val sampleTime = frame.receivedAtElapsedMs
        val prevTs = prevTimestampMs
        if (prevTs != null && sampleTime > prevTs) {
            val dtSec = ((sampleTime - prevTs).coerceIn(30L, 1_500L)) / 1000f
            smoothLeftSpeed = updateClosingSpeed(prevLeftMm, emaLeftMm, dtSec, smoothLeftSpeed)
            smoothCentreSpeed = updateClosingSpeed(prevCentreMm, emaCentreMm, dtSec, smoothCentreSpeed)
            smoothRightSpeed = updateClosingSpeed(prevRightMm, emaRightMm, dtSec, smoothRightSpeed)
        }
        prevTimestampMs = sampleTime
        prevLeftMm = emaLeftMm
        prevCentreMm = emaCentreMm
        prevRightMm = emaRightMm

        val ttcLeft = computeTtc(emaLeftMm, smoothLeftSpeed)
        val ttcCentre = computeTtc(emaCentreMm, smoothCentreSpeed)
        val ttcRight = computeTtc(emaRightMm, smoothRightSpeed)
        val minTtc = listOfNotNull(ttcLeft, ttcCentre, ttcRight).minOrNull()
        val maxClosing = maxOf(smoothLeftSpeed, smoothCentreSpeed, smoothRightSpeed)

        return TofRegionSummary(
            minDistanceMm = validValues.minOrNull(),
            maxDistanceMm = validValues.maxOrNull(),
            averageDistanceMm = if (validValues.isNotEmpty()) validValues.average().roundToInt() else null,
            leftMinMm = emaLeftMm?.roundToInt(),
            centreMinMm = emaCentreMm?.roundToInt(),
            rightMinMm = emaRightMm?.roundToInt(),
            validZoneCount = validValues.size,
            totalZones = frame.rows * frame.columns,
            isFresh = isFresh,
            provenance = frame.provenance,
            leftClosingSpeedMps = smoothLeftSpeed,
            centreClosingSpeedMps = smoothCentreSpeed,
            rightClosingSpeedMps = smoothRightSpeed,
            maxClosingSpeedMps = maxClosing,
            minTimeToCollisionSec = minTtc,
            timestampElapsedMs = sampleTime
        )
    }

    /**
     * Rejects isolated single-zone spikes (> 35% jump from the second closest reading) when
     * at least 3 valid zones exist in the region.
     */
    internal fun robustRegionMin(values: List<Int>): Int? {
        if (values.isEmpty()) return null
        if (values.size < 3) return values.minOrNull()
        val sorted = values.sorted()
        val first = sorted[0]
        val second = sorted[1]
        return if (second - first > (second * 0.35f) && abs(second - first) > 250) {
            second
        } else {
            first
        }
    }

    /**
     * Adaptive Exponential Moving Average:
     * Uses higher gain on sudden close approaches and lower gain during small stationary fluctuations.
     */
    internal fun adaptiveSmooth(previous: Float?, raw: Int?): Float? {
        if (raw == null) return previous
        if (previous == null) return raw.toFloat()
        val delta = previous - raw.toFloat()
        val absDelta = abs(delta)
        val dynamicAlpha = when {
            delta > 120f -> maxAlpha // Fast approach: respond rapidly
            absDelta > 200f -> (minAlpha + maxAlpha) * 0.6f
            absDelta < 35f -> minAlpha
            else -> {
                val t = ((absDelta - 35f) / 165f).coerceIn(0f, 1f)
                minAlpha + t * (maxAlpha - minAlpha)
            }
        }
        return dynamicAlpha * raw.toFloat() + (1f - dynamicAlpha) * previous
    }

    private fun updateClosingSpeed(
        prevMm: Float?,
        currMm: Float?,
        dtSec: Float,
        prevSpeed: Float
    ): Float {
        if (prevMm == null || currMm == null || dtSec <= 0.01f) return prevSpeed * 0.7f
        val instantMps = ((prevMm - currMm) / 1000f) / dtSec
        val clamped = instantMps.coerceIn(-4.0f, 4.0f)
        return (0.4f * clamped + 0.6f * prevSpeed).let { if (abs(it) < 0.05f) 0f else it }
    }

    private fun computeTtc(distMm: Float?, closingSpeedMps: Float): Float? {
        if (distMm == null || closingSpeedMps < 0.25f) return null
        return ((distMm / 1000f) / closingSpeedMps).coerceIn(0.1f, 20f)
    }
}
