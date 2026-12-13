package com.smartvision.app.ai

import android.os.SystemClock
import com.smartvision.app.ai.tracking.ByteTracker
import com.smartvision.app.connectivity.HardwareConnectionManager
import com.smartvision.app.connectivity.TofProcessor
import com.smartvision.app.core.config.AppSettings
import com.smartvision.app.core.config.OperatingHardwareMode
import com.smartvision.app.core.performance.PerformanceProfileManager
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
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Orchestrates synchronized local AI perception (YOLO26n + ByteTrack), adaptive inference scheduling
 * (driven by PerformanceProfileManager / Android Thermal API), and independent ToF proximity monitoring.
 */
@Singleton
class SensorFusionEngine @Inject constructor(
    private val hardwareConnectionManager: HardwareConnectionManager,
    private val modelManager: ModelManager,
    private val obstacleAnalyzer: ObstacleAnalyzer,
    private val settingsRepository: SettingsRepository,
    private val performanceProfileManager: PerformanceProfileManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val aiDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "SmartVision-AI").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val tofProcessor = TofProcessor()
    private val byteTracker = ByteTracker()

    private val _snapshot = MutableStateFlow(SensorFusionSnapshot())
    val snapshot: StateFlow<SensorFusionSnapshot> = _snapshot.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private var latestSettings = AppSettings()
    private var latestTofSummary: TofRegionSummary? = null
    private var latestDetections: List<DetectionResult> = emptyList()
    private var lastFrameTimestampMs: Long = 0L
    private var lastInferenceAtMs: Long = 0L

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
        byteTracker.reset()
        obstacleAnalyzer.resetHysteresis()
        scope.launch(aiDispatcher) {
            modelManager.ensureInitialized()
        }

        sensorJob = scope.launch {
            hardwareConnectionManager.sensorData.collect { sensorFrame ->
                val now = SystemClock.elapsedRealtime()
                val summary = sensorFrame.tof?.let {
                    tofProcessor.summarize(
                        frame = it,
                        mapping = latestSettings.calibration.zoneMapping,
                        nowElapsedMs = now
                    )
                }
                latestTofSummary = summary

                val (_, hazard) = obstacleAnalyzer.associateAndAnalyze(
                    detections = latestDetections,
                    tofSummary = summary,
                    imuSample = sensorFrame.imu,
                    thresholdsCm = latestSettings.distanceThresholdsCm,
                    cameraProvenance = hardwareConnectionManager.cameraMetrics.value.provenance,
                    verbosity = latestSettings.warningVerbosity,
                    calibration = latestSettings.calibration,
                    frameTimestampElapsedMs = lastFrameTimestampMs,
                    nowElapsedMs = now
                )

                val diag = modelManager.diagnostics.value
                _snapshot.value = _snapshot.value.copy(
                    tofSummary = summary,
                    imuSample = sensorFrame.imu,
                    activeHazard = hazard,
                    activeTrackCount = byteTracker.activeTrackCount(),
                    activeResolution = diag.activeInputSize,
                    accelerationBackend = diag.accelerationMode,
                    aiModelStatus = diag.status,
                    inferenceLatencyMs = diag.lastInferenceMs,
                    aiFps = diag.aiFps,
                    degradedReasons = computeDegradedReasons(summary, diag.status)
                )
            }
        }

        cameraJob = scope.launch(aiDispatcher) {
            hardwareConnectionManager.latestCameraFrame.collectLatest { frame ->
                if (frame == null) return@collectLatest

                // Adaptive Inference Scheduling: pace inference cadence to protect battery & thermals
                performanceProfileManager.refresh()
                val perf = performanceProfileManager.snapshot.value
                val nowBefore = SystemClock.elapsedRealtime()
                val minInterval = if ((latestTofSummary?.minDistanceMm ?: Int.MAX_VALUE) < 1200) {
                    (perf.targetInferenceIntervalMs * 0.7f).toLong().coerceAtLeast(80L)
                } else {
                    perf.targetInferenceIntervalMs
                }
                if (nowBefore - lastInferenceAtMs < minInterval) {
                    return@collectLatest
                }
                lastInferenceAtMs = nowBefore

                val modelStatus = modelManager.ensureInitialized()
                val rawDetections = if (modelStatus == AiModelStatus.READY) {
                    // Use lower threshold (0.22) so ByteTrack Stage 2 can retain occluded low-score tracks
                    val trackerFloor = minOf(0.22f, latestSettings.detectionConfidenceThreshold)
                    modelManager.detectFrame(
                        bitmap = frame.bitmap,
                        confidenceThreshold = trackerFloor,
                        horizontalOffsetFraction = latestSettings.calibration.horizontalOffsetFraction
                    )
                } else {
                    emptyList()
                }

                val trackedDetections = byteTracker.update(rawDetections, frame.timestampElapsedMs)
                    .filter { it.confidence >= latestSettings.detectionConfidenceThreshold || it.trackId != null }

                lastFrameTimestampMs = frame.timestampElapsedMs
                val now = SystemClock.elapsedRealtime()
                val (associated, hazard) = obstacleAnalyzer.associateAndAnalyze(
                    detections = trackedDetections,
                    tofSummary = latestTofSummary,
                    imuSample = hardwareConnectionManager.sensorData.value.imu,
                    thresholdsCm = latestSettings.distanceThresholdsCm,
                    cameraProvenance = frame.provenance,
                    verbosity = latestSettings.warningVerbosity,
                    calibration = latestSettings.calibration,
                    frameTimestampElapsedMs = frame.timestampElapsedMs,
                    nowElapsedMs = now
                )
                latestDetections = associated

                val diag = modelManager.diagnostics.value
                _snapshot.value = SensorFusionSnapshot(
                    detections = associated,
                    activeTrackCount = byteTracker.activeTrackCount(),
                    activeResolution = diag.activeInputSize,
                    accelerationBackend = diag.accelerationMode,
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
        byteTracker.reset()
        scope.launch(aiDispatcher) {
            modelManager.release()
            _snapshot.value = SensorFusionSnapshot(aiModelStatus = modelManager.diagnostics.value.status)
        }
    }

    private fun computeDegradedReasons(
        tofSummary: TofRegionSummary?,
        modelStatus: AiModelStatus
    ): List<String> {
        val reasons = mutableListOf<String>()
        val mode = hardwareConnectionManager.currentMode.value
        val sensorState = hardwareConnectionManager.sensorData.value.connectionState
        val camState = hardwareConnectionManager.cameraMetrics.value.connectionState

        if (modelStatus == AiModelStatus.MODEL_MISSING) {
            reasons.add("YOLO26n model missing")
        } else if (modelStatus == AiModelStatus.ERROR) {
            reasons.add("AI inference error")
        }
        if (mode == OperatingHardwareMode.PHONE_CAMERA_ONLY) {
            reasons.add("Phone Camera Only: external ToF/IMU unavailable")
        } else {
            if (sensorState != ConnectionState.LIVE) {
                reasons.add("ToF/IMU sensors ${sensorState.displayName.lowercase()}")
            } else if (tofSummary != null && !tofSummary.isFresh) {
                reasons.add("ToF readings stale")
            }
        }
        if (camState != ConnectionState.LIVE) {
            reasons.add("Camera ${camState.displayName.lowercase()}")
        }
        if (performanceProfileManager.snapshot.value.thermalStatusCode >= PerformanceProfileManager.THERMAL_MODERATE) {
            reasons.add("Thermal throttling active (${performanceProfileManager.snapshot.value.thermalStatusLabel})")
        }
        return reasons
    }
}
