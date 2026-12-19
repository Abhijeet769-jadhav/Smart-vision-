package com.smartvision.app.connectivity

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.domain.models.DataProvenance
import com.smartvision.app.domain.models.TofFrame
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
    fun usesFirmwarePort80SensorsEndpointWithConfigurableIp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val provider = WifiSensorProvider(ctx)

        assertEquals("http://192.168.55.21/sensors", provider.sensorEndpointUrl())

        provider.setHost("http://10.251.147.21:81/stream")
        assertEquals("10.251.147.21", provider.currentHost())
        assertEquals("http://10.251.147.21/sensors", provider.sensorEndpointUrl())
    }

    @Test
    fun parsesPrimaryFirmwareJsonSchemaWithoutExtendedReadyFlags() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val provider = WifiSensorProvider(ctx)

        val zones = (0 until 64).joinToString(",") { idx ->
            when (idx) {
                27 -> "780"
                0 -> "0"
                1 -> "-1"
                else -> "2100"
            }
        }
        val json = """
            {
              "distance": [$zones],
              "ax": 0.01,
              "ay": 0.02,
              "az": 1.00,
              "gx": 0.5,
              "gy": -0.2,
              "gz": 12.0
            }
        """.trimIndent()

        provider.parseSensorJson(json, nowElapsedMs = 5_000L)
        val frame = provider.sensorData.value

        assertEquals(ConnectionState.LIVE, frame.connectionState)
        assertNotNull(frame.tof)
        assertNotNull(frame.imu)
        assertEquals(DataProvenance.REAL_HARDWARE, frame.tof!!.provenance)
        assertFalse(frame.tof!!.isZoneValid(0)) // 0 mm below MIN_VALID_MM must be invalid
        assertFalse(frame.tof!!.isZoneValid(1)) // -1 must be invalid
        assertTrue(frame.tof!!.isZoneValid(27))
        assertEquals(780, frame.tof!!.distancesMm[27])
        // SparkFunLSM6DSO 1.0g scaled to ~9.81 m/s^2
        assertEquals(9.80665f, frame.imu!!.accelZ, 0.1f)
        assertEquals(12.0f, frame.imu!!.gyroZ, 0.01f)
    }

    @Test
    fun rejectsAllZeroOrWrongLengthSensorsAsUnavailable() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val provider = WifiSensorProvider(ctx)

        val zeros = (0 until 64).joinToString(",") { "0" }
        val json = """
            {
              "distance": [$zeros],
              "ax": 0.0,
              "ay": 0.0,
              "az": 0.0,
              "gx": 0.0,
              "gy": 0.0,
              "gz": 0.0
            }
        """.trimIndent()

        provider.parseSensorJson(json, nowElapsedMs = 6_000L)
        val frame = provider.sensorData.value

        assertEquals(ConnectionState.DEGRADED, frame.connectionState)
        assertNull(frame.tof)
        assertNull(frame.imu)
        assertFalse(frame.telemetry!!.tofReady)
        assertFalse(frame.telemetry!!.imuReady)

        // Malformed array length != 64 must reject ToF
        val shortZones = (0 until 16).joinToString(",") { "800" }
        val malformedJson = """{"distance":[$shortZones],"ax":0.0,"ay":0.0,"az":9.81,"gx":0.0,"gy":0.0,"gz":0.0}"""
        provider.parseSensorJson(malformedJson, nowElapsedMs = 7_000L)
        assertNull(provider.sensorData.value.tof)
        assertNotNull(provider.sensorData.value.imu)
    }

    @Test
    fun stagnantDetectionRequiresFrozenFirmwareSequenceOrTimestamp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val provider = WifiSensorProvider(ctx)

        val validZones = (0 until 64).joinToString(",") { idx ->
            if (idx == 28) "950" else TofFrame.MIN_VALID_MM.plus(1400).toString()
        }
        // SV-03: Without sequence/timestamp_ms, identical stationary JSON must stay LIVE
        val stationaryJson = """
            {
              "distance": [$validZones],
              "ax": 0.0,
              "ay": 0.0,
              "az": 9.81,
              "gx": 0.1,
              "gy": 0.0,
              "gz": 0.0
            }
        """.trimIndent()

        repeat(27) { step ->
            provider.parseSensorJson(stationaryJson, nowElapsedMs = 10_000L + step * 100L)
        }
        val stationaryFrame = provider.sensorData.value
        assertEquals(ConnectionState.LIVE, stationaryFrame.connectionState)
        assertNotNull(stationaryFrame.tof)
        assertNotNull(stationaryFrame.imu)
        assertTrue(provider.identicalPayloadCount >= 25)

        // When firmware supplies frozen sequence + timestamp_ms, stagnant telemetry MUST be flagged STALE
        val frozenJson = """
            {
              "sequence": 42,
              "timestamp_ms": 5000,
              "distance": [$validZones],
              "ax": 0.0,
              "ay": 0.0,
              "az": 9.81,
              "gx": 0.1,
              "gy": 0.0,
              "gz": 0.0
            }
        """.trimIndent()

        repeat(27) { step ->
            provider.parseSensorJson(frozenJson, nowElapsedMs = 20_000L + step * 100L)
        }
        val frozenFrame = provider.sensorData.value
        assertEquals(ConnectionState.STALE, frozenFrame.connectionState)
        assertNull(frozenFrame.tof)
        assertNull(frozenFrame.imu)
    }
}
