package com.smartvision.app.connectivity

import com.smartvision.app.core.config.ImuAxisRemap
import com.smartvision.app.domain.models.ImuSample
import com.smartvision.app.domain.models.MotionState
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.sqrt

data class BiasCalibrationResult(
    val accepted: Boolean,
    val sampleCount: Int,
    val gyroStdDevDps: Float,
    val biasX: Float,
    val biasY: Float,
    val biasZ: Float,
    val message: String
)

/**
 * 6-DoF quaternion Madgwick AHRS filter for LSM6DS0/LSM6DSO accelerometer + gyroscope samples.
 * - Applies configurable [ImuAxisRemap] before angular-rate and orientation calculations.
 * - Provides stationary gyro bias capture with stability check and reset.
 * - Classifies coarse [MotionState] with confidence without equating gaze with travel direction.
 * - Never subtracts an arbitrary 90-degree mount offset; yaw drift remains explicitly uncertain.
 */
class ImuFilter(
    var beta: Float = 0.08f,
    var axisRemap: ImuAxisRemap = ImuAxisRemap()
) {
    private var q0 = 1f
    private var q1 = 0f
    private var q2 = 0f
    private var q3 = 0f

    private var lastTimestampMs: Long? = null

    private var gyroBiasX = 0f
    private var gyroBiasY = 0f
    private var gyroBiasZ = 0f
    private var rollZeroOffset = 0f
    private var pitchZeroOffset = 0f
    private var yawZeroOffset = 0f

    private var currentRollDeg = 0f
    private var currentPitchDeg = 0f
    private var currentRelativeYawDeg = 0f

    fun reset() {
        q0 = 1f
        q1 = 0f
        q2 = 0f
        q3 = 0f
        lastTimestampMs = null
        currentRollDeg = 0f
        currentPitchDeg = 0f
        currentRelativeYawDeg = 0f
    }

    fun resetCalibration() {
        gyroBiasX = 0f
        gyroBiasY = 0f
        gyroBiasZ = 0f
        rollZeroOffset = 0f
        pitchZeroOffset = 0f
        yawZeroOffset = 0f
    }

    fun zeroReference() {
        rollZeroOffset = currentRollDeg
        pitchZeroOffset = currentPitchDeg
        yawZeroOffset = currentRelativeYawDeg
    }

    fun captureStationaryBias(
        samples: List<ImuSample>,
        maxStdDevDps: Float = 2.5f
    ): BiasCalibrationResult {
        if (samples.size < 5) {
            return BiasCalibrationResult(
                accepted = false,
                sampleCount = samples.size,
                gyroStdDevDps = Float.NaN,
                biasX = gyroBiasX,
                biasY = gyroBiasY,
                biasZ = gyroBiasZ,
                message = "Need at least 5 stationary IMU samples (got ${samples.size})."
            )
        }
        val mapped = samples.map { remapGyro(it) }
        val mx = mapped.map { it[0] }.average().toFloat()
        val my = mapped.map { it[1] }.average().toFloat()
        val mz = mapped.map { it[2] }.average().toFloat()
        val varSum = mapped.sumOf { g ->
            val dx = (g[0] - mx).toDouble()
            val dy = (g[1] - my).toDouble()
            val dz = (g[2] - mz).toDouble()
            dx * dx + dy * dy + dz * dz
        } / mapped.size
        val std = sqrt(varSum).toFloat()
        if (!std.isFinite() || std > maxStdDevDps) {
            return BiasCalibrationResult(
                accepted = false,
                sampleCount = samples.size,
                gyroStdDevDps = std,
                biasX = gyroBiasX,
                biasY = gyroBiasY,
                biasZ = gyroBiasZ,
                message = "IMU not stationary enough (std=${"%.2f".format(std)} deg/s > $maxStdDevDps)."
            )
        }
        gyroBiasX = mx
        gyroBiasY = my
        gyroBiasZ = mz
        return BiasCalibrationResult(
            accepted = true,
            sampleCount = samples.size,
            gyroStdDevDps = std,
            biasX = mx,
            biasY = my,
            biasZ = mz,
            message = "Stationary bias captured (n=${samples.size}, std=${"%.2f".format(std)} deg/s)."
        )
    }

    fun update(sample: ImuSample): ImuSample {
        val acc = remapAccel(sample)
        val gyr = remapGyro(sample)

        val ax = acc[0]
        val ay = acc[1]
        val az = acc[2]
        val gxDeg = gyr[0] - gyroBiasX
        val gyDeg = gyr[1] - gyroBiasY
        val gzDeg = gyr[2] - gyroBiasZ

        val gx = gxDeg * DEG_TO_RAD
        val gy = gyDeg * DEG_TO_RAD
        val gz = gzDeg * DEG_TO_RAD

        val prevTs = lastTimestampMs
        val gapDetected = prevTs != null && (sample.deviceTimestampMs - prevTs) > 500L
        if (prevTs == null || gapDetected || sample.deviceTimestampMs <= prevTs) {
            val initRoll = atan2(ay.toDouble(), az.toDouble())
            val initPitch = atan2(
                -ax.toDouble(),
                sqrt((ay * ay + az * az).toDouble()).coerceAtLeast(1e-4)
            )
            setFromEuler(initRoll, initPitch, currentRelativeYawDeg.toDouble() * DEG_TO_RAD)
        } else {
            val dt = ((sample.deviceTimestampMs - prevTs).coerceIn(1L, 500L)) / 1000f
            madgwickUpdateImu(gx, gy, gz, ax, ay, az, dt)
        }
        lastTimestampMs = sample.deviceTimestampMs

        val sinrCosp = 2.0 * (q0 * q1 + q2 * q3)
        val cosrCosp = 1.0 - 2.0 * (q1 * q1 + q2 * q2)
        currentRollDeg = (atan2(sinrCosp, cosrCosp) * RAD_TO_DEG).toFloat()

        val sinp = (2.0 * (q0 * q2 - q3 * q1)).coerceIn(-1.0, 1.0)
        currentPitchDeg = (asin(sinp) * RAD_TO_DEG).toFloat()

        val sinyCosp = 2.0 * (q0 * q3 + q1 * q2)
        val cosyCosp = 1.0 - 2.0 * (q2 * q2 + q3 * q3)
        currentRelativeYawDeg = (atan2(sinyCosp, cosyCosp) * RAD_TO_DEG).toFloat()

        val (motion, confidence) = classifyMotion(ax, ay, az, gxDeg, gyDeg, gzDeg)

        return sample.copy(
            accelX = ax,
            accelY = ay,
            accelZ = az,
            gyroX = gxDeg,
            gyroY = gyDeg,
            gyroZ = gzDeg,
            rollDeg = currentRollDeg - rollZeroOffset,
            pitchDeg = currentPitchDeg - pitchZeroOffset,
            relativeYawDeg = currentRelativeYawDeg - yawZeroOffset,
            motionState = motion,
            motionConfidence = confidence,
            yawDriftUncertain = true
        )
    }

    private fun classifyMotion(
        ax: Float, ay: Float, az: Float,
        gx: Float, gy: Float, gz: Float
    ): Pair<MotionState, Float> {
        val accelMag = sqrt(ax * ax + ay * ay + az * az)
        val dynAccel = abs(accelMag - 9.80665f)
        val gyroMag = sqrt(gx * gx + gy * gy + gz * gz)
        if (!accelMag.isFinite() || !gyroMag.isFinite()) {
            return MotionState.UNKNOWN to 0f
        }
        val turning = gyroMag >= 25f
        val walking = dynAccel >= 0.85f
        return when {
            walking && turning -> MotionState.WALKING_AND_TURNING to 0.7f
            turning -> MotionState.TURNING to 0.8f
            walking -> MotionState.WALKING to 0.65f
            dynAccel < 0.35f && gyroMag < 6f -> MotionState.STATIONARY to 0.85f
            else -> MotionState.UNKNOWN to 0.4f
        }
    }

    private fun remapAccel(s: ImuSample): FloatArray {
        val src = floatArrayOf(s.accelX, s.accelY, s.accelZ)
        val r = axisRemap
        return floatArrayOf(
            src[r.accelXSource.coerceIn(0, 2)] * r.accelXSign,
            src[r.accelYSource.coerceIn(0, 2)] * r.accelYSign,
            src[r.accelZSource.coerceIn(0, 2)] * r.accelZSign
        )
    }

    private fun remapGyro(s: ImuSample): FloatArray {
        val src = floatArrayOf(s.gyroX, s.gyroY, s.gyroZ)
        val r = axisRemap
        return floatArrayOf(
            src[r.gyroXSource.coerceIn(0, 2)] * r.gyroXSign,
            src[r.gyroYSource.coerceIn(0, 2)] * r.gyroYSign,
            src[r.gyroZSource.coerceIn(0, 2)] * r.gyroZSign
        )
    }

    private fun madgwickUpdateImu(
        gx: Float, gy: Float, gz: Float,
        axIn: Float, ayIn: Float, azIn: Float,
        dt: Float
    ) {
        var qDot1 = 0.5f * (-q1 * gx - q2 * gy - q3 * gz)
        var qDot2 = 0.5f * (q0 * gx + q2 * gz - q3 * gy)
        var qDot3 = 0.5f * (q0 * gy - q1 * gz + q3 * gx)
        var qDot4 = 0.5f * (q0 * gz + q1 * gy - q2 * gx)

        val normSq = axIn * axIn + ayIn * ayIn + azIn * azIn
        if (normSq > 1e-6f) {
            val invNorm = 1f / sqrt(normSq)
            val ax = axIn * invNorm
            val ay = ayIn * invNorm
            val az = azIn * invNorm

            val _2q0 = 2f * q0; val _2q1 = 2f * q1; val _2q2 = 2f * q2; val _2q3 = 2f * q3
            val _4q0 = 4f * q0; val _4q1 = 4f * q1; val _4q2 = 4f * q2
            val _8q1 = 8f * q1; val _8q2 = 8f * q2
            val q0q0 = q0 * q0; val q1q1 = q1 * q1; val q2q2 = q2 * q2; val q3q3 = q3 * q3

            var s0 = _4q0 * q2q2 + _2q2 * ax + _4q0 * q1q1 - _2q1 * ay
            var s1 = _4q1 * q3q3 - _2q3 * ax + 4f * q0q0 * q1 - _2q0 * ay - _4q1 + _8q1 * q1q1 + _8q1 * q2q2 + _4q1 * az
            var s2 = 4f * q0q0 * q2 + _2q0 * ax + _4q2 * q3q3 - _2q3 * ay - _4q2 + _8q2 * q1q1 + _8q2 * q2q2 + _4q2 * az
            var s3 = 4f * q1q1 * q3 - _2q1 * ax + 4f * q2q2 * q3 - _2q2 * ay

            val sNormSq = s0 * s0 + s1 * s1 + s2 * s2 + s3 * s3
            if (sNormSq > 1e-12f) {
                val invS = 1f / sqrt(sNormSq)
                s0 *= invS; s1 *= invS; s2 *= invS; s3 *= invS
                qDot1 -= beta * s0; qDot2 -= beta * s1; qDot3 -= beta * s2; qDot4 -= beta * s3
            }
        }

        q0 += qDot1 * dt; q1 += qDot2 * dt; q2 += qDot3 * dt; q3 += qDot4 * dt
        val qNorm = sqrt(q0 * q0 + q1 * q1 + q2 * q2 + q3 * q3).coerceAtLeast(1e-6f)
        q0 /= qNorm; q1 /= qNorm; q2 /= qNorm; q3 /= qNorm
    }

    private fun setFromEuler(roll: Double, pitch: Double, yaw: Double) {
        val cy = kotlin.math.cos(yaw * 0.5); val sy = kotlin.math.sin(yaw * 0.5)
        val cp = kotlin.math.cos(pitch * 0.5); val sp = kotlin.math.sin(pitch * 0.5)
        val cr = kotlin.math.cos(roll * 0.5); val sr = kotlin.math.sin(roll * 0.5)
        q0 = (cr * cp * cy + sr * sp * sy).toFloat()
        q1 = (sr * cp * cy - cr * sp * sy).toFloat()
        q2 = (cr * sp * cy + sr * cp * sy).toFloat()
        q3 = (cr * cp * sy - sr * sp * cy).toFloat()
    }

    companion object {
        private const val DEG_TO_RAD = (PI / 180.0).toFloat()
        private const val RAD_TO_DEG = (180.0 / PI).toFloat()
    }
}
