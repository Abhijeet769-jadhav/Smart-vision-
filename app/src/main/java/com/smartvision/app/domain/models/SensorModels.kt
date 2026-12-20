package com.smartvision.app.domain.models

/**
 * VL53L5CX 8x8 multizone Time-of-Flight frame.
 * Distances are stored in millimetres (row-major 0..63); [INVALID_DISTANCE_MM] indicates invalid/no target.
 */
enum class AcquisitionFreshness(val label: String) {
    CONFIRMED_FRESH("Fresh (HW seq/ts)"),
    DUPLICATE("Duplicate Cached Sample"),
    UNKNOWN_NO_METADATA("Unknown (No HW seq/ts)"),
    STALE("Stale")
}

enum class MotionState(val label: String) {
    STATIONARY("Stationary"),
    WALKING("Walking"),
    TURNING("Turning"),
    WALKING_AND_TURNING("Walking + Turning"),
    UNKNOWN("Unknown")
}

data class TofFrame(
    val sequence: Long,
    val deviceTimestampMs: Long,
    val receivedAtElapsedMs: Long,
    val rows: Int = 8,
    val columns: Int = 8,
    val distancesMm: IntArray,
    val validityFlags: IntArray,
    val sensorStatus: SensorHealthStatus = SensorHealthStatus.OK,
    val provenance: DataProvenance = DataProvenance.REAL_HARDWARE,
    val hasPerZoneStatus: Boolean = false,
    val acquisitionFreshness: AcquisitionFreshness = AcquisitionFreshness.UNKNOWN_NO_METADATA,
    val isDuplicateAcquisition: Boolean = false,
    val rebootDetected: Boolean = false
) {
    init {
        require(distancesMm.size == rows * columns) { "distancesMm must contain rows*columns elements" }
        require(validityFlags.size == rows * columns) { "validityFlags must contain rows*columns elements" }
    }

    /**
     * ST VL53L5CX UM2884 validity semantics:
     * - Raw status 5 = valid hit (high confidence)
     * - Raw status 6 or 9 = lower confidence hit
     * - Raw status 1 = NOT a valid hit (sigma failure / rejected)
     * - VALIDITY_UNKNOWN (-1) = legacy firmware packet without per-zone status (range-checked only)
     */
    fun isZoneValid(index: Int): Boolean {
        val d = distancesMm[index]
        if (d !in MIN_VALID_MM..MAX_VALID_MM) return false
        val v = validityFlags[index]
        return when {
            v == ST_STATUS_VALID || v == ST_STATUS_LOW_CONF_6 || v == ST_STATUS_LOW_CONF_9 -> true
            v == VALIDITY_UNKNOWN && !hasPerZoneStatus -> true
            else -> false
        }
    }

    fun zoneConfidence(index: Int): Float = when {
        !isZoneValid(index) -> 0f
        validityFlags[index] == ST_STATUS_VALID -> 1.0f
        validityFlags[index] == ST_STATUS_LOW_CONF_6 || validityFlags[index] == ST_STATUS_LOW_CONF_9 -> 0.55f
        validityFlags[index] == VALIDITY_UNKNOWN -> 0.45f
        else -> 0f
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TofFrame) return false
        return sequence == other.sequence &&
            deviceTimestampMs == other.deviceTimestampMs &&
            receivedAtElapsedMs == other.receivedAtElapsedMs &&
            distancesMm.contentEquals(other.distancesMm) &&
            validityFlags.contentEquals(other.validityFlags) &&
            sensorStatus == other.sensorStatus &&
            provenance == other.provenance
    }

    override fun hashCode(): Int {
        var result = sequence.hashCode()
        result = 31 * result + deviceTimestampMs.hashCode()
        result = 31 * result + distancesMm.contentHashCode()
        result = 31 * result + validityFlags.contentHashCode()
        result = 31 * result + provenance.hashCode()
        return result
    }

    companion object {
        const val INVALID_DISTANCE_MM = 0xFFFF
        const val VALIDITY_UNKNOWN = -1
        const val ST_STATUS_VALID = 5
        const val ST_STATUS_LOW_CONF_6 = 6
        const val ST_STATUS_LOW_CONF_9 = 9
        const val MIN_VALID_MM = 20
        const val MAX_VALID_MM = 4_000
    }
}

enum class SensorHealthStatus(val code: Int, val label: String) {
    OK(0, "OK"),
    INITIALIZING(1, "Initializing"),
    ERROR(2, "Error"),
    STALE(3, "Stale"),
    NOT_CONNECTED(4, "Not Connected")
}

data class TofRegionSummary(
    val minDistanceMm: Int?,
    val maxDistanceMm: Int?,
    val averageDistanceMm: Int?,
    val leftMinMm: Int?,
    val centreMinMm: Int?,
    val rightMinMm: Int?,
    val validZoneCount: Int,
    val totalZones: Int = 64,
    val isFresh: Boolean,
    val provenance: DataProvenance,
    val leftClosingSpeedMps: Float = 0f,
    val centreClosingSpeedMps: Float = 0f,
    val rightClosingSpeedMps: Float = 0f,
    val maxClosingSpeedMps: Float = 0f,
    val minTimeToCollisionSec: Float? = null,
    val timestampElapsedMs: Long = 0L,
    val rawNearestMm: Int? = null,
    val secondNearestMm: Int? = null,
    val spikeRejected: Boolean = false,
    val hasPerZoneStatus: Boolean = false,
    val acquisitionFreshness: AcquisitionFreshness = AcquisitionFreshness.UNKNOWN_NO_METADATA,
    val isDuplicateAcquisition: Boolean = false
)

/**
 * LSM6DS0/LSM6DSO 6-axis IMU sample (accelerometer in m/s^2, gyroscope in deg/s).
 * Note: 6-axis IMU has no magnetometer; relativeYawDeg reflects drift-prone gyro integration.
 */
data class ImuSample(
    val sequence: Long,
    val deviceTimestampMs: Long,
    val receivedAtElapsedMs: Long,
    val accelX: Float,
    val accelY: Float,
    val accelZ: Float,
    val gyroX: Float,
    val gyroY: Float,
    val gyroZ: Float,
    val rollDeg: Float = 0f,
    val pitchDeg: Float = 0f,
    val relativeYawDeg: Float = 0f,
    val motionState: MotionState = MotionState.UNKNOWN,
    val motionConfidence: Float = 0f,
    val yawDriftUncertain: Boolean = true,
    val sensorStatus: SensorHealthStatus = SensorHealthStatus.OK,
    val provenance: DataProvenance = DataProvenance.REAL_HARDWARE
)

/**
 * Device status telemetry. Battery fields remain null when hardware/firmware does not support telemetry.
 */
data class DeviceTelemetry(
    val sequence: Long = 0L,
    val uptimeMs: Long? = null,
    val firmwareVersion: String? = null,
    val cameraActive: Boolean = false,
    val tofReady: Boolean = false,
    val imuReady: Boolean = false,
    val wifiConnected: Boolean = false,
    val batteryPercent: Int? = null,
    val batteryVoltageMv: Int? = null,
    val isCharging: Boolean? = null,
    val errorCode: Int = 0,
    val provenance: DataProvenance = DataProvenance.UNAVAILABLE
)

data class SensorFrame(
    val tof: TofFrame? = null,
    val imu: ImuSample? = null,
    val telemetry: DeviceTelemetry? = null,
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val packetRateHz: Float = 0f,
    val estimatedPacketLossPercent: Float = 0f,
    val rssiDbm: Int? = null,
    val negotiatedMtu: Int? = null
)
