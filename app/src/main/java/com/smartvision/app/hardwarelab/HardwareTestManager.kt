package com.smartvision.app.hardwarelab

import android.content.Context
import com.smartvision.app.connectivity.HardwareConnectionManager
import com.smartvision.app.domain.models.ComponentTestResult
import com.smartvision.app.domain.models.DetectionResult
import com.smartvision.app.domain.models.HardwareSelfTestReport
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
    private val guidanceEngine: com.smartvision.app.guidance.GuidanceEngine
) {
    private val _lastExportPath = MutableStateFlow<String?>(null)
    val lastExportPath: StateFlow<String?> = _lastExportPath.asStateFlow()

    private val _lastSingleTestResult = MutableStateFlow<ComponentTestResult?>(null)
    val lastSingleTestResult: StateFlow<ComponentTestResult?> = _lastSingleTestResult.asStateFlow()

    private val _lastTestDetections = MutableStateFlow<List<DetectionResult>>(emptyList())
    val lastTestDetections: StateFlow<List<DetectionResult>> = _lastTestDetections.asStateFlow()

    val syncFrameRecorder: SyncFrameRecorder = DeferredSyncSessionRecorder()

    fun captureEngineeringDiagnostics(): EngineeringDiagnosticsSnapshot =
        hardwareConnectionManager.captureEngineeringDiagnostics().copy(
            lastHazardToTtsDispatchMs = guidanceEngine.lastHazardToTtsDispatchMs.value
        )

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
        val report = selfTestRunner.latestReport.value ?: selfTestRunner.runAllTests()
        val file = reportExporter.writeReportFile(report, format)
        _lastExportPath.value = file.absolutePath
        return file.absolutePath
    }
}
