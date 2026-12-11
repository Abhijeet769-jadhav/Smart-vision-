package com.smartvision.app.connectivity

import com.smartvision.app.domain.models.ImuSample
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * 6-DoF quaternion Madgwick AHRS filter for LSM6DS0 accelerometer + gyroscope samples.
 *
 * - Gyroscope values are converted from deg/s to rad/s internally.
 * - Supports online stationary gyro bias calibration and user zero-reference offsets.
 * - Note: LSM6DS0 lacks a magnetometer; relativeYawDeg reflects drift-prone gyro Z integration.
 */
class ImuFilter(
    var beta: Float = 0.08f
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
        rollZeroOffset = 0f
        pitchZeroOffset = 0f
        yawZeroOffset = 0f
        currentRollDeg = 0f
        currentPitchDeg = 0f
        currentRelativeYawDeg = 0f
    }

    fun zeroReference() {
        rollZeroOffset = currentRollDeg
        pitchZeroOffset = currentPitchDeg
        yawZeroOffset = currentRelativeYawDeg
    }

    fun calibrateGyroBias(stationarySamples: List<ImuSample>) {
        if (stationarySamples.isEmpty()) return
        gyroBiasX = stationarySamples.map { it.gyroX }.average().toFloat()
        gyroBiasY = stationarySamples.map { it.gyroY }.average().toFloat()
        gyroBiasZ = stationarySamples.map { it.gyroZ }.average().toFloat()
    }

    fun update(sample: ImuSample): ImuSample {
        val gxDeg = sample.gyroX - gyroBiasX
        val gyDeg = sample.gyroY - gyroBiasY
        val gzDeg = sample.gyroZ - gyroBiasZ

        val gx = gxDeg * DEG_TO_RAD
        val gy = gyDeg * DEG_TO_RAD
        val gz = gzDeg * DEG_TO_RAD

        val prevTs = lastTimestampMs
        if (prevTs == null) {
            // Initialize orientation quaternion directly from gravity vector
            val initRoll = atan2(sample.accelY.toDouble(), sample.accelZ.toDouble())
            val initPitch = atan2(
                -sample.accelX.toDouble(),
                sqrt((sample.accelY * sample.accelY + sample.accelZ * sample.accelZ).toDouble()).coerceAtLeast(1e-4)
            )
            setFromEuler(initRoll, initPitch, 0.0)
        } else {
            val dt = ((sample.deviceTimestampMs - prevTs).coerceIn(1L, 500L)) / 1000f
            madgwickUpdateImu(gx, gy, gz, sample.accelX, sample.accelY, sample.accelZ, dt)
        }
        lastTimestampMs = sample.deviceTimestampMs

        // Extract Euler angles from unit quaternion (ZYX aerospace convention)
        val sinrCosp = 2.0 * (q0 * q1 + q2 * q3)
        val cosrCosp = 1.0 - 2.0 * (q1 * q1 + q2 * q2)
        currentRollDeg = (atan2(sinrCosp, cosrCosp) * RAD_TO_DEG).toFloat()

        val sinp = (2.0 * (q0 * q2 - q3 * q1)).coerceIn(-1.0, 1.0)
        currentPitchDeg = (asin(sinp) * RAD_TO_DEG).toFloat()

        val sinyCosp = 2.0 * (q0 * q3 + q1 * q2)
        val cosyCosp = 1.0 - 2.0 * (q2 * q2 + q3 * q3)
        currentRelativeYawDeg = (atan2(sinyCosp, cosyCosp) * RAD_TO_DEG).toFloat()

        return sample.copy(
            rollDeg = currentRollDeg - rollZeroOffset,
            pitchDeg = currentPitchDeg - pitchZeroOffset,
            relativeYawDeg = currentRelativeYawDeg - yawZeroOffset
        )
    }

    private fun madgwickUpdateImu(
        gx: Float,
        gy: Float,
        gz: Float,
        axIn: Float,
        ayIn: Float,
        azIn: Float,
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

            val _2q0 = 2f * q0
            val _2q1 = 2f * q1
            val _2q2 = 2f * q2
            val _2q3 = 2f * q3
            val _4q0 = 4f * q0
            val _4q1 = 4f * q1
            val _4q2 = 4f * q2
            val _8q1 = 8f * q1
            val _8q2 = 8f * q2
            val q0q0 = q0 * q0
            val q1q1 = q1 * q1
            val q2q2 = q2 * q2
            val q3q3 = q3 * q3

            var s0 = _4q0 * q2q2 + _2q2 * ax + _4q0 * q1q1 - _2q1 * ay
            var s1 = _4q1 * q3q3 - _2q3 * ax + 4f * q0q0 * q1 - _2q0 * ay - _4q1 + _8q1 * q1q1 + _8q1 * q2q2 + _4q1 * az
            var s2 = 4f * q0q0 * q2 + _2q0 * ax + _4q2 * q3q3 - _2q3 * ay - _4q2 + _8q2 * q1q1 + _8q2 * q2q2 + _4q2 * az
            var s3 = 4f * q1q1 * q3 - _2q1 * ax + 4f * q2q2 * q3 - _2q2 * ay

            val sNormSq = s0 * s0 + s1 * s1 + s2 * s2 + s3 * s3
            if (sNormSq > 1e-12f) {
                val invS = 1f / sqrt(sNormSq)
                s0 *= invS
                s1 *= invS
                s2 *= invS
                s3 *= invS

                qDot1 -= beta * s0
                qDot2 -= beta * s1
                qDot3 -= beta * s2
                qDot4 -= beta * s3
            }
        }

        q0 += qDot1 * dt
        q1 += qDot2 * dt
        q2 += qDot3 * dt
        q3 += qDot4 * dt

        val qNorm = sqrt(q0 * q0 + q1 * q1 + q2 * q2 + q3 * q3).coerceAtLeast(1e-6f)
        q0 /= qNorm
        q1 /= qNorm
        q2 /= qNorm
        q3 /= qNorm
    }

    private fun setFromEuler(roll: Double, pitch: Double, yaw: Double) {
        val cy = kotlin.math.cos(yaw * 0.5)
        val sy = kotlin.math.sin(yaw * 0.5)
        val cp = kotlin.math.cos(pitch * 0.5)
        val sp = kotlin.math.sin(pitch * 0.5)
        val cr = kotlin.math.cos(roll * 0.5)
        val sr = kotlin.math.sin(roll * 0.5)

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
