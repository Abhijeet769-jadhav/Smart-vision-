package com.smartvision.app.ai

import android.os.SystemClock
import com.smartvision.app.connectivity.HardwareConnectionManager
import com.smartvision.app.connectivity.TofProcessor
import com.smartvision.app.core.config.AppSettings
import com.smartvision.app.core.config.OperatingHardwareMode
import com.smartvision.app.domain.models.AiModelStatus
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.domain.models.DetectionResult
import com.smartvision.app.domain.models.SensorFusionSnapshot
import com.smartvision.app.domain.models.TofRegionSummary
import com.smartvision.app.domain.repositories.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Orchestrates synchronized local AI perception and independent ToF proximity analysis.
 * - Uses `collectLatest` on camera frames so only the newest frame is processed (bounded latency).
 * - Runs independent ToF proximity evaluation at ~10 Hz even if camera or AI model is unavailable.
 */
@Singleton
class SensorFusionEngine @Inject constructor(
    private val hardwareConnectionManager: HardwareConnectionManager,
    private val modelManager: ModelManager,
    private val obstacleAnalyzer: ObstacleAnalyzer,
    private val settingsRepository: SettingsRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val tofProcessor = TofProcessor()

    private val _snapshot = MutableStateFlow(SensorFusionSnapshot())
    val snapshot: StateFlow<SensorFusionSnapshot> = _snapshot.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private var latestSettings = AppSettings()
    private var latestTofSummary: TofRegionSummary? = null
    private var latestDetections: List<DetectionResult> = emptyList()
    private var previousFrameLabels: Set<String> = emptySet()

    private var sensorJob: Job? = null
    private var cameraJob: Job? = null

    init {
        scope.launch {
            settingsRepository.settings.collect { latestSettings = it }
        }
    }

    fun start() {
        if (_isRunning.value) return
        _isRunning.value = true
        tofProcessor.reset()
        obstacleAnalyzer.resetHysteresis()
        modelManager.ensureInitialized()

        sensorJob = scope.launch {
            hardwareConnectionManager.sensorData.collect { sensorFrame ->
                val now = SystemClock.elapsedRealtime()
                val summary = sensorFrame.tof?.let { tofProcessor.summarize(it, nowElapsedMs = now) }
                latestTofSummary = summary

                val (_, hazard) = obstacleAnalyzer.associateAndAnalyze(
                    detections = latestDetections,
                    tofSummary = summary,
                    imuSample = sensorFrame.imu,
                    thresholdsCm = latestSettings.distanceThresholdsCm,
                    cameraProvenance = hardwareConnectionManager.cameraMetrics.value.provenance,
                    verbosity = latestSettings.warningVerbosity,
                    nowElapsedMs = now
                )

                val diag = modelManager.diagnostics.value
                _snapshot.value = _snapshot.value.copy(
                    tofSummary = summary,
                    imuSample = sensorFrame.imu,
                    activeHazard = hazard,
                    aiModelStatus = diag.status,
                    inferenceLatencyMs = diag.lastInferenceMs,
                    aiFps = diag.aiFps,
                    degradedReasons = computeDegradedReasons(summary, diag.status)
                )
            }
        }

        cameraJob = scope.launch {
            hardwareConnectionManager.latestCameraFrame.collectLatest { frame ->
                if (frame == null) return@collectLatest
                val modelStatus = modelManager.ensureInitialized()
                val rawDetections = if (modelStatus == AiModelStatus.READY) {
                    modelManager.detectFrame(frame.bitmap, latestSettings.detectionConfidenceThreshold)
                } else {
                    emptyList()
                }

                // Persistence filter: require label seen in consecutive frames unless high confidence (>= 0.65)
                val currentLabels = rawDetections.map { it.label }.toSet()
                val persistentDetections = rawDetections.filter { det ->
                    det.confidence >= 0.65f || det.label in previousFrameLabels
                }
                previousFrameLabels = currentLabels

                val now = SystemClock.elapsedRealtime()
                val (associated, hazard) = obstacleAnalyzer.associateAndAnalyze(
                    detections = persistentDetections,
                    tofSummary = latestTofSummary,
                    imuSample = hardwareConnectionManager.sensorData.value.imu,
                    thresholdsCm = latestSettings.distanceThresholdsCm,
                    cameraProvenance = frame.provenance,
                    verbosity = latestSettings.warningVerbosity,
                    nowElapsedMs = now
                )
                latestDetections = associated

                val diag = modelManager.diagnostics.value
                _snapshot.value = SensorFusionSnapshot(
                    detections = associated,
                    tofSummary = latestTofSummary,
                    imuSample = hardwareConnectionManager.sensorData.value.imu,
                    activeHazard = hazard,
                    inferenceLatencyMs = diag.lastInferenceMs,
                    aiFps = diag.aiFps,
                    aiModelStatus = diag.status,
                    degradedReasons = computeDegradedReasons(latestTofSummary, diag.status)
                )
            }
        }
    }

    fun stop() {
        _isRunning.value = false
        sensorJob?.cancel()
        cameraJob?.cancel()
        sensorJob = null
        cameraJob = null
        latestDetections = emptyList()
        previousFrameLabels = emptySet()
        _snapshot.value = SensorFusionSnapshot(aiModelStatus = modelManager.diagnostics.value.status)
    }

    private fun computeDegradedReasons(
        tofSummary: TofRegionSummary?,
        modelStatus: AiModelStatus
    ): List<String> {
        val reasons = mutableListOf<String>()
        val mode = hardwareConnectionManager.currentMode.value
        val sensorState = hardwareConnectionManager.sensorData.value.connectionState
        val camState = hardwareConnectionManager.cameraMetrics.value.connectionState

        if (mode == OperatingHardwareMode.PHONE_CAMERA_ONLY) {
            reasons.add("Phone CameraX mode: external ToF/IMU hardware unavailable")
        } else {
            when (sensorState) {
                ConnectionState.DISCONNECTED, ConnectionState.ERROR ->
                    reasons.add("Distance/IMU sensors not connected")
                ConnectionState.STALE ->
                    reasons.add("Distance/IMU sensor data is stale")
                else -> if (tofSummary != null && !tofSummary.isFresh) {
                    reasons.add("ToF measurement freshness expired")
                }
            }
        }
        if (camState == ConnectionState.DISCONNECTED || camState == ConnectionState.ERROR) {
            reasons.add("Camera stream disconnected")
        }
        if (modelStatus == AiModelStatus.MODEL_MISSING) {
            reasons.add("Local AI model missing (yolov8n.tflite) — ToF proximity only")
        } else if (modelStatus == AiModelStatus.ERROR) {
            reasons.add("Local AI inference error")
        }
        return reasons
    }
}
