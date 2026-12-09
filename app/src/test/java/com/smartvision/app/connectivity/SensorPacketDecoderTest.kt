package com.smartvision.app.connectivity

import com.smartvision.app.core.config.BleProtocolConfig
import com.smartvision.app.domain.models.DataProvenance
import com.smartvision.app.domain.models.LogSeverity
import com.smartvision.app.domain.models.SensorHealthStatus
import com.smartvision.app.domain.models.TofFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SensorPacketDecoderTest {

    @Test
    fun decodesValidTofPacketWithCrc() {
        val decoder = SensorPacketDecoder(validateCrc = true)
        val payload = buildTofPayload(sequence = 101L, timestampMs = 12345L, distMm = 850)
        val packet = SensorPacketDecoder.wrapSinglePacket(SensorPacketDecoder.TYPE_TOF, frameId = 1, payload = payload)

        val decoded = decoder.feedNotification(packet, nowElapsedMs = 5_000L)
        assertTrue(decoded is DecodedBlePacket.ToF)
        val tof = (decoded as DecodedBlePacket.ToF).frame
        assertEquals(101L, tof.sequence)
        assertEquals(12345L, tof.deviceTimestampMs)
        assertEquals(850, tof.distancesMm[0])
        assertEquals(DataProvenance.REAL_HARDWARE, tof.provenance)
        assertEquals(SensorHealthStatus.OK, tof.sensorStatus)
    }

    @Test
    fun rejectsCorruptedTofCrc() {
        val decoder = SensorPacketDecoder(validateCrc = true)
        val payload = buildTofPayload(sequence = 5L, timestampMs = 100L, distMm = 600)
        payload[202] = (payload[202].toInt() xor 0xFF).toByte()
        val packet = SensorPacketDecoder.wrapSinglePacket(SensorPacketDecoder.TYPE_TOF, frameId = 2, payload = payload)

        val decoded = decoder.feedNotification(packet, nowElapsedMs = 1_000L)
        assertTrue(decoded is DecodedBlePacket.Error)
    }

    @Test
    fun reassemblesFragmentedTofPacketOutOfOrder() {
        val decoder = SensorPacketDecoder(fragmentTimeoutMs = 250L, validateCrc = true)
        val payload = buildTofPayload(sequence = 42L, timestampMs = 999L, distMm = 1200)
        val split = payload.size / 2
        val chunk0 = makeChunk(SensorPacketDecoder.TYPE_TOF, fragIdx = 0, fragTotal = 2, frameId = 7, payload.copyOfRange(0, split))
        val chunk1 = makeChunk(SensorPacketDecoder.TYPE_TOF, fragIdx = 1, fragTotal = 2, frameId = 7, payload.copyOfRange(split, payload.size))

        assertNull(decoder.feedNotification(chunk1, nowElapsedMs = 100L))
        val decoded = decoder.feedNotification(chunk0, nowElapsedMs = 150L)
        assertTrue(decoded is DecodedBlePacket.ToF)
        assertEquals(42L, (decoded as DecodedBlePacket.ToF).frame.sequence)
    }

    @Test
    fun prunesExpiredIncompleteFragments() {
        val decoder = SensorPacketDecoder(fragmentTimeoutMs = 200L, validateCrc = true)
        val payload = buildTofPayload(sequence = 9L, timestampMs = 10L, distMm = 500)
        val chunk0 = makeChunk(SensorPacketDecoder.TYPE_TOF, fragIdx = 0, fragTotal = 2, frameId = 3, payload.copyOfRange(0, 100))

        assertNull(decoder.feedNotification(chunk0, nowElapsedMs = 1_000L))
        // Trigger prune after timeout
        val imuPayload = buildImuPayload(sequence = 1L, ts = 10L, az = 9.81f)
        val imuPacket = SensorPacketDecoder.wrapSinglePacket(SensorPacketDecoder.TYPE_IMU, 4, imuPayload)
        decoder.feedNotification(imuPacket, nowElapsedMs = 1_500L)

        assertEquals(1L, decoder.droppedIncompleteFrames)
    }

    @Test
    fun decodesImuAndRejectsNaN() {
        val decoder = SensorPacketDecoder(validateCrc = true)
        val valid = SensorPacketDecoder.wrapSinglePacket(
            SensorPacketDecoder.TYPE_IMU, 1, buildImuPayload(sequence = 7L, ts = 222L, az = 9.81f)
        )
        val res = decoder.feedNotification(valid, 1_000L)
        assertTrue(res is DecodedBlePacket.Imu)
        assertEquals(9.81f, (res as DecodedBlePacket.Imu).sample.accelZ, 0.001f)

        val nan = SensorPacketDecoder.wrapSinglePacket(
            SensorPacketDecoder.TYPE_IMU, 2, buildImuPayload(sequence = 8L, ts = 223L, az = Float.NaN)
        )
        assertTrue(decoder.feedNotification(nan, 1_000L) is DecodedBlePacket.Error)
    }

    @Test
    fun decodesStatusWithUnavailableBatterySentinel() {
        val decoder = SensorPacketDecoder(validateCrc = true)
        val buf = ByteBuffer.allocate(17).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(3)
        buf.putInt(60_000)
        buf.put(0x0F.toByte()) // cam + tof + imu + wifi
        buf.put(0xFF.toByte()) // battery_percent unavailable
        buf.putShort(0xFFFF.toShort()) // battery_mv unavailable
        buf.put(0)
        buf.put(1)
        buf.put(0)
        buf.put(2)
        val raw = buf.array()
        raw[16] = SensorPacketDecoder.computeCrc8(raw, 16).toByte()

        val decoded = decoder.feedNotification(
            SensorPacketDecoder.wrapSinglePacket(SensorPacketDecoder.TYPE_STATUS, 5, raw),
            1_000L
        )
        assertTrue(decoded is DecodedBlePacket.Status)
        val tel = (decoded as DecodedBlePacket.Status).telemetry
        assertEquals("1.0.2", tel.firmwareVersion)
        assertNull(tel.batteryPercent)
        assertNull(tel.batteryVoltageMv)
        assertTrue(tel.tofReady)
        assertTrue(tel.imuReady)
    }

    @Test
    fun decodesLogPacketSeverity() {
        val decoder = SensorPacketDecoder(validateCrc = true)
        val msg = "VL53L5CX initialized".toByteArray(Charsets.UTF_8)
        val buf = ByteBuffer.allocate(5 + msg.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(1) // INFO
        buf.putInt(500)
        buf.put(msg)
        val decoded = decoder.feedNotification(
            SensorPacketDecoder.wrapSinglePacket(SensorPacketDecoder.TYPE_LOG, 1, buf.array()),
            1_000L
        )
        assertTrue(decoded is DecodedBlePacket.LogLine)
        assertEquals(LogSeverity.INFO, (decoded as DecodedBlePacket.LogLine).severity)
        assertEquals("VL53L5CX initialized", decoded.message)
    }

    private fun makeChunk(type: Int, fragIdx: Int, fragTotal: Int, frameId: Int, data: ByteArray): ByteArray {
        val out = ByteArray(4 + data.size)
        out[0] = ((SensorPacketDecoder.EXPECTED_MAGIC shl 4) or BleProtocolConfig.PROTOCOL_VERSION).toByte()
        out[1] = type.toByte()
        out[2] = (((fragIdx and 0x0F) shl 4) or (fragTotal and 0x0F)).toByte()
        out[3] = (frameId and 0xFF).toByte()
        System.arraycopy(data, 0, out, 4, data.size)
        return out
    }

    private fun buildTofPayload(sequence: Long, timestampMs: Long, distMm: Int): ByteArray {
        val buf = ByteBuffer.allocate(203).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(sequence.toInt())
        buf.putInt(timestampMs.toInt())
        buf.put(8)
        buf.put(0)
        repeat(64) { buf.putShort(distMm.toShort()) }
        repeat(64) { buf.put(5) }
        val arr = buf.array()
        arr[202] = SensorPacketDecoder.computeCrc8(arr, 202).toByte()
        return arr
    }

    private fun buildImuPayload(sequence: Long, ts: Long, az: Float): ByteArray {
        val buf = ByteBuffer.allocate(34).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(sequence.toInt())
        buf.putInt(ts.toInt())
        buf.put(0)
        buf.putFloat(0.1f)
        buf.putFloat(0.2f)
        buf.putFloat(az)
        buf.putFloat(0.5f)
        buf.putFloat(-0.3f)
        buf.putFloat(0.0f)
        val arr = buf.array()
        arr[33] = SensorPacketDecoder.computeCrc8(arr, 33).toByte()
        return arr
    }
}
