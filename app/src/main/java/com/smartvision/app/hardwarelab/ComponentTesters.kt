package com.smartvision.app.hardwarelab

import android.os.SystemClock
import com.smartvision.app.ai.ModelManager
import com.smartvision.app.audio.BluetoothAudioManager
import com.smartvision.app.audio.SpeechRecognitionManager
import com.smartvision.app.audio.TextToSpeechManager
import com.smartvision.app.connectivity.HardwareConnectionManager
import com.smartvision.app.connectivity.TofProcessor
import com.smartvision.app.core.network.LocalNetworkGuard
import com.smartvision.app.core.permissions.PermissionHelper
import com.smartvision.app.domain.models.AiModelStatus
import com.smartvision.app.domain.models.ComponentTestResult
import com.smartvision.app.domain.models.ComponentTestStatus
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.domain.models.DetectionResult
import com.smartvision.app.domain.models.ImuSample
import com.smartvision.app.navigation.NavigationEngine
import kotlinx.coroutines.delay
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.sqrt

@Singleton
class Esp32ConnectionTester @Inject constructor(
    private val hardwareConnectionManager: HardwareConnectionManager,
    private val navigationEngine: NavigationEngine
) {
    suspend fun runConnectionTest(host: String): ComponentTestResult {
        val localAllowed = host.isNotBlank() && LocalNetworkGuard.isAllowedCleartextHost(host)
        val internetOk = navigationEngine.isInternetAvailable()
        val t0 = SystemClock.elapsedRealtime()
        val reachable = hardwareConnectionManager.probeEsp32Host(host)
        val latency = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)

        val status = when {
            reachable -> ComponentTestStatus.CONNECTED
            !localAllowed -> ComponentTestStatus.ERROR
            else -> ComponentTestStatus.DISCONNECTED
        }
        return ComponentTestResult(
            componentName = "ESP32 Wi-Fi Connection",
            status = status,
            details = if (reachable) {
                "http://$host/sensors reachable | Internet=${if (internetOk) "Online" else "Unavailable"}"
            } else {
                "http://$host/sensors unreachable | LocalPolicy=${if (localAllowed) "RFC1918 OK" else "Blocked"}"
            },
            measuredLatencyMs = if (reachable) latency else null
        )
    }
}

@Singleton
class CameraTester @Inject constructor(
    private val hardwareConnectionManager: HardwareConnectionManager
) {
    suspend fun runCameraTest(): ComponentTestResult {
        val metrics = hardwareConnectionManager.cameraMetrics.value
        val frame = hardwareConnectionManager.captureTestFrame()
        if (frame == null) {
            return ComponentTestResult(
                componentName = "Camera Stream",
                status = if (metrics.connectionState == ConnectionState.ERROR) {
                    ComponentTestStatus.ERROR
                } else {
                    ComponentTestStatus.DISCONNECTED
                },
                details = metrics.errorMessage ?: "Camera disconnected. Start stream first."
            )
        }
        return ComponentTestResult(
            componentName = "Camera Stream",
            status = ComponentTestStatus.WORKING,
            details = "${frame.sourceLabel} | ${frame.width}x${frame.height} @ ${"%.1f".format(metrics.fps)} FPS (dropped=${metrics.droppedFrames})",
            measuredLatencyMs = metrics.lastLatencyMs.takeIf { it > 0 }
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
        if (sensorFrame.connectionState == ConnectionState.DISCONNECTED) {
            return ComponentTestResult(
                componentName = "VL53L5CX ToF",
                status = ComponentTestStatus.DISCONNECTED,
                details = "Glasses disconnected."
            )
        }
        if (tof == null) {
            return ComponentTestResult(
                componentName = "VL53L5CX ToF",
                status = ComponentTestStatus.UNAVAILABLE,
                details = "No valid VL53L5CX readings received."
            )
        }

        val summary = tofProcessor.summarize(tof)
        if (!summary.isFresh || summary.validZoneCount == 0) {
            return ComponentTestResult(
                componentName = "VL53L5CX ToF",
                status = ComponentTestStatus.ERROR,
                details = "Fresh=${summary.isFresh}, ValidZones=${summary.validZoneCount}/64"
            )
        }

        if (expectedKnownDistanceCm != null) {
            val centreMm = summary.centreMinMm ?: return ComponentTestResult(
                componentName = "VL53L5CX ToF",
                status = ComponentTestStatus.ERROR,
                details = "Centre zones invalid during known-distance check."
            )
            val measuredCm = centreMm / 10
            val diff = abs(measuredCm - expectedKnownDistanceCm)
            val tol = (expectedKnownDistanceCm * 0.15f).toInt().coerceAtLeast(10)
            return ComponentTestResult(
                componentName = "VL53L5CX ToF",
                status = if (diff <= tol) ComponentTestStatus.WORKING else ComponentTestStatus.ERROR,
                details = "Target=${expectedKnownDistanceCm}cm, Measured=${measuredCm}cm (diff=${diff}cm, tol=${tol}cm)"
            )
        }

        return ComponentTestResult(
            componentName = "VL53L5CX ToF",
            status = ComponentTestStatus.WORKING,
            details = "Valid=${summary.validZoneCount}/64, Nearest=${summary.minDistanceMm}mm, L/C/R=${summary.leftMinMm}/${summary.centreMinMm}/${summary.rightMinMm}mm"
        )
    }
}

@Singleton
class ImuTester @Inject constructor(
    private val hardwareConnectionManager: HardwareConnectionManager
) {
    suspend fun runStationaryCheck(samplesCount: Int = 5): ComponentTestResult {
        if (hardwareConnectionManager.sensorData.value.connectionState == ConnectionState.DISCONNECTED) {
            return ComponentTestResult(
                componentName = "IMU Sensor",
                status = ComponentTestStatus.DISCONNECTED,
                details = "Glasses disconnected."
            )
        }
        val collected = mutableListOf<ImuSample>()
        repeat(samplesCount) {
            hardwareConnectionManager.sensorData.value.imu?.let { collected.add(it) }
            delay(100L)
        }
        if (collected.isEmpty()) {
            return ComponentTestResult(
                componentName = "IMU Sensor",
                status = ComponentTestStatus.UNAVAILABLE,
                details = "No valid IMU telemetry received."
            )
        }
        val latest = collected.last()
        val gravMag = sqrt(latest.accelX * latest.accelX + latest.accelY * latest.accelY + latest.accelZ * latest.accelZ)
        val ok = gravMag in 8.5f..11.2f
        return ComponentTestResult(
            componentName = "IMU Sensor",
            status = if (ok) ComponentTestStatus.WORKING else ComponentTestStatus.ERROR,
            details = "|g|=${"%.2f".format(gravMag)} m/s², Roll=${"%.1f".format(latest.rollDeg)}°, Pitch=${"%.1f".format(latest.pitchDeg)}°"
        )
    }
}

@Singleton
class ObjectDetectionTester @Inject constructor(
    private val hardwareConnectionManager: HardwareConnectionManager,
    private val modelManager: ModelManager
) {
    suspend fun runObjectDetectionCheck(): Pair<ComponentTestResult, List<DetectionResult>> {
        val frame = hardwareConnectionManager.latestCameraFrame.value
            ?: hardwareConnectionManager.captureTestFrame()
        if (frame == null) {
            return ComponentTestResult(
                componentName = "Local YOLO26n Object Detection",
                status = ComponentTestStatus.UNAVAILABLE,
                details = "No real camera frame available. Start ESP32 or Phone Camera stream first."
            ) to emptyList()
        }

        val status = modelManager.ensureInitialized()
        if (status != AiModelStatus.READY) {
            return ComponentTestResult(
                componentName = "Local YOLO26n Object Detection",
                status = ComponentTestStatus.ERROR,
                details = "Model status=${status.label}"
            ) to emptyList()
        }

        val detections = modelManager.detectFrame(frame.bitmap, confidenceThreshold = 0.35f)
        val diag = modelManager.diagnostics.value
        val summary = if (detections.isEmpty()) {
            "No objects >=35% confidence in frame"
        } else {
            detections.take(5).joinToString { "${it.label} (${(it.confidence * 100).toInt()}% ${it.direction.name})" }
        }
        return ComponentTestResult(
            componentName = "Local YOLO26n Object Detection",
            status = ComponentTestStatus.WORKING,
            details = "${diag.activeInputSize}p [${diag.accelerationMode}] -> $summary",
            measuredLatencyMs = diag.lastInferenceMs.takeIf { it > 0 }
        ) to detections
    }
}

@Singleton
class AudioAndMicTester @Inject constructor(
    private val bluetoothAudioManager: BluetoothAudioManager,
    private val textToSpeechManager: TextToSpeechManager,
    private val speechRecognitionManager: SpeechRecognitionManager
) {
    fun speakTestTone() {
        textToSpeechManager.speak("SmartVision speaker and earbuds audio test.", interrupt = true)
    }

    fun runAudioCheck(): ComponentTestResult {
        bluetoothAudioManager.refreshAudioDevices()
        val st = bluetoothAudioManager.status.value
        val status = when {
            !st.hasOutputRoute -> ComponentTestStatus.UNAVAILABLE
            st.bluetoothConnected -> ComponentTestStatus.WORKING
            else -> ComponentTestStatus.DISCONNECTED
        }
        return ComponentTestResult(
            componentName = "Speaker & Earbuds Audio",
            status = status,
            details = "Route=${st.activeRouteLabel}, TTS=${if (st.ttsReady) "Ready" else "Not Ready"}"
        )
    }

    fun runMicrophoneCheck(context: android.content.Context): ComponentTestResult {
        val micPerm = PermissionHelper.checkStatus(context).microphoneGranted
        val st = bluetoothAudioManager.status.value
        val sttOnDevice = speechRecognitionManager.isOnDeviceRecognitionAvailable()
        val sttAny = speechRecognitionManager.isAnyRecognitionAvailable()
        val status = when {
            !micPerm -> ComponentTestStatus.UNAVAILABLE
            !st.hasUsableMicrophone -> ComponentTestStatus.UNAVAILABLE
            else -> ComponentTestStatus.WORKING
        }
        return ComponentTestResult(
            componentName = "Microphone & Voice",
            status = status,
            details = "Permission=$micPerm, MicHardware=${st.hasUsableMicrophone}, OnDeviceSTT=$sttOnDevice, AnySTT=$sttAny"
        )
    }
}
