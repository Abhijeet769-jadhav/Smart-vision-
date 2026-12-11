package com.smartvision.app.connectivity

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.domain.models.DataProvenance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class WifiSensorProviderTest {

    @Test
    fun derivesPort82SensorUrlFromPort81StreamUrl() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val provider = WifiSensorProvider(ctx)
        provider.setBaseUrlFromCameraUrl("http://10.251.147.21:81/stream")
        assertEquals("http://10.251.147.21:82/api/sensors", provider.sensorEndpointUrl())
    }

    @Test
    fun parsesEsp32NativeJsonWithTofAndImuReady() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val provider = WifiSensorProvider(ctx)

        val zones = (0 until 64).joinToString(",") { idx -> if (idx == 27) "780" else if (idx == 0) "-1" else "2100" }
        val json = """
            {
              "cameraReady": true,
              "imuReady": true,
              "tofReady": true,
              "accelerometer": {"x": 0.0, "y": 0.0, "z": 1.0, "magnitude": 1.0},
              "gyroscope": {"x": 0.5, "y": -0.2, "z": 12.0},
              "nearestDistanceMM": 780,
              "obstacleWarning": true,
              "distanceZones": [$zones]
            }
        """.trimIndent()

        provider.parseSensorJson(json, nowElapsedMs = 5_000L)
        val frame = provider.sensorData.value

        assertEquals(ConnectionState.LIVE, frame.connectionState)
        assertNotNull(frame.tof)
        assertNotNull(frame.imu)
        assertEquals(DataProvenance.REAL_HARDWARE, frame.tof!!.provenance)
        assertFalse(frame.tof!!.isZoneValid(0)) // -1 must be invalid
        assertTrue(frame.tof!!.isZoneValid(27))
        assertEquals(780, frame.tof!!.distancesMm[27])
        // SparkFunLSM6DSO 1.0g converted to ~9.81 m/s^2
        assertEquals(9.80665f, frame.imu!!.accelZ, 0.01f)
        assertEquals(12.0f, frame.imu!!.gyroZ, 0.01f)
    }

    @Test
    fun marksSensorsUnavailableWhenEsp32ReportsNotReady() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val provider = WifiSensorProvider(ctx)

        val zones = (0 until 64).joinToString(",") { "-1" }
        val json = """
            {
              "cameraReady": true,
              "imuReady": false,
              "tofReady": false,
              "accelerometer": {"x": 0.0, "y": 0.0, "z": 0.0, "magnitude": 0.0},
              "gyroscope": {"x": 0.0, "y": 0.0, "z": 0.0},
              "nearestDistanceMM": -1,
              "obstacleWarning": false,
              "distanceZones": [$zones]
            }
        """.trimIndent()

        provider.parseSensorJson(json, nowElapsedMs = 6_000L)
        val frame = provider.sensorData.value

        assertNull(frame.tof)
        assertNull(frame.imu)
        assertTrue(frame.telemetry!!.cameraActive)
        assertFalse(frame.telemetry!!.tofReady)
        assertFalse(frame.telemetry!!.imuReady)
    }
}
