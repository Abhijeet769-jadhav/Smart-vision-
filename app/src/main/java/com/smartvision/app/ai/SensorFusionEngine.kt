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
import com.smartvision.app.hardwarelab.DecisionTraceBuffer
import com.smartvision.app.hardwarelab.DecisionTraceEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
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
    private val performanceProfileManager: PerformanceProfileManager,
    private val decisionTraceBuffer: DecisionTraceBuffer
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
    private var watchdogJob: Job? = null
    private var cameraSlot: com.smartvision.fusion.LatestCameraFrame<com.smartvision.app.domain.models.CameraFrame>? = null
    private var latestTofFrame: com.smartvision.app.domain.models.TofFrame? = null
    @Volatile
    var shadowFusionEnabled: Boolean = false
    @Volatile
    var currentSessionId: String = "idle"
    @Volatile
    var onCalibratedVision: ((com.smartvision.fusion.WalkingFusion.Vision?) -> Unit)? = null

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
                val phoneOnly = hardwareConnectionManager.currentMode.value == OperatingHardwareMode.PHONE_CAMERA_ONLY
                val rawTof = if (phoneOnly) null else sensorFrame.tof
                latestTofFrame = rawTof
                val summary = rawTof?.let {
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
                    imuSample = if (phoneOnly) null else sensorFrame.imu,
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
                    imuSample = if (phoneOnly) null else sensorFrame.imu,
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

        // Expire stale ToF state even when the stream stops completely
        watchdogJob = scope.launch {
            while (isActive) {
                delay(500L)
                val now = SystemClock.elapsedRealtime()
                val expired = tofProcessor.expireIfStale(now)
                if (expired != null && !expired.isFresh && latestTofSummary?.isFresh == true) {
                    latestTofSummary = expired
                    latestTofFrame = null
                    _snapshot.value = _snapshot.value.copy(
                        tofSummary = expired,
                        activeHazard = null,
                        degradedReasons = computeDegradedReasons(expired, modelManager.diagnostics.value.status)
                    )
                }
            }
        }

        val slot = com.smartvision.fusion.LatestCameraFrame<com.smartvision.app.domain.models.CameraFrame>(
            scope = CoroutineScope(SupervisorJob() + aiDispatcher),
            release = { /* Shared StateFlow bitmap may still be displayed by Preview; never recycle here */ },
            infer = { frame -> processCameraFrame(frame) }
        )
        cameraSlot = slot

        cameraJob = scope.launch {
            hardwareConnectionManager.latestCameraFrame.collect { frame ->
                if (frame != null) {
                    slot.offer(frame)
                }
            }
        }
    }

    private fun processCameraFrame(frame: com.smartvision.app.domain.models.CameraFrame) {
        if (!_isRunning.value) return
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
            return
        }
        lastInferenceAtMs = nowBefore

        val modelStatus = modelManager.ensureInitialized()
        val rawDetections = runCatching {
            if (modelStatus == AiModelStatus.READY) {
                val trackerFloor = minOf(0.22f, latestSettings.detectionConfidenceThreshold)
                modelManager.detectFrame(
                    bitmap = frame.bitmap,
                    confidenceThreshold = trackerFloor,
                    horizontalOffsetFraction = latestSettings.calibration.horizontalOffsetFraction
                )
            } else {
                emptyList()
            }
        }.getOrElse { emptyList() }

        val trackedDetections = byteTracker.update(rawDetections, frame.timestampElapsedMs)
            .filter { it.confidence >= latestSettings.detectionConfidenceThreshold || it.trackId != null }

        lastFrameTimestampMs = frame.timestampElapsedMs
        val now = SystemClock.elapsedRealtime()
        val phoneOnly = hardwareConnectionManager.currentMode.value == OperatingHardwareMode.PHONE_CAMERA_ONLY
        val (associated, hazard) = obstacleAnalyzer.associateAndAnalyze(
            detections = trackedDetections,
            tofSummary = if (phoneOnly) null else latestTofSummary,
            imuSample = if (phoneOnly) null else hardwareConnectionManager.sensorData.value.imu,
            thresholdsCm = latestSettings.distanceThresholdsCm,
            cameraProvenance = frame.provenance,
            verbosity = latestSettings.warningVerbosity,
            calibration = latestSettings.calibration,
            frameTimestampElapsedMs = frame.timestampElapsedMs,
            nowElapsedMs = now
        )
        latestDetections = associated

        // Forward ONLY a single calibrated unambiguous association to WalkingFusion; otherwise null
        val calibratedVision = if (!phoneOnly && latestSettings.calibration.calibrationVerified) {
            val (shadowDets, _) = obstacleAnalyzer.evaluateCalibratedShadow(
                detections = trackedDetections,
                tofFrame = latestTofFrame,
                calibration = latestSettings.calibration,
                frameTimestampElapsedMs = frame.timestampElapsedMs
            )
            val uniqueMatched = shadowDets.filter { it.distanceCertain && it.associatedZones.isNotEmpty() }
            if (uniqueMatched.size == 1) {
                val u = uniqueMatched.first()
                var mask = 0L
                for (z in u.associatedZones) {
                    if (z in 0..63) mask = mask or (1L shl z)
                }
                if (mask != 0L) {
                    com.smartvision.fusion.WalkingFusion.Vision(frame.timestampElapsedMs, mask, u.label, true)
                } else null
            } else null
        } else null
        onCalibratedVision?.invoke(calibratedVision)

        val (shadowDets, shadowNote) = if (shadowFusionEnabled && !phoneOnly) {
            obstacleAnalyzer.evaluateCalibratedShadow(
                detections = trackedDetections,
                tofFrame = latestTofFrame,
                calibration = latestSettings.calibration,
                frameTimestampElapsedMs = frame.timestampElapsedMs
            )
        } else {
            emptyList<DetectionResult>() to null
        }

        if (shadowNote != null) {
            decisionTraceBuffer.record(
                DecisionTraceEntry(
                    sessionId = currentSessionId,
                    frameId = frame.sequence,
                    acquisitionId = latestTofFrame?.sequence,
                    trackId = hazard?.trackId,
                    hazardId = hazard?.hazardId,
                    utteranceId = null,
                    sourceType = "shadow_fusion",
                    monotonicElapsedMs = now,
                    sourceTimestampMs = frame.timestampElapsedMs,
                    confidence = hazard?.rangeConfidence,
                    validityProvenance = latestTofFrame?.acquisitionFreshness?.name ?: "NO_TOF",
                    associationReason = shadowNote,
                    riskBefore = "NONE",
                    riskAfter = hazard?.riskLevel?.name ?: "NONE",
                    suppressionReason = null,
                    queueAgeMs = null,
                    outputMessage = null
                )
            )
        }

        val diag = modelManager.diagnostics.value
        _snapshot.value = SensorFusionSnapshot(
            detections = associated,
            shadowDetections = shadowDets,
            shadowComparisonNote = shadowNote,
            activeTrackCount = byteTracker.activeTrackCount(),
            activeResolution = diag.activeInputSize,
            accelerationBackend = diag.accelerationMode,
            tofSummary = if (phoneOnly) null else latestTofSummary,
            imuSample = if (phoneOnly) null else hardwareConnectionManager.sensorData.value.imu,
            activeHazard = hazard,
            inferenceLatencyMs = diag.lastInferenceMs,
            aiFps = diag.aiFps,
            aiModelStatus = diag.status,
            degradedReasons = computeDegradedReasons(latestTofSummary, diag.status)
        )
    }

    fun stop() {
        _isRunning.value = false
        sensorJob?.cancel()
        cameraJob?.cancel()
        cameraSlot?.stop()
        cameraSlot = null
        watchdogJob?.cancel()
        sensorJob = null
        cameraJob = null
        watchdogJob = null
        onCalibratedVision = null
        latestDetections = emptyList()
        latestTofFrame = null
        latestTofSummary = null
        byteTracker.reset()
        tofProcessor.reset()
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
