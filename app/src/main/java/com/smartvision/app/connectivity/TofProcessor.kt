package com.smartvision.app.connectivity

import android.os.SystemClock
import com.smartvision.app.core.config.TofZoneMappingConfig
import com.smartvision.app.domain.models.AcquisitionFreshness
import com.smartvision.app.domain.models.SensorHealthStatus
import com.smartvision.app.domain.models.TofFrame
import com.smartvision.app.domain.models.TofRegionSummary
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Processes VL53L5CX 8x8 distance frames:
 * - Filters invalid zones per ST UM2884 semantics (5 valid, 6/9 low-conf, 1 rejected)
 * - Logs rawNearestMm / secondNearestMm / spikeRejected without dropping unknown thin obstacles blindly
 * - Skips duplicate cached acquisitions so 10 Hz HTTP polling of 5 Hz depth never inflates speed/TTC
 * - Expires stale outputs even when streams stall completely via [expireIfStale]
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

    private var lastSummary: TofRegionSummary? = null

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
        lastSummary = null
    }

    fun expireIfStale(nowElapsedMs: Long = SystemClock.elapsedRealtime()): TofRegionSummary? {
        val current = lastSummary ?: return null
        if ((nowElapsedMs - current.timestampElapsedMs) > staleThresholdMs) {
            reset()
            return current.copy(
                leftMinMm = null,
                centreMinMm = null,
                rightMinMm = null,
                leftClosingSpeedMps = 0f,
                centreClosingSpeedMps = 0f,
                rightClosingSpeedMps = 0f,
                maxClosingSpeedMps = 0f,
                minTimeToCollisionSec = null,
                isFresh = false,
                acquisitionFreshness = AcquisitionFreshness.STALE
            )
        }
        return current
    }

    fun rawIndexForDisplay(row: Int, col: Int, mapping: TofZoneMappingConfig, rows: Int = 8, cols: Int = 8): Int {
        val mappedRow = if (mapping.flipVertical) (rows - 1 - row) else row
        val mappedCol = if (mapping.flipHorizontal) (cols - 1 - col) else col
        return mappedRow * cols + mappedCol
    }

    fun summarize(
        frame: TofFrame,
        mapping: TofZoneMappingConfig = TofZoneMappingConfig(),
        nowElapsedMs: Long = SystemClock.elapsedRealtime()
    ): TofRegionSummary {
        val isFresh = (nowElapsedMs - frame.receivedAtElapsedMs) <= staleThresholdMs &&
            frame.sensorStatus == SensorHealthStatus.OK

        // Reset filter & speed state cleanly across ESP32 reboot or major gap (> 1500 ms)
        val prevTsCheck = prevTimestampMs
        if (frame.rebootDetected || (prevTsCheck != null && (frame.receivedAtElapsedMs - prevTsCheck) > 1_500L)) {
            reset()
        }

        // Do not integrate confirmed duplicate cached samples into EMA, speed, TTC, or miss counts
        if (frame.isDuplicateAcquisition) {
            val cached = lastSummary
            if (cached != null) {
                return cached.copy(
                    isFresh = isFresh,
                    acquisitionFreshness = AcquisitionFreshness.DUPLICATE,
                    isDuplicateAcquisition = true
                )
            }
        }

        val validValues = mutableListOf<Int>()
        val leftValues = mutableListOf<Int>()
        val centreValues = mutableListOf<Int>()
        val rightValues = mutableListOf<Int>()

        for (r in 0 until frame.rows) {
            for (c in 0 until frame.columns) {
                val idx = rawIndexForDisplay(r, c, mapping, frame.rows, frame.columns)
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

        val sortedAll = validValues.sorted()
        val rawNearest = sortedAll.firstOrNull()
        val secondNearest = sortedAll.getOrNull(1)

        val leftFiltered = robustRegionMin(leftValues)
        val centreFiltered = robustRegionMin(centreValues)
        val rightFiltered = robustRegionMin(rightValues)
        val anySpikeRejected =
            (leftValues.isNotEmpty() && leftFiltered != leftValues.minOrNull()) ||
                (centreValues.isNotEmpty() && centreFiltered != centreValues.minOrNull()) ||
                (rightValues.isNotEmpty() && rightFiltered != rightValues.minOrNull())

        // SV-02 fix: expire regional EMA & closing speed after maxMissingRegionFrames invalid frames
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
        if (prevTs != null && sampleTime > prevTs && !frame.isDuplicateAcquisition) {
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
            timestampElapsedMs = sampleTime,
            rawNearestMm = rawNearest,
            secondNearestMm = secondNearest,
            spikeRejected = anySpikeRejected,
            hasPerZoneStatus = frame.hasPerZoneStatus,
            acquisitionFreshness = frame.acquisitionFreshness,
            isDuplicateAcquisition = frame.isDuplicateAcquisition
        ).also {
            lastSummary = it
        }
    }

    /**
     * Rejects isolated single-zone spikes (> 35% jump from the second closest reading) when
     * at least 3 valid zones exist in the region. Baseline preserved pending physical thin-pole study.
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

    internal fun adaptiveSmooth(previous: Float?, raw: Int?): Float? {
        if (raw == null) return previous
        if (previous == null) return raw.toFloat()
        val delta = previous - raw.toFloat()
        val absDelta = abs(delta)
        val dynamicAlpha = when {
            delta > 120f -> maxAlpha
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
