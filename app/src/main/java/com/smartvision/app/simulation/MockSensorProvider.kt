package com.smartvision.app.simulation

import android.os.SystemClock
import com.smartvision.app.connectivity.ImuFilter
import com.smartvision.app.core.utilities.TimeUtils
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.domain.models.DataProvenance
import com.smartvision.app.domain.models.DeviceTelemetry
import com.smartvision.app.domain.models.DiagnosticCommand
import com.smartvision.app.domain.models.DiagnosticCommandResponse
import com.smartvision.app.domain.models.ImuSample
import com.smartvision.app.domain.models.LogSeverity
import com.smartvision.app.domain.models.SensorFrame
import com.smartvision.app.domain.models.SensorHealthStatus
import com.smartvision.app.domain.models.SerialLogEntry
import com.smartvision.app.domain.models.TofFrame
import com.smartvision.app.domain.repositories.BleDiscoveredDevice
import com.smartvision.app.domain.repositories.DiagnosticTransportProvider
import com.smartvision.app.domain.repositories.SensorDataProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Explicitly labeled simulated sensor & diagnostic provider for developing and testing
 * SmartVision without physical XIAO ESP32-S3 Sense hardware.
 * Every emitted frame and log carries DataProvenance.SIMULATED / ConnectionState.SIMULATED.
 */
@Singleton
class MockSensorProvider @Inject constructor() : SensorDataProvider, DiagnosticTransportProvider {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val imuFilter = ImuFilter()

    private val _sensorData = MutableStateFlow(
        SensorFrame(connectionState = ConnectionState.DISCONNECTED)
    )
    override val sensorData: StateFlow<SensorFrame> = _sensorData.asStateFlow()

    private val _discoveredDevices = MutableStateFlow<List<BleDiscoveredDevice>>(emptyList())
    override val discoveredDevices: StateFlow<List<BleDiscoveredDevice>> = _discoveredDevices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    override val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    override val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _supportedCommands = MutableStateFlow(DiagnosticCommand.entries.toSet())
    override val supportedCommands: StateFlow<Set<DiagnosticCommand>> = _supportedCommands.asStateFlow()

    private val _serialLogs = MutableSharedFlow<SerialLogEntry>(extraBufferCapacity = 128)
    override val serialLogs: Flow<SerialLogEntry> = _serialLogs.asSharedFlow()

    private var streamJob: Job? = null
    private var sensorStreamingEnabled = true
    private val sequence = AtomicLong(1L)
    private val requestCounter = AtomicInteger(1)
    private val logCounter = AtomicLong(1L)
    private val startedElapsedMs = SystemClock.elapsedRealtime()

    override suspend fun startScan() {
        _isScanning.value = true
        emitLog(LogSeverity.INFO, "[SIMULATED] Scanning BLE devices...")
        delay(500L)
        _discoveredDevices.value = listOf(
            BleDiscoveredDevice(
                name = "SmartVision (SIMULATED)",
                address = "SIM:00:11:22:33:44",
                rssi = -54,
                isSmartVisionCandidate = true
            )
        )
        _isScanning.value = false
    }

    override suspend fun stopScan() {
        _isScanning.value = false
    }

    override suspend fun connect(deviceAddress: String?) {
        _connectionState.value = ConnectionState.CONNECTING
        _sensorData.value = _sensorData.value.copy(connectionState = ConnectionState.CONNECTING)
        emitLog(LogSeverity.INFO, "[SIMULATED] Connecting to virtual XIAO ESP32-S3 Sense...")
        delay(250L)
        imuFilter.reset()
        _connectionState.value = ConnectionState.SIMULATED
        emitLog(LogSeverity.INFO, "[SIMULATED] VL53L5CX and LSM6DS0 virtual streams active (~10 Hz)")
        startSimulationLoop()
    }

    override suspend fun disconnect() {
        streamJob?.cancel()
        streamJob = null
        _connectionState.value = ConnectionState.DISCONNECTED
        _sensorData.value = SensorFrame(connectionState = ConnectionState.DISCONNECTED)
        emitLog(LogSeverity.INFO, "[SIMULATED] Virtual hardware disconnected.")
    }

    override suspend fun reconnect() {
        disconnect()
        connect(null)
    }

    fun zeroImuReference() {
        imuFilter.zeroReference()
        emitLog(LogSeverity.INFO, "[SIMULATED] IMU zero-reference applied.")
    }

    private fun startSimulationLoop() {
        streamJob?.cancel()
        streamJob = scope.launch {
            while (isActive) {
                if (sensorStreamingEnabled) {
                    val seq = sequence.getAndIncrement()
                    val now = SystemClock.elapsedRealtime()
                    val t = (now - startedElapsedMs) / 1000.0

                    // Simulated approaching obstacle sweeping left -> centre -> right
                    val phase = (sin(t * 0.45) + 1.0) / 2.0 // 0..1
                    val obstacleCol = (phase * 7.0).roundToInt().coerceIn(0, 7)
                    val baseObstacleDistMm = (700 + 1100 * (0.5 + 0.5 * cos(t * 0.6))).roundToInt()

                    val distances = IntArray(64)
                    val validity = IntArray(64)
                    for (r in 0 until 8) {
                        for (c in 0 until 8) {
                            val idx = r * 8 + c
                            val colDiff = kotlin.math.abs(c - obstacleCol)
                            if (seq % 25L == 0L && r == 0 && c == 7) {
                                distances[idx] = TofFrame.INVALID_DISTANCE_MM
                                validity[idx] = 255
                            } else if (colDiff <= 1 && r in 2..6) {
                                distances[idx] = (baseObstacleDistMm + r * 20).coerceIn(320, 3500)
                                validity[idx] = 5
                            } else {
                                distances[idx] = (2300 + (7 - r) * 120 + c * 15).coerceAtMost(3800)
                                validity[idx] = 5
                            }
                        }
                    }

                    val tof = TofFrame(
                        sequence = seq,
                        deviceTimestampMs = now - startedElapsedMs,
                        receivedAtElapsedMs = now,
                        distancesMm = distances,
                        validityFlags = validity,
                        sensorStatus = SensorHealthStatus.OK,
                        provenance = DataProvenance.SIMULATED
                    )

                    val rawImu = ImuSample(
                        sequence = seq,
                        deviceTimestampMs = now - startedElapsedMs,
                        receivedAtElapsedMs = now,
                        accelX = (0.35 * sin(t * 2.1)).toFloat(),
                        accelY = (0.25 * cos(t * 1.7)).toFloat(),
                        accelZ = (9.81 + 0.18 * sin(t * 3.8)).toFloat(),
                        gyroX = (3.5 * sin(t * 1.4)).toFloat(),
                        gyroY = (2.8 * cos(t * 1.2)).toFloat(),
                        gyroZ = (8.0 * sin(t * 0.5)).toFloat(),
                        sensorStatus = SensorHealthStatus.OK,
                        provenance = DataProvenance.SIMULATED
                    )
                    val filteredImu = imuFilter.update(rawImu)

                    val telemetry = DeviceTelemetry(
                        sequence = seq,
                        uptimeMs = now - startedElapsedMs,
                        firmwareVersion = "1.0.0-SIM",
                        cameraActive = true,
                        tofReady = true,
                        imuReady = true,
                        wifiConnected = true,
                        batteryPercent = null, // Do not fabricate battery telemetry
                        batteryVoltageMv = null,
                        isCharging = null,
                        errorCode = 0,
                        provenance = DataProvenance.SIMULATED
                    )

                    _sensorData.value = SensorFrame(
                        tof = tof,
                        imu = filteredImu,
                        telemetry = telemetry,
                        connectionState = ConnectionState.SIMULATED,
                        packetRateHz = 10.0f,
                        estimatedPacketLossPercent = 0.0f,
                        rssiDbm = -54,
                        negotiatedMtu = 247
                    )

                    if (seq % 20L == 0L) {
                        emitLog(LogSeverity.DATA, "[SIMULATED] Sensor packet #$seq minToF=${distances.min()}mm")
                    }
                }
                delay(100L) // ~10 Hz
            }
        }
    }

    override suspend fun sendCommand(command: DiagnosticCommand): DiagnosticCommandResponse {
        val reqId = requestCounter.getAndIncrement()
        emitLog(LogSeverity.CMD, "[SIMULATED] TX #$reqId: ${command.commandName}")
        delay(45L)

        val (status, code, json) = when (command) {
            DiagnosticCommand.PING -> Triple("OK", 0, "{\"id\":$reqId,\"cmd\":\"PING\",\"status\":\"OK\",\"simulated\":true}")
            DiagnosticCommand.GET_VERSION -> Triple(
                "OK", 0,
                "{\"id\":$reqId,\"fw\":\"1.0.0-SIM\",\"board\":\"XIAO_ESP32S3_SIM\",\"protocol\":1,\"simulated\":true}"
            )
            DiagnosticCommand.GET_STATUS -> Triple(
                "OK", 0,
                "{\"id\":$reqId,\"uptime_ms\":${SystemClock.elapsedRealtime() - startedElapsedMs},\"tof\":true,\"imu\":true,\"simulated\":true}"
            )
            DiagnosticCommand.GET_SENSOR_STATUS -> Triple(
                "OK", 0,
                "{\"id\":$reqId,\"vl53l5cx\":\"OK\",\"lsm6ds0\":\"OK\",\"simulated\":true}"
            )
            DiagnosticCommand.TEST_CAMERA -> Triple(
                "OK", 0,
                "{\"id\":$reqId,\"camera\":\"SIMULATED_OK\",\"resolution\":\"320x240\"}"
            )
            DiagnosticCommand.TEST_TOF -> Triple(
                "OK", 0,
                "{\"id\":$reqId,\"tof\":\"SIMULATED_OK\",\"valid_zones\":64}"
            )
            DiagnosticCommand.TEST_IMU -> Triple(
                "OK", 0,
                "{\"id\":$reqId,\"imu\":\"SIMULATED_OK\",\"gravity_mps2\":9.81}"
            )
            DiagnosticCommand.START_SENSOR_STREAM -> {
                sensorStreamingEnabled = true
                Triple("OK", 0, "{\"id\":$reqId,\"streaming\":true,\"simulated\":true}")
            }
            DiagnosticCommand.STOP_SENSOR_STREAM -> {
                sensorStreamingEnabled = false
                Triple("OK", 0, "{\"id\":$reqId,\"streaming\":false,\"simulated\":true}")
            }
            DiagnosticCommand.START_CAMERA, DiagnosticCommand.STOP_CAMERA -> Triple(
                "OK", 0, "{\"id\":$reqId,\"cmd\":\"${command.commandName}\",\"simulated\":true}"
            )
            DiagnosticCommand.GET_BATTERY -> Triple(
                "NOT_SUPPORTED", 5,
                "{\"id\":$reqId,\"cmd\":\"GET_BATTERY\",\"status\":\"NOT_SUPPORTED\",\"message\":\"Battery telemetry unavailable\"}"
            )
        }

        emitLog(LogSeverity.DATA, "[SIMULATED] RX #$reqId: $json")
        return DiagnosticCommandResponse(
            requestId = reqId,
            command = command.commandName,
            status = status,
            code = code,
            latencyMs = 45L,
            payloadJson = json,
            isSimulated = true
        )
    }

    private fun emitLog(severity: LogSeverity, message: String) {
        _serialLogs.tryEmit(
            SerialLogEntry(
                id = logCounter.getAndIncrement(),
                timestampText = TimeUtils.formatHms(),
                epochMs = System.currentTimeMillis(),
                severity = severity,
                message = message,
                isSimulated = true
            )
        )
    }
}
