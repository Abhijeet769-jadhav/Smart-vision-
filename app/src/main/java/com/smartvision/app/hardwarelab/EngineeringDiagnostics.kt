package com.smartvision.app.hardwarelab

import com.smartvision.app.domain.models.ImuSample
import com.smartvision.app.guidance.ContextReviewSnapshot
import java.io.File

/**
 * Raw engineering diagnostic snapshot preserving unfiltered VL53L5CX readings,
 * Wi-Fi network selection, HTTP latency, sensor freshness, frame age, and recovery metrics
 * for investigations of SV-04, SV-06 (thin-obstacle rejection), and SV-07 (network routing).
 */
data class EngineeringDiagnosticsSnapshot(
    val capturedAtElapsedMs: Long,
    val selectedNetworkInfo: String,
    val sensorHttpLatencyMs: Long,
    val sensorFreshnessMs: Long?,
    val consecutiveSensorErrors: Int,
    val totalWifiRecoveries: Int,
    val identicalSensorPayloadCount: Int = 0,
    val cameraFrameAgeMs: Long?,
    val cameraDecodeLatencyMs: Long,
    val cameraRetryCount: Int,
    val inferenceLatencyMs: Long = 0L,
    val aiFps: Float = 0f,
    val activeResolution: Int = 320,
    val accelerationBackend: String = "Uninitialized",
    val modelInputDataType: String = "N/A",
    val modelOutputDataType: String = "N/A",
    val hazardRiskLevel: String = "NONE",
    val hazardDirection: String = "NONE",
    val hazardObjectLabel: String? = null,
    val hazardDistanceMm: Int? = null,
    val hazardDistanceReliable: Boolean = false,
    val hazardSpokenMessage: String? = null,
    val lastHazardToTtsDispatchMs: Long = 0L,
    val hardwareCaptureTimestampStatus: String = "UNKNOWN (Android elapsedRealtime receive/SOI time only)",
    val rawTofDistancesMm: IntArray?,
    val rawTofValidity: IntArray?,
    val rawTofReceivedElapsedMs: Long,
    val contextReview: ContextReviewSnapshot? = null,
    val androidResponseSequence: Long = 0L,
    val timestampSource: String = "ANDROID_RECEIVE_ONLY",
    val sensorHealthSummary: String = "WAITING"
)

/**
 * Schema contract for synchronized Camera + Raw ToF + IMU recording and offline replay.
 * Full recorder/player implementation is deferred to the next validation-tool phase.
 */
data class SyncFrameRecord(
    val monotonicElapsedMs: Long,
    val cameraFrameSequence: Long?,
    val cameraFrameTimestampMs: Long?,
    val cameraJpegPath: String?,
    val rawTofDistancesMm: IntArray?,
    val rawTofValidity: IntArray?,
    val tofTimestampMs: Long?,
    val imuSample: ImuSample?
)

interface SyncFrameRecorder {
    val isRecording: Boolean
    fun startSession(outputDir: File): Boolean
    fun record(entry: SyncFrameRecord)
    fun stopSession(): File?
}

interface OfflineReplaySource {
    fun loadSession(sessionDir: File): List<SyncFrameRecord>
}

/**
 * Placeholder recorder wired for Hardware Test Lab readiness without active disk I/O overhead.
 */
class DeferredSyncSessionRecorder : SyncFrameRecorder {
    override var isRecording: Boolean = false
        private set

    override fun startSession(outputDir: File): Boolean {
        isRecording = false
        return false
    }

    override fun record(entry: SyncFrameRecord) {
        // Deferred to next validation-tool phase.
    }

    override fun stopSession(): File? {
        isRecording = false
        return null
    }
}
