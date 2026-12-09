package com.smartvision.app.connectivity

import android.os.SystemClock
import com.smartvision.app.core.config.BleProtocolConfig
import com.smartvision.app.domain.models.DataProvenance
import com.smartvision.app.domain.models.DeviceTelemetry
import com.smartvision.app.domain.models.ImuSample
import com.smartvision.app.domain.models.LogSeverity
import com.smartvision.app.domain.models.SensorHealthStatus
import com.smartvision.app.domain.models.TofFrame
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap

sealed class DecodedBlePacket {
    data class ToF(val frame: TofFrame) : DecodedBlePacket()
    data class Imu(val sample: ImuSample) : DecodedBlePacket()
    data class Status(val telemetry: DeviceTelemetry) : DecodedBlePacket()
    data class LogLine(val severity: LogSeverity, val deviceTimestampMs: Long, val message: String) : DecodedBlePacket()
    data class CommandResponse(val jsonPayload: String) : DecodedBlePacket()
    data class Error(val reason: String) : DecodedBlePacket()
}

/**
 * Decodes compact little-endian binary packets defined in docs/HARDWARE_PROTOCOL.md.
 * Handles BLE MTU fragmentation reassembly with configurable timeout and CRC-8 validation.
 */
class SensorPacketDecoder(
    private val fragmentTimeoutMs: Long = 250L,
    private val validateCrc: Boolean = true
) {
    private data class ReassemblyBucket(
        val packetType: Int,
        val totalChunks: Int,
        val createdAtMs: Long,
        val chunks: Array<ByteArray?>
    ) {
        fun isComplete(): Boolean = chunks.all { it != null }
        fun assemble(): ByteArray {
            val totalLen = chunks.sumOf { it?.size ?: 0 }
            val out = ByteArray(totalLen)
            var offset = 0
            for (chunk in chunks) {
                if (chunk != null) {
                    System.arraycopy(chunk, 0, out, offset, chunk.size)
                    offset += chunk.size
                }
            }
            return out
        }
    }

    private val buckets = ConcurrentHashMap<Int, ReassemblyBucket>()
    var droppedIncompleteFrames: Long = 0L
        private set

    fun clear() {
        buckets.clear()
    }

    fun feedNotification(
        rawBytes: ByteArray,
        nowElapsedMs: Long = SystemClock.elapsedRealtime()
    ): DecodedBlePacket? {
        pruneExpired(nowElapsedMs)
        if (rawBytes.size < 4) {
            return DecodedBlePacket.Error("Packet too short (${rawBytes.size} bytes)")
        }

        val magicVer = rawBytes[0].toInt() and 0xFF
        val magic = (magicVer ushr 4) and 0x0F
        val version = magicVer and 0x0F
        if (magic != EXPECTED_MAGIC || version != BleProtocolConfig.PROTOCOL_VERSION) {
            return DecodedBlePacket.Error("Unsupported magic/version: 0x${magicVer.toString(16)}")
        }

        val packetType = rawBytes[1].toInt() and 0xFF
        val fragInfo = rawBytes[2].toInt() and 0xFF
        val fragIndex = (fragInfo ushr 4) and 0x0F
        val fragTotal = fragInfo and 0x0F
        val frameId = rawBytes[3].toInt() and 0xFF

        if (fragTotal < 1 || fragIndex >= fragTotal) {
            return DecodedBlePacket.Error("Invalid fragmentation header idx=$fragIndex total=$fragTotal")
        }

        val chunkPayload = rawBytes.copyOfRange(4, rawBytes.size)
        val fullPayload = if (fragTotal == 1) {
            chunkPayload
        } else {
            val key = (packetType shl 8) or frameId
            val bucket = buckets.computeIfAbsent(key) {
                ReassemblyBucket(
                    packetType = packetType,
                    totalChunks = fragTotal,
                    createdAtMs = nowElapsedMs,
                    chunks = arrayOfNulls(fragTotal)
                )
            }
            if (bucket.totalChunks != fragTotal) {
                buckets.remove(key)
                droppedIncompleteFrames++
                return DecodedBlePacket.Error("Mismatched fragTotal on frameId=$frameId")
            }
            bucket.chunks[fragIndex] = chunkPayload
            if (!bucket.isComplete()) {
                return null // waiting for remaining fragments
            }
            buckets.remove(key)
            bucket.assemble()
        }

        return decodePayload(packetType, fullPayload, nowElapsedMs)
    }

    private fun pruneExpired(nowElapsedMs: Long) {
        val iterator = buckets.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (nowElapsedMs - entry.value.createdAtMs > fragmentTimeoutMs) {
                iterator.remove()
                droppedIncompleteFrames++
            }
        }
    }

    internal fun decodePayload(
        packetType: Int,
        payload: ByteArray,
        nowElapsedMs: Long
    ): DecodedBlePacket {
        return when (packetType) {
            TYPE_TOF -> decodeTof(payload, nowElapsedMs)
            TYPE_IMU -> decodeImu(payload, nowElapsedMs)
            TYPE_STATUS -> decodeStatus(payload)
            TYPE_LOG -> decodeLog(payload)
            TYPE_CMD_RESP -> decodeCommandResponse(payload)
            else -> DecodedBlePacket.Error("Unknown packetType: 0x${packetType.toString(16)}")
        }
    }

    private fun decodeTof(payload: ByteArray, nowElapsedMs: Long): DecodedBlePacket {
        if (payload.size < 203) {
            return DecodedBlePacket.Error("ToF payload truncated (${payload.size}/203 bytes)")
        }
        if (validateCrc && !verifyCrc8(payload, 202)) {
            return DecodedBlePacket.Error("ToF CRC-8 mismatch")
        }
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val sequence = buf.int.toLong() and 0xFFFFFFFFL
        val timestampMs = buf.int.toLong() and 0xFFFFFFFFL
        val gridDim = buf.get().toInt() and 0xFF
        val statusByte = buf.get().toInt() and 0xFF
        val zoneCount = if (gridDim == 4) 16 else 64

        val distances = IntArray(64) { TofFrame.INVALID_DISTANCE_MM }
        for (i in 0 until zoneCount) {
            distances[i] = buf.short.toInt() and 0xFFFF
        }
        val validity = IntArray(64) { 255 }
        for (i in 0 until zoneCount) {
            validity[i] = buf.get().toInt() and 0xFF
        }

        val health = SensorHealthStatus.entries.firstOrNull { it.code == statusByte } ?: SensorHealthStatus.ERROR
        return DecodedBlePacket.ToF(
            TofFrame(
                sequence = sequence,
                deviceTimestampMs = timestampMs,
                receivedAtElapsedMs = nowElapsedMs,
                rows = 8,
                columns = 8,
                distancesMm = distances,
                validityFlags = validity,
                sensorStatus = health,
                provenance = DataProvenance.REAL_HARDWARE
            )
        )
    }

    private fun decodeImu(payload: ByteArray, nowElapsedMs: Long): DecodedBlePacket {
        if (payload.size < 34) {
            return DecodedBlePacket.Error("IMU payload truncated (${payload.size}/34 bytes)")
        }
        if (validateCrc && !verifyCrc8(payload, 33)) {
            return DecodedBlePacket.Error("IMU CRC-8 mismatch")
        }
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val sequence = buf.int.toLong() and 0xFFFFFFFFL
        val timestampMs = buf.int.toLong() and 0xFFFFFFFFL
        val statusByte = buf.get().toInt() and 0xFF
        val ax = buf.float
        val ay = buf.float
        val az = buf.float
        val gx = buf.float
        val gy = buf.float
        val gz = buf.float

        if (listOf(ax, ay, az, gx, gy, gz).any { it.isNaN() || it.isInfinite() }) {
            return DecodedBlePacket.Error("IMU packet contains NaN/Infinity")
        }

        val health = SensorHealthStatus.entries.firstOrNull { it.code == statusByte } ?: SensorHealthStatus.ERROR
        return DecodedBlePacket.Imu(
            ImuSample(
                sequence = sequence,
                deviceTimestampMs = timestampMs,
                receivedAtElapsedMs = nowElapsedMs,
                accelX = ax,
                accelY = ay,
                accelZ = az,
                gyroX = gx,
                gyroY = gy,
                gyroZ = gz,
                sensorStatus = health,
                provenance = DataProvenance.REAL_HARDWARE
            )
        )
    }

    private fun decodeStatus(payload: ByteArray): DecodedBlePacket {
        if (payload.size < 17) {
            return DecodedBlePacket.Error("Status payload truncated (${payload.size}/17 bytes)")
        }
        if (validateCrc && !verifyCrc8(payload, 16)) {
            return DecodedBlePacket.Error("Status CRC-8 mismatch")
        }
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val sequence = buf.int.toLong() and 0xFFFFFFFFL
        val uptimeMs = buf.int.toLong() and 0xFFFFFFFFL
        val flags = buf.get().toInt() and 0xFF
        val batteryPctRaw = buf.get().toInt() and 0xFF
        val batteryMvRaw = buf.short.toInt() and 0xFFFF
        val errorCode = buf.get().toInt() and 0xFF
        val major = buf.get().toInt() and 0xFF
        val minor = buf.get().toInt() and 0xFF
        val patch = buf.get().toInt() and 0xFF

        val charging = if (batteryPctRaw == 0xFF && batteryMvRaw == 0xFFFF) null else (flags and 0x10) != 0

        return DecodedBlePacket.Status(
            DeviceTelemetry(
                sequence = sequence,
                uptimeMs = uptimeMs,
                firmwareVersion = "$major.$minor.$patch",
                cameraActive = (flags and 0x01) != 0,
                tofReady = (flags and 0x02) != 0,
                imuReady = (flags and 0x04) != 0,
                wifiConnected = (flags and 0x08) != 0,
                batteryPercent = if (batteryPctRaw in 0..100) batteryPctRaw else null,
                batteryVoltageMv = if (batteryMvRaw != 0xFFFF) batteryMvRaw else null,
                isCharging = charging,
                errorCode = errorCode,
                provenance = DataProvenance.REAL_HARDWARE
            )
        )
    }

    private fun decodeLog(payload: ByteArray): DecodedBlePacket {
        if (payload.size < 5) {
            val plain = payload.toString(Charsets.UTF_8).trim()
            return DecodedBlePacket.LogLine(LogSeverity.INFO, 0L, plain)
        }
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val sevCode = buf.get().toInt() and 0xFF
        val ts = buf.int.toLong() and 0xFFFFFFFFL
        val msgBytes = ByteArray(payload.size - 5)
        buf.get(msgBytes)
        val severity = when (sevCode) {
            1 -> LogSeverity.INFO
            2 -> LogSeverity.WARN
            3 -> LogSeverity.ERROR
            4 -> LogSeverity.DATA
            else -> LogSeverity.RAW
        }
        return DecodedBlePacket.LogLine(severity, ts, msgBytes.toString(Charsets.UTF_8).trim())
    }

    private fun decodeCommandResponse(payload: ByteArray): DecodedBlePacket {
        val json = payload.toString(Charsets.UTF_8).trim()
        return DecodedBlePacket.CommandResponse(json)
    }

    companion object {
        const val EXPECTED_MAGIC = 0x0A
        const val TYPE_TOF = 0x01
        const val TYPE_IMU = 0x02
        const val TYPE_STATUS = 0x03
        const val TYPE_LOG = 0x04
        const val TYPE_CMD_REQ = 0x10
        const val TYPE_CMD_RESP = 0x11

        fun computeCrc8(data: ByteArray, length: Int = data.size): Int {
            var crc = 0x00
            for (i in 0 until length) {
                var extract = data[i].toInt() and 0xFF
                for (bit in 0 until 8) {
                    val sum = (crc xor extract) and 0x01
                    crc = crc ushr 1
                    if (sum != 0) {
                        crc = crc xor 0x8C // CRC-8/MAXIM polynomial 0x31 reflected
                    }
                    extract = extract ushr 1
                }
            }
            return crc and 0xFF
        }

        fun verifyCrc8(data: ByteArray, crcIndex: Int): Boolean {
            if (crcIndex <= 0 || crcIndex >= data.size) return false
            val expected = computeCrc8(data, crcIndex)
            val actual = data[crcIndex].toInt() and 0xFF
            return expected == actual
        }

        fun wrapSinglePacket(packetType: Int, frameId: Int, payload: ByteArray): ByteArray {
            val out = ByteArray(4 + payload.size)
            out[0] = ((EXPECTED_MAGIC shl 4) or BleProtocolConfig.PROTOCOL_VERSION).toByte()
            out[1] = packetType.toByte()
            out[2] = 0x01 // fragIndex=0, fragTotal=1
            out[3] = (frameId and 0xFF).toByte()
            System.arraycopy(payload, 0, out, 4, payload.size)
            return out
        }
    }
}
