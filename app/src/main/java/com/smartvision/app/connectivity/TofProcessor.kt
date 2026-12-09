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
 * - Filters invalid zones and outliers
 * - Applies configurable left/centre/right column mapping and orientation flips
 * - Applies exponential moving average (EMA) smoothing per region
 * - Tracks data freshness
 */
class TofProcessor(
    private val staleThresholdMs: Long = 2_000L,
    private val smoothingAlpha: Float = 0.45f
) {
    private var emaLeftMm: Float? = null
    private var emaCentreMm: Float? = null
    private var emaRightMm: Float? = null

    fun reset() {
        emaLeftMm = null
        emaCentreMm = null
        emaRightMm = null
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

        emaLeftMm = smooth(emaLeftMm, leftFiltered)
        emaCentreMm = smooth(emaCentreMm, centreFiltered)
        emaRightMm = smooth(emaRightMm, rightFiltered)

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
            provenance = frame.provenance
        )
    }

    /**
     * Rejects isolated single-zone spikes (> 35% jump from the second closest reading) when
     * at least 3 valid zones exist in the region, preserving safety on multi-zone targets.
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

    private fun smooth(previous: Float?, current: Int?): Float? {
        if (current == null) return null
        return if (previous == null) current.toFloat()
        else previous + smoothingAlpha * (current - previous)
    }
}
