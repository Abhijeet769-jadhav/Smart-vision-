package com.smartvision.app.connectivity

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import com.smartvision.app.core.network.LocalNetworkGuard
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
import com.smartvision.app.domain.repositories.DiagnosticTransportProvider
import com.smartvision.app.domain.repositories.DiscoveredGlassesDevice
import com.smartvision.app.domain.repositories.SensorDataProvider
import dagger.hilt.android.qualifiers.ApplicationContext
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.sqrt

/**
 * Wi-Fi HTTP/JSON sensor & diagnostic provider compatible with the team's XIAO ESP32-S3 Sense
 * firmware:
 * - Camera stream: http://<host>:81/stream (and http://<host>/capture)
 * - Sensor API:    http://<host>:82/api/sensors (GET, ~10 Hz)
 * - Optional cmd:  http://<host>:82/command (POST JSON; falls back to /api/sensors for PING/STATUS)
 *
 * Supports both the firmware's native JSON schema (`cameraReady`, `imuReady`, `tofReady`,
 * `accelerometer`, `gyroscope`, `distanceZones`) and the generic logical schema (`tof`, `imu`).
 */
@Singleton
class WifiSensorProvider @Inject constructor(
    @ApplicationContext private val context: Context
) : SensorDataProvider, DiagnosticTransportProvider {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val imuFilter = ImuFilter()

    private val _sensorData = MutableStateFlow(SensorFrame())
    override val sensorData: StateFlow<SensorFrame> = _sensorData.asStateFlow()

    private val _discoveredDevices = MutableStateFlow<List<DiscoveredGlassesDevice>>(emptyList())
    override val discoveredDevices: StateFlow<List<DiscoveredGlassesDevice>> = _discoveredDevices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    override val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    override val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _supportedCommands = MutableStateFlow(
        setOf(
            DiagnosticCommand.PING,
            DiagnosticCommand.GET_STATUS,
            DiagnosticCommand.GET_SENSOR_STATUS
        )
    )
    override val supportedCommands: StateFlow<Set<DiagnosticCommand>> = _supportedCommands.asStateFlow()

    private val _serialLogs = MutableSharedFlow<SerialLogEntry>(extraBufferCapacity = 128)
    override val serialLogs: Flow<SerialLogEntry> = _serialLogs.asSharedFlow()

    private var esp32Host: String = "192.168.4.1"
    private var sensorPort: Int = DEFAULT_SENSOR_PORT
    private var sensorPath: String = DEFAULT_SENSOR_PATH
    private var pollJob: Job? = null
    private val requestCounter = AtomicInteger(1)
    private val logCounter = AtomicLong(1)
    private val pollSequence = AtomicLong(1)
    private val startedElapsedMs = SystemClock.elapsedRealtime()
    private val recentImuSamples = java.util.ArrayDeque<ImuSample>()

    private var rateWindowStartMs = SystemClock.elapsedRealtime()
    private var rateSamples = 0
    private var measuredRateHz = 0f

    fun sensorEndpointUrl(): String = "http://$esp32Host:$sensorPort$sensorPath"

    fun setBaseUrlFromCameraUrl(cameraUrl: String) {
        runCatching {
            val uri = URI(cameraUrl.trim())
            if (!uri.host.isNullOrBlank()) {
                esp32Host = uri.host
            }
        }
    }

    fun setMadgwickBeta(beta: Float) {
        imuFilter.beta = beta.coerceIn(0.01f, 0.5f)
    }

    fun zeroImuReference() {
        imuFilter.zeroReference()
        emitLog(LogSeverity.INFO, "Wi-Fi IMU zero-reference applied.")
    }

    fun calibrateGyroBias(): Boolean {
        val samples = synchronized(recentImuSamples) { recentImuSamples.toList() }
        if (samples.isEmpty()) {
            emitLog(LogSeverity.WARN, "Cannot calibrate IMU: no live LSM6DS0 samples received yet.")
            return false
        }
        imuFilter.calibrateGyroBias(samples)
        emitLog(LogSeverity.INFO, "Wi-Fi LSM6DS0 gyro bias calibrated from ${samples.size} samples.")
        return true
    }

    private fun buildClient(): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .addInterceptor(LocalNetworkGuard.CleartextLocalOnlyInterceptor())

        findWifiNetwork()?.let { wifiNet ->
            builder.socketFactory(wifiNet.socketFactory)
        }
        return builder.build()
    }

    @Suppress("DEPRECATION")
    private fun findWifiNetwork(): Network? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        return cm.allNetworks.firstOrNull { net ->
            val caps = cm.getNetworkCapabilities(net)
            caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        }
    }

    override suspend fun startScan() {
        _isScanning.value = true
        val candidates = linkedSetOf(
            "http://$esp32Host:$sensorPort$sensorPath",
            "http://192.168.4.1:$sensorPort$sensorPath"
        )
        emitLog(LogSeverity.INFO, "Probing Wi-Fi glasses endpoints: ${candidates.joinToString()}")
        val probeClient = buildClient().newBuilder()
            .connectTimeout(700, TimeUnit.MILLISECONDS)
            .readTimeout(700, TimeUnit.MILLISECONDS)
            .build()

        val found = mutableListOf<DiscoveredGlassesDevice>()
        for (url in candidates) {
            runCatching {
                val req = Request.Builder().url(url).build()
                probeClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val host = URI(url).host ?: esp32Host
                        found.add(
                            DiscoveredGlassesDevice(
                                name = "SmartVision ESP32-S3 Wi-Fi ($host)",
                                address = url,
                                signalDbm = 0,
                                isSmartVisionCandidate = true
                            )
                        )
                    }
                }
            }
        }
        _discoveredDevices.value = found
        if (found.isEmpty()) {
            emitLog(LogSeverity.WARN, "No reachable ESP32 Wi-Fi glasses found at probed endpoints.")
        } else {
            emitLog(LogSeverity.INFO, "Discovered ${found.size} SmartVision Wi-Fi endpoint(s).")
        }
        _isScanning.value = false
    }

    override suspend fun stopScan() {
        _isScanning.value = false
    }

    override suspend fun connect(deviceAddress: String?) {
        if (!deviceAddress.isNullOrBlank()) {
            if (deviceAddress.startsWith("http")) {
                setBaseUrlFromCameraUrl(deviceAddress)
            } else if (!deviceAddress.contains(":")) {
                esp32Host = deviceAddress.trim()
            }
        }
        pollJob?.cancel()
        imuFilter.reset()
        rateSamples = 0
        rateWindowStartMs = SystemClock.elapsedRealtime()
        measuredRateHz = 0f

        val endpoint = sensorEndpointUrl()
        updateState(ConnectionState.CONNECTING)
        emitLog(LogSeverity.INFO, "Connecting to ESP32 sensor API: $endpoint")

        val client = buildClient()
        pollJob = scope.launch {
            var consecutiveErrors = 0
            while (isActive) {
                val t0 = SystemClock.elapsedRealtime()
                val ok = runCatching {
                    val req = Request.Builder().url(endpoint).build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        val body = resp.body?.string() ?: error("Empty body")
                        parseSensorJson(body, SystemClock.elapsedRealtime())
                    }
                }.onFailure { err ->
                    consecutiveErrors++
                    if (consecutiveErrors == 1 || consecutiveErrors % 10 == 0) {
                        emitLog(LogSeverity.WARN, "Wi-Fi sensor poll failed ($endpoint): ${err.message}")
                    }
                    if (consecutiveErrors >= 5) {
                        updateState(ConnectionState.ERROR)
                    }
                }.isSuccess

                if (ok) {
                    consecutiveErrors = 0
                }
                val elapsed = SystemClock.elapsedRealtime() - t0
                delay((100L - elapsed).coerceAtLeast(20L)) // ~10 Hz polling
            }
        }
    }

    override suspend fun disconnect() {
        pollJob?.cancel()
        pollJob = null
        updateState(ConnectionState.DISCONNECTED)
        emitLog(LogSeverity.INFO, "Wi-Fi sensor API disconnected.")
    }

    override suspend fun reconnect() {
        disconnect()
        connect(null)
    }

    override suspend fun sendCommand(command: DiagnosticCommand): DiagnosticCommandResponse {
        val reqId = requestCounter.getAndIncrement()
        val payload = "{\"id\":$reqId,\"cmd\":\"${command.commandName}\"}"
        emitLog(LogSeverity.CMD, "Wi-Fi TX #$reqId: ${command.commandName}")
        val t0 = SystemClock.elapsedRealtime()

        val client = buildClient()
        val cmdUrl = "http://$esp32Host:$sensorPort/command"

        val postResult = runCatching {
            val req = Request.Builder()
                .url(cmdUrl)
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            client.newCall(req).execute().use { resp ->
                val latency = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
                val body = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    val obj = runCatching { JSONObject(body) }.getOrNull()
                    return@runCatching DiagnosticCommandResponse(
                        requestId = obj?.optInt("id", reqId) ?: reqId,
                        command = obj?.optString("cmd", command.commandName) ?: command.commandName,
                        status = obj?.optString("status", "OK") ?: "OK",
                        code = obj?.optInt("code", 0) ?: 0,
                        latencyMs = latency,
                        payloadJson = body
                    )
                }
                null
            }
        }.getOrNull()

        if (postResult != null) {
            emitLog(LogSeverity.DATA, "Wi-Fi RX #$reqId: ${postResult.payloadJson}")
            return postResult
        }

        // Fallback for ESP32 firmware exposing only GET /api/sensors
        return when (command) {
            DiagnosticCommand.PING,
            DiagnosticCommand.GET_STATUS,
            DiagnosticCommand.GET_SENSOR_STATUS -> {
                runCatching {
                    val req = Request.Builder().url(sensorEndpointUrl()).build()
                    client.newCall(req).execute().use { resp ->
                        val latency = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
                        val body = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) {
                            DiagnosticCommandResponse(reqId, command.commandName, "HTTP_${resp.code}", 4, latency, body)
                        } else {
                            parseSensorJson(body, SystemClock.elapsedRealtime())
                            emitLog(LogSeverity.DATA, "Wi-Fi RX #$reqId (${latency}ms via /api/sensors)")
                            DiagnosticCommandResponse(
                                requestId = reqId,
                                command = command.commandName,
                                status = "OK",
                                code = 0,
                                latencyMs = latency,
                                payloadJson = body
                            )
                        }
                    }
                }.getOrElse { err ->
                    val latency = SystemClock.elapsedRealtime() - t0
                    DiagnosticCommandResponse(
                        requestId = reqId,
                        command = command.commandName,
                        status = "NOT_CONNECTED",
                        code = 6,
                        latencyMs = latency,
                        payloadJson = "{\"error\":\"${err.message ?: "ESP32 unreachable"}\"}"
                    )
                }
            }
            else -> {
                val latency = SystemClock.elapsedRealtime() - t0
                DiagnosticCommandResponse(
                    requestId = reqId,
                    command = command.commandName,
                    status = "NOT_SUPPORTED",
                    code = 5,
                    latencyMs = latency,
                    payloadJson = "{\"status\":\"NOT_SUPPORTED\",\"message\":\"ESP32 firmware does not implement /command for ${command.commandName}\"}"
                )
            }
        }
    }

    internal fun parseSensorJson(rawJson: String, nowElapsedMs: Long) {
        val root = JSONObject(rawJson)
        val seq = if (root.has("sequence")) root.optLong("sequence") else pollSequence.getAndIncrement()
        val ts = if (root.has("timestamp_ms")) root.optLong("timestamp_ms") else (nowElapsedMs - startedElapsedMs).coerceAtLeast(1L)

        rateSamples++
        val windowElapsed = nowElapsedMs - rateWindowStartMs
        if (windowElapsed >= 1_000L) {
            measuredRateHz = (rateSamples * 1000f) / windowElapsed
            rateSamples = 0
            rateWindowStartMs = nowElapsedMs
        }

        // Branch 1: Native ESP32-S3 firmware format (`distanceZones`, `accelerometer`, `gyroscope`, `tofReady`, `imuReady`, `cameraReady`)
        if (root.has("distanceZones") || root.has("tofReady") || root.has("imuReady")) {
            val camReady = root.optBoolean("cameraReady", false)
            val imuReady = root.optBoolean("imuReady", false)
            val tofReady = root.optBoolean("tofReady", false)

            val tofFrame = if (tofReady && root.has("distanceZones")) {
                val zonesArr = root.optJSONArray("distanceZones")
                val distances = IntArray(64) { TofFrame.INVALID_DISTANCE_MM }
                val validity = IntArray(64) { 255 }
                if (zonesArr != null) {
                    val count = minOf(64, zonesArr.length())
                    for (i in 0 until count) {
                        val d = zonesArr.optInt(i, -1)
                        if (d in TofFrame.MIN_VALID_MM..TofFrame.MAX_VALID_MM) {
                            distances[i] = d
                            validity[i] = 5
                        }
                    }
                }
                TofFrame(
                    sequence = seq,
                    deviceTimestampMs = ts,
                    receivedAtElapsedMs = nowElapsedMs,
                    distancesMm = distances,
                    validityFlags = validity,
                    sensorStatus = SensorHealthStatus.OK,
                    provenance = DataProvenance.REAL_HARDWARE
                )
            } else {
                null
            }

            val imuSample = if (imuReady && root.has("accelerometer") && root.has("gyroscope")) {
                val acc = root.getJSONObject("accelerometer")
                val gyro = root.getJSONObject("gyroscope")
                var ax = acc.optDouble("x", 0.0).toFloat()
                var ay = acc.optDouble("y", 0.0).toFloat()
                var az = acc.optDouble("z", 0.0).toFloat()
                // SparkFunLSM6DSO::readFloatAccel* returns g (~1.0 at rest); convert to m/s^2 if in g
                val mag = sqrt(ax * ax + ay * ay + az * az)
                if (mag in 0.4f..3.5f) {
                    ax *= GRAVITY_MPS2
                    ay *= GRAVITY_MPS2
                    az *= GRAVITY_MPS2
                }
                val raw = ImuSample(
                    sequence = seq,
                    deviceTimestampMs = ts,
                    receivedAtElapsedMs = nowElapsedMs,
                    accelX = ax,
                    accelY = ay,
                    accelZ = az,
                    gyroX = gyro.optDouble("x", 0.0).toFloat(),
                    gyroY = gyro.optDouble("y", 0.0).toFloat(),
                    gyroZ = gyro.optDouble("z", 0.0).toFloat(),
                    sensorStatus = SensorHealthStatus.OK,
                    provenance = DataProvenance.REAL_HARDWARE
                )
                synchronized(recentImuSamples) {
                    if (recentImuSamples.size >= 25) recentImuSamples.pollFirst()
                    recentImuSamples.addLast(raw)
                }
                imuFilter.update(raw)
            } else {
                null
            }

            val telemetry = DeviceTelemetry(
                sequence = seq,
                cameraActive = camReady,
                tofReady = tofReady,
                imuReady = imuReady,
                wifiConnected = true,
                batteryPercent = null,
                batteryVoltageMv = null,
                isCharging = null,
                provenance = DataProvenance.REAL_HARDWARE
            )

            val connState = if (tofReady || imuReady || camReady) {
                ConnectionState.LIVE
            } else {
                ConnectionState.DEGRADED
            }
            _connectionState.value = connState
            _sensorData.value = SensorFrame(
                tof = tofFrame,
                imu = imuSample,
                telemetry = telemetry,
                connectionState = connState,
                packetRateHz = measuredRateHz
            )
            return
        }

        // Branch 2: Generic logical JSON format (`tof`, `imu`, `device`)
        val tofObj = root.optJSONObject("tof")
        val tofFrame = if (tofObj != null) {
            val distArr = tofObj.optJSONArray("distance_mm")
            val valArr = tofObj.optJSONArray("validity")
            val distances = IntArray(64) { idx ->
                distArr?.optInt(idx, TofFrame.INVALID_DISTANCE_MM) ?: TofFrame.INVALID_DISTANCE_MM
            }
            val validity = IntArray(64) { idx ->
                valArr?.optInt(idx, 255) ?: 5
            }
            TofFrame(
                sequence = seq,
                deviceTimestampMs = ts,
                receivedAtElapsedMs = nowElapsedMs,
                distancesMm = distances,
                validityFlags = validity,
                sensorStatus = SensorHealthStatus.OK,
                provenance = DataProvenance.REAL_HARDWARE
            )
        } else null

        val imuObj = root.optJSONObject("imu")
        val imuSample = if (imuObj != null) {
            val raw = ImuSample(
                sequence = seq,
                deviceTimestampMs = ts,
                receivedAtElapsedMs = nowElapsedMs,
                accelX = imuObj.optDouble("accel_x", 0.0).toFloat(),
                accelY = imuObj.optDouble("accel_y", 0.0).toFloat(),
                accelZ = imuObj.optDouble("accel_z", 9.81).toFloat(),
                gyroX = imuObj.optDouble("gyro_x", 0.0).toFloat(),
                gyroY = imuObj.optDouble("gyro_y", 0.0).toFloat(),
                gyroZ = imuObj.optDouble("gyro_z", 0.0).toFloat(),
                sensorStatus = SensorHealthStatus.OK,
                provenance = DataProvenance.REAL_HARDWARE
            )
            imuFilter.update(raw)
        } else null

        val devObj = root.optJSONObject("device")
        val batteryPct = if (devObj != null && !devObj.isNull("battery_percent")) {
            devObj.optInt("battery_percent")
        } else null

        val telemetry = DeviceTelemetry(
            sequence = seq,
            cameraActive = devObj?.optBoolean("camera_active", true) ?: true,
            tofReady = tofFrame != null,
            imuReady = imuSample != null,
            wifiConnected = true,
            batteryPercent = batteryPct,
            provenance = DataProvenance.REAL_HARDWARE
        )

        _connectionState.value = ConnectionState.LIVE
        _sensorData.value = SensorFrame(
            tof = tofFrame,
            imu = imuSample,
            telemetry = telemetry,
            connectionState = ConnectionState.LIVE,
            packetRateHz = measuredRateHz
        )
    }

    private fun updateState(state: ConnectionState) {
        _connectionState.value = state
        _sensorData.update { it.copy(connectionState = state) }
    }

    private fun emitLog(severity: LogSeverity, message: String) {
        _serialLogs.tryEmit(
            SerialLogEntry(
                id = logCounter.getAndIncrement(),
                timestampText = TimeUtils.formatHms(),
                epochMs = System.currentTimeMillis(),
                severity = severity,
                message = message
            )
        )
    }

    companion object {
        const val DEFAULT_SENSOR_PORT = 82
        const val DEFAULT_SENSOR_PATH = "/api/sensors"
        private const val GRAVITY_MPS2 = 9.80665f
    }
}
