package com.smartvision.app.hardwarelab

import com.smartvision.app.core.config.CameraToTofCalibration
import com.smartvision.app.core.config.TofZoneMappingConfig
import com.smartvision.app.domain.models.TofFrame
import kotlin.math.abs
import kotlin.math.sqrt

data class TargetMeasurement(
    val side: String,
    val referenceMm: Int,
    val measuredMm: Int,
    val validZonesInSide: Int,
    val errorMm: Int
)

data class GravityCheckResult(
    val accepted: Boolean,
    val accelScaleToSi: Float?,
    val unitLabel: String,
    val magnitude: Float?,
    val dominantAxis: String,
    val message: String
)

data class CalibrationAssistantState(
    val referenceDistanceMm: Int = 1200,
    val imuUnitsVerified: Boolean = false,
    val detectedAccelScaleToSi: Float? = null,
    val detectedUnitLabel: String = "UNVERIFIED",
    val gravityAxisLabel: String = "UNKNOWN",
    val gravityCheckMessage: String = "Place glasses still on a flat surface, then tap Verify Gravity.",
    val measurements: Map<String, TargetMeasurement> = emptyMap(),
    val meanAbsResidualMm: Float? = null,
    val horizontalOffsetFraction: Float = 0f,
    val statusMessage: String = "UNVERIFIED — record gravity check and L/C/R targets."
) {
    val canMarkVerified: Boolean
        get() = imuUnitsVerified &&
            detectedAccelScaleToSi != null &&
            measurements.keys.containsAll(REQUIRED_SIDES) &&
            (meanAbsResidualMm?.let { it.isFinite() && it <= MAX_RESIDUAL_MM } == true)

    companion object {
        val REQUIRED_SIDES = listOf("LEFT", "CENTRE", "RIGHT")
        const val MAX_RESIDUAL_MM = 250f
        val REFERENCE_PRESETS_MM = listOf(500, 1200, 2500)
    }
}

/**
 * Pure, testable logic for the Android-side Calibration Assistant (fixed legacy firmware).
 * Never fabricates measurements or marks calibration verified without real live evidence.
 */
object CalibrationAssistant {

    fun evaluateGravity(ax: Float?, ay: Float?, az: Float?): GravityCheckResult {
        if (ax == null || ay == null || az == null || !ax.isFinite() || !ay.isFinite() || !az.isFinite()) {
            return GravityCheckResult(
                accepted = false,
                accelScaleToSi = null,
                unitLabel = "UNAVAILABLE",
                magnitude = null,
                dominantAxis = "UNKNOWN",
                message = "No live IMU sample available. Connect glasses first."
            )
        }
        val mag = sqrt(ax * ax + ay * ay + az * az)
        if (!mag.isFinite() || mag < 1e-4f) {
            return GravityCheckResult(
                accepted = false,
                accelScaleToSi = null,
                unitLabel = "INVALID",
                magnitude = mag,
                dominantAxis = "UNKNOWN",
                message = "IMU reading is zero/invalid."
            )
        }
        val absX = abs(ax); val absY = abs(ay); val absZ = abs(az)
        val axis = when {
            absX >= absY && absX >= absZ -> if (ax >= 0f) "+X" else "-X"
            absY >= absX && absY >= absZ -> if (ay >= 0f) "+Y" else "-Y"
            else -> if (az >= 0f) "+Z" else "-Z"
        }
        return when (mag) {
            in 0.82f..1.18f -> GravityCheckResult(
                accepted = true,
                accelScaleToSi = 9.80665f,
                unitLabel = "g (×9.80665 → m/s²)",
                magnitude = mag,
                dominantAxis = axis,
                message = "Verified gravity on $axis (${"%.3f".format(mag)} g). Units confirmed as g."
            )
            in 8.0f..11.6f -> GravityCheckResult(
                accepted = true,
                accelScaleToSi = 1.0f,
                unitLabel = "m/s² (×1.0)",
                magnitude = mag,
                dominantAxis = axis,
                message = "Verified gravity on $axis (${"%.2f".format(mag)} m/s²). Units confirmed as m/s²."
            )
            else -> GravityCheckResult(
                accepted = false,
                accelScaleToSi = null,
                unitLabel = "UNVERIFIED",
                magnitude = mag,
                dominantAxis = axis,
                message = "Magnitude ${"%.3f".format(mag)} does not match 1 g (0.82–1.18) or 9.81 m/s² (8.0–11.6). Hold glasses still."
            )
        }
    }

    fun recordTargetMeasurement(
        side: String,
        referenceMm: Int,
        rawDistancesMm: IntArray?,
        mapping: TofZoneMappingConfig
    ): TargetMeasurement? {
        if (referenceMm !in TofFrame.MIN_VALID_MM..TofFrame.MAX_VALID_MM) return null
        if (rawDistancesMm == null || rawDistancesMm.size != 64) return null
        val targetCols = when (side) {
            "LEFT" -> mapping.leftCols
            "CENTRE" -> mapping.centreCols
            "RIGHT" -> mapping.rightCols
            else -> return null
        }
        var validCount = 0
        var minMm = Int.MAX_VALUE
        for (row in 0..7) {
            for (col in 0..7) {
                val mappedRow = if (mapping.flipVertical) 7 - row else row
                val mappedCol = if (mapping.flipHorizontal) 7 - col else col
                if (mappedCol !in targetCols) continue
                val d = rawDistancesMm[mappedRow * 8 + col]
                if (d in TofFrame.MIN_VALID_MM..TofFrame.MAX_VALID_MM) {
                    validCount++
                    if (d < minMm) minMm = d
                }
            }
        }
        if (validCount == 0 || minMm == Int.MAX_VALUE) return null
        return TargetMeasurement(
            side = side,
            referenceMm = referenceMm,
            measuredMm = minMm,
            validZonesInSide = validCount,
            errorMm = minMm - referenceMm
        )
    }

    fun computeMeanAbsResidualMm(measurements: Map<String, TargetMeasurement>): Float? {
        if (measurements.isEmpty()) return null
        return measurements.values.map { abs(it.errorMm).toFloat() }.average().toFloat()
    }

    /**
     * Produces a verified [CameraToTofCalibration] ONLY when real gravity and L/C/R measurements
     * satisfy the residual threshold. Returns null otherwise — never fakes verification.
     */
    fun buildVerifiedCalibration(
        existing: CameraToTofCalibration,
        state: CalibrationAssistantState
    ): CameraToTofCalibration? {
        if (!state.canMarkVerified) return null
        val scale = state.detectedAccelScaleToSi ?: return null
        return existing.copy(
            version = existing.version + 1,
            mountProfile = "legacy-bench-measured",
            firmwareNote = "fixed-legacy-wifi-integration-ino",
            calibrationVerified = true,
            imuUnitsVerified = true,
            imuAccelScaleToSi = scale,
            imuGyroScaleToDps = 1.0f,
            residualErrorMm = state.meanAbsResidualMm,
            horizontalOffsetFraction = state.horizontalOffsetFraction.coerceIn(-0.25f, 0.25f)
        )
    }
}
