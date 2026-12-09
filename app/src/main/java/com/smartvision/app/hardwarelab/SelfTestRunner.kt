package com.smartvision.app.hardwarelab

import com.smartvision.app.connectivity.HardwareConnectionManager
import com.smartvision.app.core.utilities.TimeUtils
import com.smartvision.app.domain.models.ComponentTestResult
import com.smartvision.app.domain.models.HardwareSelfTestReport
import com.smartvision.app.domain.models.LogSeverity
import com.smartvision.app.domain.repositories.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Executes the sequential Run All Tests pipeline across XIAO ESP32-S3 Sense, BLE, Wi-Fi,
 * Camera, VL53L5CX, LSM6DS0, Bluetooth Earbuds, and Battery Telemetry.
 */
@Singleton
class SelfTestRunner @Inject constructor(
    private val hardwareConnectionManager: HardwareConnectionManager,
    private val settingsRepository: SettingsRepository,
    private val boardTester: BoardTester,
    private val bluetoothTester: BluetoothTester,
    private val wifiTester: WifiTester,
    private val cameraTester: CameraTester,
    private val tofSensorTester: TofSensorTester,
    private val imuTester: ImuTester,
    private val audioTester: AudioTester,
    private val powerMonitor: PowerMonitor,
    private val serialMonitorManager: SerialMonitorManager
) {
    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _latestReport = MutableStateFlow<HardwareSelfTestReport?>(null)
    val latestReport: StateFlow<HardwareSelfTestReport?> = _latestReport.asStateFlow()

    suspend fun runAllTests(): HardwareSelfTestReport {
        _isRunning.value = true
        val settings = settingsRepository.settings.first()
        val isSim = settings.hardwareMode.isSimulated
        serialMonitorManager.appendLocalLog(
            LogSeverity.INFO,
            "Starting sequential Hardware Self-Test (${settings.hardwareMode.label})...",
            isSimulated = isSim
        )

        val results = mutableListOf<ComponentTestResult>()
        results.add(boardTester.runBoardTest())
        results.add(bluetoothTester.runBleTest())
        results.add(wifiTester.runWifiTest(settings.esp32CameraUrl))
        results.add(cameraTester.runCameraTest())
        results.add(tofSensorTester.runTofCheck())
        results.add(imuTester.runStationaryCheck())
        results.add(audioTester.runAudioDiagnostic())
        results.add(powerMonitor.inspectPowerTelemetry())

        val sensorFrame = hardwareConnectionManager.sensorData.value
        val camMetrics = hardwareConnectionManager.cameraMetrics.value

        val limitations = buildList {
            if (isSim) {
                add("Test executed under ${settings.hardwareMode.label}; readings are SIMULATED.")
            } else {
                add("Physical verification requires connected XIAO ESP32-S3 Sense firmware.")
            }
            add("LSM6DS0 lacks a magnetometer; yaw is relative only.")
            add("Battery telemetry is omitted when not supported by circuit/firmware.")
        }

        val report = HardwareSelfTestReport(
            generatedAtIso = TimeUtils.formatIso(),
            testModeLabel = settings.hardwareMode.label,
            firmwareVersion = sensorFrame.telemetry?.firmwareVersion,
            results = results,
            packetRateHz = sensorFrame.packetRateHz,
            packetLossPercent = sensorFrame.estimatedPacketLossPercent,
            cameraFps = camMetrics.fps,
            cameraResolution = if (camMetrics.width > 0) "${camMetrics.width}x${camMetrics.height}" else "N/A",
            knownLimitations = limitations
        )
        _latestReport.value = report
        _isRunning.value = false

        serialMonitorManager.appendLocalLog(
            LogSeverity.INFO,
            "Hardware Self-Test complete: ${results.count { it.status.name == "PASS" }}/${results.size} PASS.",
            isSimulated = isSim
        )
        return report
    }
}
