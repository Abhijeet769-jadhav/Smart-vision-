package com.smartvision.app.hardwarelab

import android.content.Context
import com.smartvision.app.ai.ModelManager
import com.smartvision.app.ai.SensorFusionEngine
import com.smartvision.app.connectivity.HardwareConnectionManager
import com.smartvision.app.domain.models.ComponentTestResult
import com.smartvision.app.domain.models.DetectionResult
import com.smartvision.app.domain.models.HardwareSelfTestReport
import com.smartvision.app.guidance.GuidanceEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates Hardware Test screen diagnostics without background serial/plotter loops.
 */
@Singleton
class HardwareTestManager @Inject constructor(
    @ApplicationContext private val context: Context,
    val hardwareConnectionManager: HardwareConnectionManager,
    val selfTestRunner: SelfTestRunner,
    val reportExporter: DiagnosticReportExporter,
    val esp32ConnectionTester: Esp32ConnectionTester,
    val cameraTester: CameraTester,
    val tofSensorTester: TofSensorTester,
    val imuTester: ImuTester,
    val objectDetectionTester: ObjectDetectionTester,
    val audioAndMicTester: AudioAndMicTester,
    private val guidanceEngine: GuidanceEngine,
    private val sensorFusionEngine: SensorFusionEngine,
    private val modelManager: ModelManager,
    val decisionTraceBuffer: DecisionTraceBuffer
) {
    private val _lastExportPath = MutableStateFlow<String?>(null)
    val lastExportPath: StateFlow<String?> = _lastExportPath.asStateFlow()

    private val _lastSingleTestResult = MutableStateFlow<ComponentTestResult?>(null)
    val lastSingleTestResult: StateFlow<ComponentTestResult?> = _lastSingleTestResult.asStateFlow()

    private val _lastTestDetections = MutableStateFlow<List<DetectionResult>>(emptyList())
    val lastTestDetections: StateFlow<List<DetectionResult>> = _lastTestDetections.asStateFlow()

    private val _engineeringDiagnostics = MutableStateFlow<EngineeringDiagnosticsSnapshot?>(null)
    val engineeringDiagnostics: StateFlow<EngineeringDiagnosticsSnapshot?> = _engineeringDiagnostics.asStateFlow()

    val syncFrameRecorder: SyncFrameRecorder = LocalJsonlSessionRecorder()
    private val _recordingSessionPath = MutableStateFlow<String?>(null)
    val recordingSessionPath: StateFlow<String?> = _recordingSessionPath.asStateFlow()
    private val _shadowFusionEnabled = MutableStateFlow(false)
    val shadowFusionEnabled: StateFlow<Boolean> = _shadowFusionEnabled.asStateFlow()
    private val _lastCalibrationMessage = MutableStateFlow<String?>(null)
    val lastCalibrationMessage: StateFlow<String?> = _lastCalibrationMessage.asStateFlow()

    val contextReviewSnapshot: StateFlow<com.smartvision.app.guidance.ContextReviewSnapshot> =
        guidanceEngine.contextReviewSnapshot

    private val _calibrationAssistantState = MutableStateFlow(CalibrationAssistantState())
    val calibrationAssistantState: StateFlow<CalibrationAssistantState> = _calibrationAssistantState.asStateFlow()

    fun runSyntheticContextCheck() = guidanceEngine.runSyntheticContextCheck()

    fun cycleCalibrationReferenceMm() {
        val cur = _calibrationAssistantState.value.referenceDistanceMm
        val presets = CalibrationAssistantState.REFERENCE_PRESETS_MM
        val next = presets[(presets.indexOf(cur) + 1) % presets.size]
        _calibrationAssistantState.value = _calibrationAssistantState.value.copy(referenceDistanceMm = next)
    }

    fun adjustCameraTofHorizontalOffset(delta: Float) {
        val cur = _calibrationAssistantState.value
        val next = (cur.horizontalOffsetFraction + delta).coerceIn(-0.25f, 0.25f)
        _calibrationAssistantState.value = cur.copy(horizontalOffsetFraction = next)
    }

    fun verifyGravityAndUnits(): GravityCheckResult {
        val (ax, ay, az) = hardwareConnectionManager.rawAccelSnapshot()
        val result = CalibrationAssistant.evaluateGravity(ax, ay, az)
        val cur = _calibrationAssistantState.value
        _calibrationAssistantState.value = cur.copy(
            imuUnitsVerified = result.accepted,
            detectedAccelScaleToSi = result.accelScaleToSi,
            detectedUnitLabel = result.unitLabel,
            gravityAxisLabel = result.dominantAxis,
            gravityCheckMessage = result.message,
            statusMessage = if (result.accepted) {
                "Gravity verified (${result.unitLabel}). Record L/C/R targets."
            } else {
                "Gravity check failed — calibration remains UNVERIFIED."
            }
        )
        return result
    }

    fun recordCalibrationTarget(side: String, mapping: com.smartvision.app.core.config.TofZoneMappingConfig): TargetMeasurement? {
        val cur = _calibrationAssistantState.value
        val raw = hardwareConnectionManager.captureEngineeringDiagnostics().rawTofDistancesMm
        val m = CalibrationAssistant.recordTargetMeasurement(side, cur.referenceDistanceMm, raw, mapping)
        if (m == null) {
            _calibrationAssistantState.value = cur.copy(
                statusMessage = "No valid ToF zones in $side at ${cur.referenceDistanceMm} mm."
            )
            return null
        }
        val updated = cur.measurements + (side to m)
        val residual = CalibrationAssistant.computeMeanAbsResidualMm(updated)
        val next = cur.copy(
            measurements = updated,
            meanAbsResidualMm = residual
        )
        _calibrationAssistantState.value = next.copy(
            statusMessage = "Recorded $side=${m.measuredMm} mm (err=${m.errorMm} mm, ${m.validZonesInSide} zones). " +
                if (next.canMarkVerified) "Ready to Save Verified Calibration." else "Continue checking remaining sides."
        )
        return m
    }

    fun resetCalibrationAssistant() {
        _calibrationAssistantState.value = CalibrationAssistantState()
    }

    fun setShadowFusionEnabled(enabled: Boolean) {
        _shadowFusionEnabled.value = enabled
        sensorFusionEngine.shadowFusionEnabled = enabled
    }

    fun captureImuBias(): com.smartvision.app.connectivity.BiasCalibrationResult {
        val res = hardwareConnectionManager.captureImuStationaryBiasWithDetails()
        _lastCalibrationMessage.value = res.message
        return res
    }

    fun zeroImuReference() {
        hardwareConnectionManager.zeroImuReference()
        _lastCalibrationMessage.value = "IMU zero reference set (yaw drift remains uncertain)."
    }

    fun resetImuCalibration() {
        hardwareConnectionManager.resetImuCalibration()
        _lastCalibrationMessage.value = "IMU bias and zero offsets reset."
    }

    fun startOptInRecording(): String? {
        val dir = java.io.File(context.filesDir, "validation_sessions/sess_${System.currentTimeMillis()}")
        val ok = (syncFrameRecorder as? LocalJsonlSessionRecorder)?.startSession(
            outputDir = dir,
            manifestMetadata = mapOf(
                "version_name" to com.smartvision.app.BuildConfig.VERSION_NAME,
                "model" to modelManager.diagnostics.value.modelPath,
                "shadow_fusion" to _shadowFusionEnabled.value.toString()
            )
        ) ?: false
        return if (ok) {
            _recordingSessionPath.value = dir.absolutePath
            dir.absolutePath
        } else null
    }

    fun recordCurrentSnapshotIfActive() {
        if (!syncFrameRecorder.isRecording) return
        val diag = captureEngineeringDiagnostics()
        val cam = hardwareConnectionManager.latestCameraFrame.value
        val imu = hardwareConnectionManager.sensorData.value.imu
        syncFrameRecorder.record(
            SyncFrameRecord(
                monotonicElapsedMs = diag.capturedAtElapsedMs,
                cameraFrameSequence = cam?.sequence,
                cameraFrameTimestampMs = cam?.timestampElapsedMs,
                cameraJpegPath = null, // No raw camera media written by default
                rawTofDistancesMm = diag.rawTofDistancesMm,
                rawTofValidity = diag.rawTofValidity,
                tofTimestampMs = diag.rawTofReceivedElapsedMs.takeIf { it > 0L },
                imuSample = imu
            )
        )
    }

    fun stopOptInRecording(): String? {
        val dir = syncFrameRecorder.stopSession()
        return dir?.absolutePath ?: _recordingSessionPath.value
    }

    fun deleteLastRecordedSession() {
        val path = _recordingSessionPath.value ?: return
        runCatching { (syncFrameRecorder as? LocalJsonlSessionRecorder)?.deleteSession(java.io.File(path)) }
        _recordingSessionPath.value = null
    }

    fun captureEngineeringDiagnostics(): EngineeringDiagnosticsSnapshot {
        val base = hardwareConnectionManager.captureEngineeringDiagnostics()
        val fusion = sensorFusionEngine.snapshot.value
        val modelDiag = modelManager.diagnostics.value
        val hazard = fusion.activeHazard ?: guidanceEngine.latestHazard.value
        return base.copy(
            inferenceLatencyMs = fusion.inferenceLatencyMs.takeIf { it > 0L } ?: modelDiag.lastInferenceMs,
            aiFps = fusion.aiFps.takeIf { it > 0f } ?: modelDiag.aiFps,
            activeResolution = modelDiag.activeInputSize,
            accelerationBackend = modelDiag.accelerationMode,
            modelInputDataType = modelDiag.inputDataType,
            modelOutputDataType = modelDiag.outputDataType,
            hazardRiskLevel = hazard?.riskLevel?.name ?: "NONE",
            hazardDirection = hazard?.direction?.name ?: "NONE",
            hazardObjectLabel = hazard?.objectLabel,
            hazardDistanceMm = hazard?.distanceMm,
            hazardDistanceReliable = hazard?.distanceReliable ?: false,
            hazardSpokenMessage = hazard?.spokenMessage,
            lastHazardToTtsDispatchMs = guidanceEngine.lastHazardToTtsDispatchMs.value,
            contextReview = guidanceEngine.contextReviewSnapshot.value
        ).also {
            _engineeringDiagnostics.value = it
        }
    }

    suspend fun runAllTests(): HardwareSelfTestReport = selfTestRunner.runAllTests()

    suspend fun runEsp32ConnectionTest(host: String): ComponentTestResult {
        val res = esp32ConnectionTester.runConnectionTest(host)
        _lastSingleTestResult.value = res
        return res
    }

    suspend fun runCameraTest(): ComponentTestResult {
        val res = cameraTester.runCameraTest()
        _lastSingleTestResult.value = res
        return res
    }

    suspend fun runObjectDetectionTest(): ComponentTestResult {
        val (res, dets) = objectDetectionTester.runObjectDetectionCheck()
        _lastSingleTestResult.value = res
        _lastTestDetections.value = dets
        return res
    }

    fun runTofCheck(knownDistanceCm: Int? = null): ComponentTestResult {
        val res = tofSensorTester.runTofCheck(knownDistanceCm)
        _lastSingleTestResult.value = res
        return res
    }

    suspend fun runImuCheck(): ComponentTestResult {
        val res = imuTester.runStationaryCheck()
        _lastSingleTestResult.value = res
        return res
    }

    fun runAudioTest(): ComponentTestResult {
        audioAndMicTester.speakTestTone()
        val res = audioAndMicTester.runAudioCheck()
        _lastSingleTestResult.value = res
        return res
    }

    fun runMicrophoneCheck(): ComponentTestResult {
        val res = audioAndMicTester.runMicrophoneCheck(context)
        _lastSingleTestResult.value = res
        return res
    }

    suspend fun exportReport(format: ReportExportFormat): String {
        val diag = captureEngineeringDiagnostics()
        val baseReport = selfTestRunner.latestReport.value ?: selfTestRunner.runAllTests()
        val report = baseReport.copy(engineeringDiagnostics = diag)
        val file = reportExporter.writeReportFile(report, format)
        _lastExportPath.value = file.absolutePath
        return file.absolutePath
    }
}
