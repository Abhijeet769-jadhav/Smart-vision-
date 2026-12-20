package com.smartvision.app.hardwarelab

import com.smartvision.app.domain.models.ImuSample
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Opt-in, bounded local JSONL recorder and deterministic replay runner.
 * - Never records microphone audio, destinations, or secrets.
 * - Isolated strictly from live walking assistance; replay outputs go to [ReplaySpeechSink].
 */
class LocalJsonlSessionRecorder(
    private val maxBytes: Long = 20L * 1024L * 1024L,
    private val maxRecords: Int = 2_000
) : SyncFrameRecorder {

    override var isRecording: Boolean = false
        private set

    private var activeDir: File? = null
    private var eventsFile: File? = null
    private var recordCount: Int = 0
    private var writtenBytes: Long = 0L

    override fun startSession(outputDir: File): Boolean = startSession(outputDir, emptyMap())

    fun startSession(outputDir: File, manifestMetadata: Map<String, String>): Boolean {
        outputDir.mkdirs()
        val manifest = JSONObject().apply {
            put("schema_version", 1)
            put("recorded_at_ms", System.currentTimeMillis())
            put("camera_media_default", "disabled_unless_explicitly_passed")
            put("microphone_recording", false)
            manifestMetadata.forEach { (k, v) -> put(k, v) }
        }
        File(outputDir, "manifest.json").writeText(manifest.toString(2))
        val file = File(outputDir, "events.jsonl").apply { writeText("") }
        activeDir = outputDir
        eventsFile = file
        recordCount = 0
        writtenBytes = 0L
        isRecording = true
        return true
    }

    override fun record(entry: SyncFrameRecord) {
        if (!isRecording) return
        val file = eventsFile ?: return
        if (recordCount >= maxRecords || writtenBytes >= maxBytes) {
            stopSession()
            return
        }
        val line = JSONObject().apply {
            put("monotonic_ms", entry.monotonicElapsedMs)
            put("cam_seq", entry.cameraFrameSequence ?: JSONObject.NULL)
            put("cam_ts_ms", entry.cameraFrameTimestampMs ?: JSONObject.NULL)
            put("cam_jpeg", entry.cameraJpegPath ?: JSONObject.NULL)
            put("tof_ts_ms", entry.tofTimestampMs ?: JSONObject.NULL)
            put("raw_tof_mm", entry.rawTofDistancesMm?.let { JSONArray(it.toList()) } ?: JSONObject.NULL)
            put("raw_tof_val", entry.rawTofValidity?.let { JSONArray(it.toList()) } ?: JSONObject.NULL)
            entry.imuSample?.let { imu ->
                put(
                    "imu",
                    JSONObject().apply {
                        put("seq", imu.sequence)
                        put("ts_ms", imu.deviceTimestampMs)
                        put("ax", imu.accelX)
                        put("ay", imu.accelY)
                        put("az", imu.accelZ)
                        put("gx", imu.gyroX)
                        put("gy", imu.gyroY)
                        put("gz", imu.gyroZ)
                    }
                )
            }
        }.toString() + "\n"
        val bytes = line.toByteArray(Charsets.UTF_8)
        if (writtenBytes + bytes.size > maxBytes) {
            stopSession()
            return
        }
        file.appendText(line)
        writtenBytes += bytes.size
        recordCount++
    }

    override fun stopSession(): File? {
        isRecording = false
        val dir = activeDir
        activeDir = null
        eventsFile = null
        return dir
    }

    fun deleteSession(sessionDir: File): Boolean = sessionDir.deleteRecursively()
}

class LocalJsonlReplaySource : OfflineReplaySource {
    override fun loadSession(sessionDir: File): List<SyncFrameRecord> {
        val file = File(sessionDir, "events.jsonl")
        if (!file.exists()) return emptyList()
        return file.readLines().mapNotNull { line ->
            if (line.isBlank()) return@mapNotNull null
            runCatching {
                val obj = JSONObject(line)
                val tofArr = obj.optJSONArray("raw_tof_mm")?.let { arr ->
                    IntArray(arr.length()) { arr.optInt(it, -1) }
                }
                val valArr = obj.optJSONArray("raw_tof_val")?.let { arr ->
                    IntArray(arr.length()) { arr.optInt(it, -1) }
                }
                val imu = obj.optJSONObject("imu")?.let { io ->
                    ImuSample(
                        sequence = io.optLong("seq"),
                        deviceTimestampMs = io.optLong("ts_ms"),
                        receivedAtElapsedMs = obj.optLong("monotonic_ms"),
                        accelX = io.optDouble("ax").toFloat(),
                        accelY = io.optDouble("ay").toFloat(),
                        accelZ = io.optDouble("az").toFloat(),
                        gyroX = io.optDouble("gx").toFloat(),
                        gyroY = io.optDouble("gy").toFloat(),
                        gyroZ = io.optDouble("gz").toFloat()
                    )
                }
                SyncFrameRecord(
                    monotonicElapsedMs = obj.optLong("monotonic_ms"),
                    cameraFrameSequence = if (obj.isNull("cam_seq")) null else obj.optLong("cam_seq"),
                    cameraFrameTimestampMs = if (obj.isNull("cam_ts_ms")) null else obj.optLong("cam_ts_ms"),
                    cameraJpegPath = if (obj.isNull("cam_jpeg")) null else obj.optString("cam_jpeg"),
                    rawTofDistancesMm = tofArr,
                    rawTofValidity = valArr,
                    tofTimestampMs = if (obj.isNull("tof_ts_ms")) null else obj.optLong("tof_ts_ms"),
                    imuSample = imu
                )
            }.getOrNull()
        }
    }
}

interface ReplaySpeechSink {
    fun onSpoken(timestampMs: Long, message: String, priority: String, hazardId: String?)
}
