package com.smartvision.app.connectivity

import com.smartvision.app.domain.models.ImuSample
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Estimates roll, pitch, and relative yaw delta from LSM6DS0 6-axis IMU samples using
 * a complementary filter (alpha = 0.98).
 *
 * NOTE: LSM6DS0 lacks a magnetometer; relativeYawDeg integrates gyroZ after bias calibration
 * and will drift over extended periods. Do not treat as an absolute compass heading.
 */
class ImuFilter(
    private val alpha: Float = 0.98f
) {
    private var rollDeg = 0f
    private var pitchDeg = 0f
    private var relativeYawDeg = 0f
    private var lastTimestampMs: Long? = null

    private var gyroBiasX = 0f
    private var gyroBiasY = 0f
    private var gyroBiasZ = 0f
    private var rollZeroOffset = 0f
    private var pitchZeroOffset = 0f

    fun reset() {
        rollDeg = 0f
        pitchDeg = 0f
        relativeYawDeg = 0f
        lastTimestampMs = null
        rollZeroOffset = 0f
        pitchZeroOffset = 0f
    }

    fun zeroReference() {
        rollZeroOffset = rollDeg
        pitchZeroOffset = pitchDeg
        relativeYawDeg = 0f
    }

    fun calibrateGyroBias(stationarySamples: List<ImuSample>) {
        if (stationarySamples.isEmpty()) return
        gyroBiasX = stationarySamples.map { it.gyroX }.average().toFloat()
        gyroBiasY = stationarySamples.map { it.gyroY }.average().toFloat()
        gyroBiasZ = stationarySamples.map { it.gyroZ }.average().toFloat()
    }

    fun update(sample: ImuSample): ImuSample {
        val gx = sample.gyroX - gyroBiasX
        val gy = sample.gyroY - gyroBiasY
        val gz = sample.gyroZ - gyroBiasZ

        val accelRoll = (atan2(sample.accelY.toDouble(), sample.accelZ.toDouble()) * 180.0 / PI).toFloat()
        val accelPitch = (atan2(
            -sample.accelX.toDouble(),
            sqrt((sample.accelY * sample.accelY + sample.accelZ * sample.accelZ).toDouble()).coerceAtLeast(1e-4)
        ) * 180.0 / PI).toFloat()

        val prevTs = lastTimestampMs
        if (prevTs == null) {
            rollDeg = accelRoll
            pitchDeg = accelPitch
        } else {
            val dtSec = ((sample.deviceTimestampMs - prevTs).coerceIn(1L, 500L)) / 1000f
            rollDeg = alpha * (rollDeg + gx * dtSec) + (1f - alpha) * accelRoll
            pitchDeg = alpha * (pitchDeg + gy * dtSec) + (1f - alpha) * accelPitch
            relativeYawDeg = (relativeYawDeg + gz * dtSec) % 360f
        }
        lastTimestampMs = sample.deviceTimestampMs

        return sample.copy(
            rollDeg = rollDeg - rollZeroOffset,
            pitchDeg = pitchDeg - pitchZeroOffset,
            relativeYawDeg = relativeYawDeg
        )
    }
}
