package com.smartvision.app.hardwarelab

import android.content.Context
import com.smartvision.app.connectivity.HardwareConnectionManager
import com.smartvision.app.core.utilities.TimeUtils
import com.smartvision.app.domain.models.ComponentTestResult
import com.smartvision.app.domain.models.ComponentTestStatus
import com.smartvision.app.domain.models.HardwareSelfTestReport
import com.smartvision.app.domain.repositories.SettingsRepository
import com.smartvision.app.navigation.NavigationEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Executes the sequential Run All Tests pipeline using real connected hardware/platform APIs only.
 */
@Singleton
class SelfTestRunner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val hardwareConnectionManager: HardwareConnectionManager,
    private val settingsRepository: SettingsRepository,
    private val navigationEngine: NavigationEngine,
    private val esp32ConnectionTester: Esp32ConnectionTester,
    private val cameraTester: CameraTester,
    private val tofSensorTester: TofSensorTester,
    private val imuTester: ImuTester,
    private val objectDetectionTester: ObjectDetectionTester,
    private val audioAndMicTester: AudioAndMicTester
) {
    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _latestReport = MutableStateFlow<HardwareSelfTestReport?>(null)
    val latestReport: StateFlow<HardwareSelfTestReport?> = _latestReport.asStateFlow()

    suspend fun runAllTests(): HardwareSelfTestReport {
        _isRunning.value = true
        val settings = settingsRepository.settings.value

        val results = mutableListOf<ComponentTestResult>()
        results.add(esp32ConnectionTester.runConnectionTest(settings.esp32Host))
        results.add(cameraTester.runCameraTest())
        results.add(tofSensorTester.runTofCheck())
        results.add(imuTester.runStationaryCheck())
        results.add(objectDetectionTester.runObjectDetectionCheck().first)
        results.add(audioAndMicTester.runAudioCheck())
        results.add(audioAndMicTester.runMicrophoneCheck(context))

        val loc = navigationEngine.state.value.currentLocation
        val gpsResult = ComponentTestResult(
            componentName = "GPS Location",
            status = if (loc != null) ComponentTestStatus.WORKING else ComponentTestStatus.NOT_VERIFIED,
            details = if (loc != null) {
                "Fix via ${loc.provider} (±${loc.accuracyMeters.toInt()}m), Internet=${navigationEngine.isInternetAvailable()}"
            } else {
                "Waiting for GPS fix; Internet=${navigationEngine.isInternetAvailable()}"
            }
        )
        results.add(gpsResult)

        val sensorFrame = hardwareConnectionManager.sensorData.value
        val camMetrics = hardwareConnectionManager.cameraMetrics.value

        val report = HardwareSelfTestReport(
            generatedAtIso = TimeUtils.formatIso(),
            testModeLabel = settings.hardwareMode.label,
            results = results,
            packetRateHz = sensorFrame.packetRateHz,
            cameraFps = camMetrics.fps,
            cameraResolution = if (camMetrics.width > 0) "${camMetrics.width}x${camMetrics.height}" else "Unavailable",
            knownLimitations = listOf(
                "Physical verification requires live XIAO ESP32-S3 Sense connected on local Wi-Fi.",
                "ESP32 hardware capture timestamps are UNKNOWN; timing uses Android elapsedRealtime receive/SOI time.",
                "Current firmware does not expose battery voltage or hardware ready flags.",
                "Synchronized recording and offline replay are deferred."
            ),
            engineeringDiagnostics = hardwareConnectionManager.captureEngineeringDiagnostics()
        )
        _latestReport.value = report
        _isRunning.value = false
        return report
    }
}
