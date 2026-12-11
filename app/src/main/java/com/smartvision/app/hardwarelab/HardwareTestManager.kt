package com.smartvision.app.hardwarelab

import com.smartvision.app.connectivity.HardwareConnectionManager
import com.smartvision.app.domain.models.ComponentTestResult
import com.smartvision.app.domain.models.HardwareSelfTestReport
import com.smartvision.app.domain.models.LogSeverity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Facade aggregating all Hardware Testing Lab capabilities for real hardware diagnostics.
 */
@Singleton
class HardwareTestManager @Inject constructor(
    val hardwareConnectionManager: HardwareConnectionManager,
    val serialMonitorManager: SerialMonitorManager,
    val serialPlotterManager: SerialPlotterManager,
    val diagnosticCommandManager: DiagnosticCommandManager,
    val selfTestRunner: SelfTestRunner,
    val reportExporter: DiagnosticReportExporter,
    val boardTester: BoardTester,
    val cameraTester: CameraTester,
    val tofSensorTester: TofSensorTester,
    val imuTester: ImuTester,
    val bluetoothTester: BluetoothTester,
    val wifiTester: WifiTester,
    val audioTester: AudioTester,
    val powerMonitor: PowerMonitor
) {
    private val _lastExportPath = MutableStateFlow<String?>(null)
    val lastExportPath: StateFlow<String?> = _lastExportPath.asStateFlow()

    private val _lastSingleTestResult = MutableStateFlow<ComponentTestResult?>(null)
    val lastSingleTestResult: StateFlow<ComponentTestResult?> = _lastSingleTestResult.asStateFlow()

    suspend fun runAllTests(): HardwareSelfTestReport = selfTestRunner.runAllTests()

    suspend fun runSingleTest(category: String, knownDistanceCm: Int? = null, streamUrl: String = ""): ComponentTestResult {
        val res = when (category) {
            "board" -> boardTester.runBoardTest()
            "camera" -> cameraTester.runCameraTest()
            "tof" -> tofSensorTester.runTofCheck(knownDistanceCm)
            "imu" -> imuTester.runStationaryCheck()
            "ble" -> bluetoothTester.runBleTest()
            "wifi" -> wifiTester.runWifiTest(streamUrl)
            "audio" -> {
                audioTester.speakTestTone()
                audioTester.runAudioDiagnostic()
            }
            "power" -> powerMonitor.inspectPowerTelemetry()
            else -> boardTester.runBoardTest()
        }
        _lastSingleTestResult.value = res
        serialMonitorManager.appendLocalLog(
            severity = LogSeverity.INFO,
            message = "${res.componentName}: ${res.status.label} - ${res.details}"
        )
        return res
    }

    suspend fun exportReport(format: ReportExportFormat): String {
        val report = selfTestRunner.latestReport.value ?: selfTestRunner.runAllTests()
        val file = reportExporter.writeReportFile(report, format, serialMonitorManager.filteredLogs())
        _lastExportPath.value = file.absolutePath
        serialMonitorManager.appendLocalLog(
            severity = LogSeverity.INFO,
            message = "Exported ${format.name} diagnostic report to ${file.name}"
        )
        return file.absolutePath
    }

    fun exportPlotCsv(): String {
        val csv = serialPlotterManager.exportCsv()
        val file = reportExporter.writeTextFile("smartvision_plot", "csv", csv)
        _lastExportPath.value = file.absolutePath
        serialMonitorManager.appendLocalLog(
            severity = LogSeverity.INFO,
            message = "Exported Serial Plotter CSV to ${file.name}"
        )
        return file.absolutePath
    }

    fun exportSerialLogsTxt(): String {
        val txt = serialMonitorManager.exportLogsAsText()
        val file = reportExporter.writeTextFile("smartvision_serial", "txt", txt)
        _lastExportPath.value = file.absolutePath
        return file.absolutePath
    }
}
