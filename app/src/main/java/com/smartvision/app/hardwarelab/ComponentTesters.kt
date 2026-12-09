package com.smartvision.app.hardwarelab

import android.os.SystemClock
import com.smartvision.app.audio.BluetoothAudioManager
import com.smartvision.app.audio.SpeechRecognitionManager
import com.smartvision.app.audio.TextToSpeechManager
import com.smartvision.app.connectivity.HardwareConnectionManager
import com.smartvision.app.connectivity.TofProcessor
import com.smartvision.app.core.network.LocalNetworkGuard
import com.smartvision.app.domain.models.ComponentTestResult
import com.smartvision.app.domain.models.ComponentTestStatus
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.domain.models.DataProvenance
import com.smartvision.app.domain.models.DiagnosticCommand
import com.smartvision.app.domain.models.ImuSample
import com.smartvision.app.navigation.NavigationEngine
import kotlinx.coroutines.delay
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.sqrt

@Singleton
class BoardTester @Inject constructor(
    private val hardwareConnectionManager: HardwareConnectionManager,
    private val commandManager: DiagnosticCommandManager
) {
    suspend fun runBoardTest(): ComponentTestResult {
        val frame = hardwareConnectionManager.sensorData.value
        val isSim = hardwareConnectionManager.currentMode.value.isSimulated
        if (frame.connectionState == ConnectionState.DISCONNECTED || frame.connectionState == ConnectionState.ERROR) {
            return ComponentTestResult(
                componentName = "XIAO ESP32-S3 Sense",
                status = ComponentTestStatus.NOT_CONNECTED,
                isSimulated = isSim,
                details = "Board is ${frame.connectionState.displayName}. Connect glasses or enable simulation."
            )
        }
        val t0 = SystemClock.elapsedRealtime()
        val ping = commandManager.execute(DiagnosticCommand.PING)
        val rtt = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(ping.latencyMs)
        val ver = commandManager.execute(DiagnosticCommand.GET_VERSION)
        val fw = frame.telemetry?.firmwareVersion ?: "Unknown"
        val pass = ping.status == "OK"
        return ComponentTestResult(
            componentName = "XIAO ESP32-S3 Sense",
            status = if (pass) ComponentTestStatus.PASS else ComponentTestStatus.FAIL,
            isSimulated = isSim || ping.isSimulated,
            details = if (pass) {
                "FW=$fw, PING RTT=${rtt}ms, Version=${ver.payloadJson.take(64)}"
            } else {
                "PING failed (${ping.status})"
            },
            measuredLatencyMs = rtt
        )
    }
}

@Singleton
class BluetoothTester @Inject constructor(
    private val hardwareConnectionManager: HardwareConnectionManager,
    private val commandManager: DiagnosticCommandManager
) {
    suspend fun runBleTest(): ComponentTestResult {
        val frame = hardwareConnectionManager.sensorData.value
        val isSim = hardwareConnectionManager.currentMode.value.isSimulated
        if (frame.connectionState == ConnectionState.DISCONNECTED) {
            return ComponentTestResult(
                componentName = "BLE Connectivity",
                status = ComponentTestStatus.NOT_CONNECTED,
                isSimulated = isSim,
                details = "BLE not connected."
            )
        }
        val ping = commandManager.execute(DiagnosticCommand.PING)
        val rssi = frame.rssiDbm?.let { "$it dBm" } ?: "N/A"
        val mtu = frame.negotiatedMtu?.toString() ?: "N/A"
        val ok = frame.connectionState.isOperational && ping.status == "OK"
        return ComponentTestResult(
            componentName = "BLE Connectivity",
            status = if (ok) ComponentTestStatus.PASS else ComponentTestStatus.FAIL,
            isSimulated = isSim,
            details = "State=${frame.connectionState.displayName}, RSSI=$rssi, MTU=$mtu, Rate=${"%.1f".format(frame.packetRateHz)} Hz, Loss=${"%.1f".format(frame.estimatedPacketLossPercent)}%",
            measuredLatencyMs = ping.latencyMs
        )
    }
}

@Singleton
class WifiTester @Inject constructor(
    private val hardwareConnectionManager: HardwareConnectionManager,
    private val navigationEngine: NavigationEngine
) {
    fun runWifiTest(streamUrl: String): ComponentTestResult {
        val camMetrics = hardwareConnectionManager.cameraMetrics.value
        val isSim = camMetrics.provenance == DataProvenance.SIMULATED ||
            hardwareConnectionManager.currentMode.value.isSimulated
        val host = runCatching { java.net.URI(streamUrl).host.orEmpty() }.getOrDefault("")
        val localAllowed = host.isNotBlank() && LocalNetworkGuard.isAllowedCleartextHost(host)
        val internetOk = navigationEngine.isInternetAvailable()

        val status = when {
            camMetrics.connectionState.isOperational -> ComponentTestStatus.PASS
            camMetrics.connectionState == ConnectionState.ERROR -> ComponentTestStatus.FAIL
            else -> ComponentTestStatus.NOT_CONNECTED
        }
        return ComponentTestResult(
            componentName = "Wi-Fi Connectivity",
            status = status,
            isSimulated = isSim,
            details = "Camera=${camMetrics.connectionState.displayName}, LocalHostPolicy=${if (localAllowed) "RFC1918 OK" else "Check IP"}, Internet=${if (internetOk) "Reachable" else "Offline"}",
            measuredLatencyMs = camMetrics.lastLatencyMs
        )
    }
}

@Singleton
class CameraTester @Inject constructor(
    private val hardwareConnectionManager: HardwareConnectionManager
) {
    suspend fun runCameraTest(): ComponentTestResult {
        val metrics = hardwareConnectionManager.cameraMetrics.value
        val isSim = metrics.provenance == DataProvenance.SIMULATED
        if (metrics.connectionState == ConnectionState.DISCONNECTED) {
            return ComponentTestResult(
                componentName = "Camera",
                status = ComponentTestStatus.NOT_CONNECTED,
                isSimulated = isSim,
                details = "Camera stream not started."
            )
        }
        val frame = hardwareConnectionManager.captureTestFrame()
        val ok = frame != null && metrics.connectionState.isOperational
        return ComponentTestResult(
            componentName = "Camera",
            status = if (ok) ComponentTestStatus.PASS else ComponentTestStatus.FAIL,
            isSimulated = isSim || (frame?.provenance == DataProvenance.SIMULATED),
            details = if (ok) {
                "Source=${frame!!.sourceLabel}, ${frame.width}x${frame.height}, FPS=${"%.1f".format(metrics.fps)}, Dropped=${metrics.droppedFrames}"
            } else {
                metrics.errorMessage ?: "Failed to capture test frame"
            },
            measuredLatencyMs = metrics.lastLatencyMs
        )
    }
}

@Singleton
class TofSensorTester @Inject constructor(
    private val hardwareConnectionManager: HardwareConnectionManager
) {
    private val tofProcessor = TofProcessor()

    fun runTofCheck(expectedKnownDistanceCm: Int? = null): ComponentTestResult {
        val sensorFrame = hardwareConnectionManager.sensorData.value
        val tof = sensorFrame.tof
        val isSim = sensorFrame.connectionState == ConnectionState.SIMULATED ||
            tof?.provenance == DataProvenance.SIMULATED

        if (tof == null || sensorFrame.connectionState == ConnectionState.DISCONNECTED) {
            return ComponentTestResult(
                componentName = "VL53L5CX ToF",
                status = ComponentTestStatus.NOT_CONNECTED,
                isSimulated = isSim,
                details = "No VL53L5CX frames received."
            )
        }

        val summary = tofProcessor.summarize(tof)
        if (!summary.isFresh || summary.validZoneCount == 0) {
            return ComponentTestResult(
                componentName = "VL53L5CX ToF",
                status = ComponentTestStatus.FAIL,
                isSimulated = isSim,
                details = "Fresh=${summary.isFresh}, ValidZones=${summary.validZoneCount}/64"
            )
        }

        if (expectedKnownDistanceCm != null) {
            val centreMm = summary.centreMinMm ?: return ComponentTestResult(
                componentName = "VL53L5CX ToF",
                status = ComponentTestStatus.FAIL,
                isSimulated = isSim,
                details = "Centre zones invalid during known-distance check."
            )
            val measuredCm = centreMm / 10
            val diff = abs(measuredCm - expectedKnownDistanceCm)
            val toleranceCm = (expectedKnownDistanceCm * 0.15f).toInt().coerceAtLeast(10)
            val pass = diff <= toleranceCm
            return ComponentTestResult(
                componentName = "VL53L5CX ToF",
                status = if (pass) ComponentTestStatus.PASS else ComponentTestStatus.FAIL,
                isSimulated = isSim,
                details = "Guided check: target=${expectedKnownDistanceCm}cm, measured=${measuredCm}cm (error=${diff}cm, tol=${toleranceCm}cm)"
            )
        }

        return ComponentTestResult(
            componentName = "VL53L5CX ToF",
            status = ComponentTestStatus.PASS,
            isSimulated = isSim,
            details = "Valid=${summary.validZoneCount}/64, Min=${summary.minDistanceMm}mm, L/C/R=${summary.leftMinMm}/${summary.centreMinMm}/${summary.rightMinMm}mm"
        )
    }
}

@Singleton
class ImuTester @Inject constructor(
    private val hardwareConnectionManager: HardwareConnectionManager
) {
    suspend fun runStationaryCheck(samplesCount: Int = 5): ComponentTestResult {
        val collected = mutableListOf<ImuSample>()
        repeat(samplesCount) {
            hardwareConnectionManager.sensorData.value.imu?.let { collected.add(it) }
            delay(100L)
        }
        val isSim = hardwareConnectionManager.currentMode.value.isSimulated
        if (collected.isEmpty()) {
            return ComponentTestResult(
                componentName = "LSM6DS0 IMU",
                status = ComponentTestStatus.NOT_CONNECTED,
                isSimulated = isSim,
                details = "No LSM6DS0 samples received."
            )
        }
        val latest = collected.last()
        val gravMag = sqrt(latest.accelX * latest.accelX + latest.accelY * latest.accelY + latest.accelZ * latest.accelZ)
        val gravityOk = gravMag in 8.5f..11.2f
        return ComponentTestResult(
            componentName = "LSM6DS0 IMU",
            status = if (gravityOk) ComponentTestStatus.PASS else ComponentTestStatus.FAIL,
            isSimulated = isSim || latest.provenance == DataProvenance.SIMULATED,
            details = "|g|=${"%.2f".format(gravMag)} m/s², Roll=${"%.1f".format(latest.rollDeg)}°, Pitch=${"%.1f".format(latest.pitchDeg)}°"
        )
    }
}

@Singleton
class AudioTester @Inject constructor(
    private val bluetoothAudioManager: BluetoothAudioManager,
    private val textToSpeechManager: TextToSpeechManager,
    private val speechRecognitionManager: SpeechRecognitionManager
) {
    fun runAudioDiagnostic(): ComponentTestResult {
        bluetoothAudioManager.refreshAudioDevices()
        val st = bluetoothAudioManager.status.value
        val sttAvailable = speechRecognitionManager.isOnDeviceRecognitionAvailable()
        val status = when {
            !st.hasOutputRoute -> ComponentTestStatus.FAIL
            !st.bluetoothConnected -> ComponentTestStatus.NOT_CONNECTED
            else -> ComponentTestStatus.PASS
        }
        return ComponentTestResult(
            componentName = "Bluetooth Earbuds & Audio",
            status = status,
            isSimulated = false,
            details = "Route=${st.activeRouteLabel}, TTS=${if (st.ttsReady) "Ready" else "Not Ready"}, Mic=${if (st.hasUsableMicrophone) "Available" else "Missing"}, OnDeviceSTT=$sttAvailable"
        )
    }

    fun speakTestTone() {
        textToSpeechManager.speak("SmartVision Bluetooth audio output test.", interrupt = true)
    }
}

@Singleton
class PowerMonitor @Inject constructor(
    private val hardwareConnectionManager: HardwareConnectionManager
) {
    fun inspectPowerTelemetry(): ComponentTestResult {
        val telemetry = hardwareConnectionManager.sensorData.value.telemetry
        val isSim = hardwareConnectionManager.currentMode.value.isSimulated
        if (hardwareConnectionManager.sensorData.value.connectionState == ConnectionState.DISCONNECTED) {
            return ComponentTestResult(
                componentName = "Battery Telemetry",
                status = ComponentTestStatus.NOT_CONNECTED,
                isSimulated = isSim,
                details = "Battery telemetry unavailable (glasses not connected)."
            )
        }
        val pct = telemetry?.batteryPercent
        val mv = telemetry?.batteryVoltageMv
        if (pct == null && mv == null) {
            return ComponentTestResult(
                componentName = "Battery Telemetry",
                status = ComponentTestStatus.NOT_SUPPORTED,
                isSimulated = isSim,
                details = "Battery telemetry unavailable."
            )
        }
        return ComponentTestResult(
            componentName = "Battery Telemetry",
            status = ComponentTestStatus.PASS,
            isSimulated = isSim,
            details = "Battery=${pct ?: "?"}%, Voltage=${mv ?: "?"}mV, Charging=${telemetry.isCharging ?: "Unknown"}"
        )
    }
}
