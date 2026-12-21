package com.smartvision.app.connectivity

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.Log
import com.smartvision.app.core.config.AppSettings
import com.smartvision.app.core.network.LocalNetworkGuard
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.domain.models.DataProvenance
import com.smartvision.app.domain.models.DeviceTelemetry
import com.smartvision.app.domain.models.ImuSample
import com.smartvision.app.domain.models.SensorFrame
import com.smartvision.app.domain.models.SensorHealthStatus
import com.smartvision.app.domain.models.TofFrame
import com.smartvision.app.domain.repositories.DiscoveredGlassesDevice
import com.smartvision.app.domain.repositories.SensorDataProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Wi-Fi HTTP/JSON sensor client matched to the supplied ESP32-S3 firmware:
 * - Dashboard:     http://<host>/
 * - Camera MJPEG:  http://<host>:81/stream
 * - Telemetry:     http://<host>/sensors  (GET JSON)
 *
 * Primary JSON schema:
 * {
 *   "distance": [64 ints in mm],
 *   "ax": float, "ay": float, "az": float,
 *   "gx": float, "gy": float, "gz": float
 * }
 */
@Singleton
class WifiSensorProvider @Inject constructor(
    @ApplicationContext private val context: Context
) : SensorDataProvider {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val imuFilter = ImuFilter()

    private val _sensorData = MutableStateFlow(SensorFrame())
    override val sensorData: StateFlow<SensorFrame> = _sensorData.asStateFlow()

    private val _discoveredDevices = MutableStateFlow<List<DiscoveredGlassesDevice>>(emptyList())
    override val discoveredDevices: StateFlow<List<DiscoveredGlassesDevice>> = _discoveredDevices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    override val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private var esp32Host: String = AppSettings.DEFAULT_ESP32_IP
    private var sensorPath: String = DEFAULT_SENSOR_PATH
    private var pollJob: Job? = null

    @Volatile
    private var activeCall: Call? = null
    private val pollSequence = AtomicLong(1)
    private val androidResponseSeq = AtomicLong(0L)
    private val startedElapsedMs = SystemClock.elapsedRealtime()
    private val recentImuSamples = java.util.ArrayDeque<ImuSample>()

    private var rateWindowStartMs = SystemClock.elapsedRealtime()
    private var rateSamples = 0
    private var measuredRateHz = 0f

    private var previousPayloadSignature: String? = null
    private var previousFirmwareSeq: Long? = null
    private var previousFirmwareTs: Long? = null
    private var stagnantCount: Int = 0
    @Volatile
    var identicalPayloadCount: Int = 0
        private set
    @Volatile
    var lastConfirmedAcquisitionElapsedMs: Long = 0L
        private set
    @Volatile
    var rebootCount: Int = 0
        private set
    @Volatile
    var sequenceGapCount: Int = 0
        private set
    @Volatile
    var lastAcquisitionFreshness: com.smartvision.app.domain.models.AcquisitionFreshness =
        com.smartvision.app.domain.models.AcquisitionFreshness.UNKNOWN_NO_METADATA
        private set

    @Volatile
    private var cachedClient: OkHttpClient? = null
    @Volatile
    private var cachedWifiHandle: Long? = null
    @Volatile
    var lastHttpLatencyMs: Long = 0L
        private set
    @Volatile
    var lastSuccessElapsedMs: Long = 0L
        private set
    @Volatile
    var consecutivePollErrors: Int = 0
        private set
    @Volatile
    var totalWifiRecoveries: Int = 0
        private set
    @Volatile
    var selectedNetworkInfo: String = "Unbound"
        private set
    @Volatile
    var lastRawTofDistancesMm: IntArray? = null
        private set
    @Volatile
    var lastRawTofValidity: IntArray? = null
        private set
    @Volatile
    var lastRawTofReceivedElapsedMs: Long = 0L
        private set
    @Volatile
    var lastRequestElapsedMs: Long = 0L
        private set
    @Volatile
    var lastResponseElapsedMs: Long = 0L
        private set
    @Volatile
    var timestampSource: String = "ANDROID_RECEIVE_ONLY"
        private set
    @Volatile
    var sensorHealthSummary: String = "WAITING"
        private set
    @Volatile
    var lastRawAccelX: Float? = null
        private set
    @Volatile
    var lastRawAccelY: Float? = null
        private set
    @Volatile
    var lastRawAccelZ: Float? = null
        private set
    @Volatile
    var lastRawAccelMagnitude: Float? = null
        private set
    @Volatile
    var lastImuGravityAxis: String = "UNKNOWN"
        private set
    @Volatile
    private var verifiedImuUnits: Boolean = false
    @Volatile
    private var verifiedAccelScaleToSi: Float = GRAVITY_MPS2
    @Volatile
    private var verifiedGyroScaleToDps: Float = 1.0f
    private var wasInErrorState: Boolean = false

    fun androidResponseSequence(): Long = androidResponseSeq.get()

    fun configureVerifiedImuUnits(accelToSi: Float, gyroToDps: Float, verified: Boolean) {
        if (verified && accelToSi.isFinite() && accelToSi > 0f && gyroToDps.isFinite() && gyroToDps > 0f) {
            verifiedImuUnits = true
            verifiedAccelScaleToSi = accelToSi
            verifiedGyroScaleToDps = gyroToDps
        } else {
            verifiedImuUnits = false
            verifiedAccelScaleToSi = GRAVITY_MPS2
            verifiedGyroScaleToDps = 1.0f
        }
    }

    @Volatile
    private var rawSensorCallback: ((JSONObject, Long, Long) -> Unit)? = null

    fun setRawSensorCallback(cb: ((JSONObject, Long, Long) -> Unit)?) {
        rawSensorCallback = cb
    }

    fun currentSensorFreshnessMs(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Long? {
        val last = lastSuccessElapsedMs
        return if (last > 0L) (nowElapsedMs - last).coerceAtLeast(0L) else null
    }

    fun currentHost(): String = esp32Host

    fun sensorEndpointUrl(): String = "http://$esp32Host$sensorPath"

    fun setHost(hostOrUrl: String) {
        esp32Host = AppSettings.extractHost(hostOrUrl)
    }

    fun setMadgwickBeta(beta: Float) {
        imuFilter.beta = beta.coerceIn(0.01f, 0.5f)
    }

    fun setImuAxisRemap(remap: com.smartvision.app.core.config.ImuAxisRemap) {
        imuFilter.axisRemap = remap
    }

    fun zeroImuReference() {
        imuFilter.zeroReference()
    }

    fun resetImuCalibration() {
        imuFilter.resetCalibration()
    }

    fun calibrateGyroBias(): Boolean {
        val samples = synchronized(recentImuSamples) { recentImuSamples.toList() }
        if (samples.isEmpty()) return false
        return imuFilter.captureStationaryBias(samples).accepted
    }

    fun captureImuStationaryBiasWithDetails(): BiasCalibrationResult {
        val samples = synchronized(recentImuSamples) { recentImuSamples.toList() }
        return imuFilter.captureStationaryBias(samples)
    }

    @Synchronized
    private fun getSharedClient(): OkHttpClient {
        val wifiNet = findWifiNetwork()
        val handle = wifiNet?.networkHandle
        val existing = cachedClient
        if (existing != null && cachedWifiHandle == handle) {
            return existing
        }
        val builder = OkHttpClient.Builder()
            .connectTimeout(2500, TimeUnit.MILLISECONDS)
            .readTimeout(2500, TimeUnit.MILLISECONDS)
            .addInterceptor(LocalNetworkGuard.CleartextLocalOnlyInterceptor())
        if (wifiNet != null) {
            builder.socketFactory(wifiNet.socketFactory)
            selectedNetworkInfo = "TRANSPORT_WIFI(handle=$handle)"
        } else {
            selectedNetworkInfo = "DefaultNetwork(no Wi-Fi transport)"
        }
        return builder.build().also {
            cachedClient = it
            cachedWifiHandle = handle
        }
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
        _lastError.value = null
        val candidates = linkedSetOf(
            sensorEndpointUrl(),
            AppSettings.DEFAULT_ESP32_SENSOR_URL
        )
        val probeClient = getSharedClient().newBuilder()
            .connectTimeout(900, TimeUnit.MILLISECONDS)
            .readTimeout(900, TimeUnit.MILLISECONDS)
            .build()

        val found = mutableListOf<DiscoveredGlassesDevice>()
        for (url in candidates) {
            runCatching {
                val req = Request.Builder().url(url).build()
                probeClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val host = AppSettings.extractHost(url)
                        found.add(
                            DiscoveredGlassesDevice(
                                name = "SmartVision ESP32 ($host)",
                                address = host,
                                signalDbm = 0,
                                isSmartVisionCandidate = true
                            )
                        )
                    }
                }
            }
        }
        _discoveredDevices.value = found
        _isScanning.value = false
    }

    override suspend fun stopScan() {
        _isScanning.value = false
    }

    suspend fun probeOnce(hostOrUrl: String = esp32Host): Boolean {
        val host = AppSettings.extractHost(hostOrUrl)
        val url = "http://$host$sensorPath"
        return runCatching {
            val req = Request.Builder().url(url).build()
            getSharedClient().newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use false
                val body = resp.body?.string().orEmpty()
                if (body.isBlank()) return@use false
                JSONObject(body)
                true
            }
        }.getOrDefault(false)
    }

    override suspend fun connect(deviceAddress: String?) {
        if (!deviceAddress.isNullOrBlank()) {
            setHost(deviceAddress)
        }
        pollJob?.cancel()
        activeCall?.cancel()
        imuFilter.reset()
        rateSamples = 0
        rateWindowStartMs = SystemClock.elapsedRealtime()
        measuredRateHz = 0f
        previousPayloadSignature = null
        previousFirmwareSeq = null
        previousFirmwareTs = null
        stagnantCount = 0
        identicalPayloadCount = 0
        _lastError.value = null

        val endpoint = sensorEndpointUrl()
        updateState(ConnectionState.CONNECTING)

        pollJob = scope.launch {
            var consecutiveErrors = 0
            while (isActive) {
                val t0 = SystemClock.elapsedRealtime()
                lastRequestElapsedMs = t0
                val result = runCatching {
                    val client = getSharedClient()
                    val call = client.newCall(Request.Builder().url(endpoint).build())
                    activeCall = call
                    call.execute().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        val contentType = resp.header("Content-Type").orEmpty()
                        if (contentType.isNotBlank() &&
                            !contentType.contains("json", ignoreCase = true) &&
                            !contentType.contains("text/plain", ignoreCase = true)
                        ) {
                            error("Unexpected Content-Type: $contentType")
                        }
                        val body = resp.body?.string() ?: error("Empty telemetry body")
                        val responseMs = SystemClock.elapsedRealtime()
                        lastResponseElapsedMs = responseMs
                        androidResponseSeq.incrementAndGet()
                        // Dispatch directly to single-flight fusion arbiter BEFORE UI/camera/YOLO observers
                        runCatching {
                            rawSensorCallback?.invoke(JSONObject(body), t0, responseMs)
                        }.onFailure { cbErr ->
                            Log.w(TAG, "Raw sensor callback error: ${cbErr.message}")
                        }
                        parseSensorJson(body, responseMs)
                    }
                }
                result.onSuccess {
                    lastHttpLatencyMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(0L)
                    lastSuccessElapsedMs = SystemClock.elapsedRealtime()
                    if (wasInErrorState) {
                        totalWifiRecoveries++
                        wasInErrorState = false
                    }
                    consecutiveErrors = 0
                    consecutivePollErrors = 0
                    _lastError.value = null
                }.onFailure { err ->
                    lastHttpLatencyMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(0L)
                    consecutiveErrors++
                    consecutivePollErrors = consecutiveErrors
                    _lastError.value = "Telemetry error ($endpoint): ${err.message ?: "unreachable"}"
                    sensorHealthSummary = evaluateHealthSummary(
                        consecutiveErrors = consecutiveErrors,
                        responseAgeMs = currentSensorFreshnessMs(SystemClock.elapsedRealtime()),
                        validZones = 0,
                        imuValid = false,
                        gravityErrorMps2 = null,
                        crossSensorOk = false
                    )
                    Log.w(TAG, _lastError.value ?: "Telemetry error")
                    if (consecutiveErrors >= 4) {
                        wasInErrorState = true
                        updateState(ConnectionState.ERROR)
                    } else if (consecutiveErrors >= 2 && _connectionState.value == ConnectionState.LIVE) {
                        wasInErrorState = true
                        updateState(ConnectionState.STALE)
                    }
                }
                val elapsed = SystemClock.elapsedRealtime() - t0
                delay((100L - elapsed).coerceAtLeast(30L))
            }
        }
    }

    override suspend fun disconnect() {
        pollJob?.cancel()
        pollJob = null
        activeCall?.cancel()
        activeCall = null
        previousPayloadSignature = null
        previousFirmwareSeq = null
        previousFirmwareTs = null
        stagnantCount = 0
        identicalPayloadCount = 0
        _lastError.value = null
        _sensorData.value = SensorFrame(connectionState = ConnectionState.DISCONNECTED)
        _connectionState.value = ConnectionState.DISCONNECTED
    }

    override suspend fun reconnect() {
        disconnect()
        connect(esp32Host)
    }

    internal fun parseSensorJson(rawJson: String, nowElapsedMs: Long) {
        val root = JSONObject(rawJson)
        val hasV2 = root.optInt("sv_version", 0) == 2
        timestampSource = if (hasV2 && root.has("tof_age_ms")) "FIRMWARE_V2" else "ANDROID_RECEIVE_ONLY"
        val seq = when {
            root.has("tof_sequence") -> root.optLong("tof_sequence")
            root.has("sequence") -> root.optLong("sequence")
            else -> pollSequence.getAndIncrement()
        }
        val ts = when {
            root.has("tof_read_ms") -> root.optLong("tof_read_ms")
            root.has("timestamp_ms") -> root.optLong("timestamp_ms")
            else -> (nowElapsedMs - startedElapsedMs).coerceAtLeast(1L)
        }

        rateSamples++
        val windowElapsed = nowElapsedMs - rateWindowStartMs
        if (windowElapsed >= 1_000L) {
            measuredRateHz = (rateSamples * 1000f) / windowElapsed
            rateSamples = 0
            rateWindowStartMs = nowElapsedMs
        }

        val normalizedSignature = rawJson.trim()
        if (normalizedSignature == previousPayloadSignature) {
            identicalPayloadCount++
        } else {
            previousPayloadSignature = normalizedSignature
            identicalPayloadCount = 0
        }

        // Only evaluate stagnant counter when firmware provides explicit acquisition sequence/timestamp.
        // Fixed legacy firmware omits both -> NEVER classify identical stationary readings as frozen!
        val hasFirmwareSeq = root.has("tof_sequence") || root.has("sequence")
        val hasFirmwareTs = root.has("tof_read_ms") || root.has("timestamp_ms")
        var rebootDetected = false
        var duplicateAcquisition = false

        val stagnantReading = if (hasFirmwareSeq || hasFirmwareTs) {
            val prevSeq = previousFirmwareSeq
            val prevTs = previousFirmwareTs
            if (prevSeq != null && hasFirmwareSeq && seq < prevSeq) {
                // ESP32 reboot or counter wraparound
                rebootDetected = true
                rebootCount++
                stagnantCount = 0
                imuFilter.reset()
            } else if (prevTs != null && hasFirmwareTs && ts + 1_000L < prevTs) {
                rebootDetected = true
                rebootCount++
                stagnantCount = 0
                imuFilter.reset()
            } else if (prevSeq != null && hasFirmwareSeq && seq > prevSeq + 1L) {
                sequenceGapCount += (seq - prevSeq - 1L).toInt().coerceAtLeast(1)
            }

            val seqUnchanged = !hasFirmwareSeq || (prevSeq != null && seq == prevSeq)
            val tsUnchanged = !hasFirmwareTs || (prevTs != null && ts == prevTs)
            if (!rebootDetected && (prevSeq != null || prevTs != null)) {
                if (seqUnchanged && tsUnchanged) {
                    stagnantCount++
                    duplicateAcquisition = true
                } else {
                    stagnantCount = 0
                    lastConfirmedAcquisitionElapsedMs = nowElapsedMs
                }
            } else {
                lastConfirmedAcquisitionElapsedMs = nowElapsedMs
            }
            previousFirmwareSeq = if (hasFirmwareSeq) seq else null
            previousFirmwareTs = if (hasFirmwareTs) ts else null
            stagnantCount >= STAGNANT_LIMIT
        } else {
            stagnantCount = 0
            false
        }

        val acqFreshness = when {
            stagnantReading -> com.smartvision.app.domain.models.AcquisitionFreshness.STALE
            duplicateAcquisition -> com.smartvision.app.domain.models.AcquisitionFreshness.DUPLICATE
            hasFirmwareSeq || hasFirmwareTs -> com.smartvision.app.domain.models.AcquisitionFreshness.CONFIRMED_FRESH
            else -> com.smartvision.app.domain.models.AcquisitionFreshness.UNKNOWN_NO_METADATA
        }
        lastAcquisitionFreshness = acqFreshness

        // Primary firmware JSON: { distance: [64], ax, ay, az, gx, gy, gz }
        val distArray: JSONArray? = when {
            root.has("distance") -> root.optJSONArray("distance")
            root.has("distanceZones") -> root.optJSONArray("distanceZones")
            else -> root.optJSONObject("tof")?.optJSONArray("distance_mm")
        }
        val tofValidityArr = when {
            root.has("target_status") -> root.optJSONArray("target_status")
            else -> root.optJSONObject("tof")?.optJSONArray("validity")
        }
        val explicitTofReady = if (root.has("tofReady")) root.optBoolean("tofReady", false) else null

        val tofFrame = parseTofArray(
            distArray = distArray,
            valArray = tofValidityArr,
            explicitReady = explicitTofReady,
            stagnant = stagnantReading,
            seq = seq,
            ts = ts,
            nowElapsedMs = nowElapsedMs,
            acquisitionFreshness = acqFreshness,
            isDuplicate = duplicateAcquisition,
            rebootDetected = rebootDetected
        )

        val rawImu = parseImuFields(root, seq, ts, nowElapsedMs)
        val imuValid = rawImu != null && !stagnantReading && !isAllZeroImu(rawImu)
        val imuSample = if (imuValid && rawImu != null) {
            if (!duplicateAcquisition) {
                synchronized(recentImuSamples) {
                    if (recentImuSamples.size >= 25) recentImuSamples.pollFirst()
                    recentImuSamples.addLast(rawImu)
                }
                imuFilter.update(rawImu)
            } else {
                _sensorData.value.imu ?: imuFilter.update(rawImu)
            }
        } else {
            null
        }

        val camActive = if (root.has("cameraReady")) root.optBoolean("cameraReady", true) else true
        val validZoneCount = tofFrame?.let { tf -> (0 until 64).count { tf.isZoneValid(it) } } ?: 0
        val tofWorking = validZoneCount > 0
        val gravityErrMps2 = imuSample?.let {
            val mag = sqrt(it.accelX * it.accelX + it.accelY * it.accelY + it.accelZ * it.accelZ)
            if (mag.isFinite()) abs(mag - GRAVITY_MPS2) else null
        }
        val crossSensorOk = tofWorking && imuSample != null && (gravityErrMps2 == null || gravityErrMps2 < 3.5f)
        sensorHealthSummary = evaluateHealthSummary(
            consecutiveErrors = consecutivePollErrors,
            responseAgeMs = 0L,
            validZones = validZoneCount,
            imuValid = imuSample != null,
            gravityErrorMps2 = gravityErrMps2,
            crossSensorOk = crossSensorOk
        )

        val telemetry = DeviceTelemetry(
            sequence = seq,
            cameraActive = camActive,
            tofReady = tofWorking,
            imuReady = imuSample != null,
            wifiConnected = true,
            batteryPercent = null,
            batteryVoltageMv = null,
            isCharging = null,
            provenance = DataProvenance.REAL_HARDWARE
        )

        val connState = when {
            stagnantReading -> ConnectionState.STALE
            tofWorking || imuSample != null -> ConnectionState.LIVE
            else -> ConnectionState.DEGRADED
        }

        _connectionState.value = connState
        _sensorData.value = SensorFrame(
            tof = tofFrame,
            imu = imuSample,
            telemetry = telemetry,
            connectionState = connState,
            packetRateHz = measuredRateHz
        )
    }

    private fun parseTofArray(
        distArray: JSONArray?,
        valArray: JSONArray?,
        explicitReady: Boolean?,
        stagnant: Boolean,
        seq: Long,
        ts: Long,
        nowElapsedMs: Long,
        acquisitionFreshness: com.smartvision.app.domain.models.AcquisitionFreshness,
        isDuplicate: Boolean,
        rebootDetected: Boolean
    ): TofFrame? {
        if (explicitReady == false) return null
        if (distArray == null || distArray.length() != 64) return null

        val hasStatus = valArray != null && valArray.length() == 64

        // Preserve raw unfiltered ToF readings & validity flags for engineering diagnostics / thin-obstacle evaluation.
        val rawDistCopy = IntArray(64) { i -> distArray.optInt(i, -1) }
        val rawValCopy = IntArray(64) { i -> if (hasStatus) valArray!!.optInt(i, -1) else TofFrame.VALIDITY_UNKNOWN }
        lastRawTofDistancesMm = rawDistCopy
        lastRawTofValidity = rawValCopy
        lastRawTofReceivedElapsedMs = nowElapsedMs

        val distances = IntArray(64) { TofFrame.INVALID_DISTANCE_MM }
        val validity = IntArray(64) { if (hasStatus) 255 else TofFrame.VALIDITY_UNKNOWN }
        var validZones = 0
        for (i in 0 until 64) {
            val d = rawDistCopy[i]
            val vFlag = rawValCopy[i]
            val validByStatus = if (hasStatus) {
                vFlag == TofFrame.ST_STATUS_VALID || vFlag == TofFrame.ST_STATUS_LOW_CONF_6 || vFlag == TofFrame.ST_STATUS_LOW_CONF_9
            } else {
                true // Legacy firmware omits per-zone status; keep VALIDITY_UNKNOWN (-1), never invent status 5
            }
            if (validByStatus && d in TofFrame.MIN_VALID_MM..TofFrame.MAX_VALID_MM) {
                distances[i] = d
                validity[i] = vFlag
                validZones++
            }
        }
        // Reject completely zero-filled / all-invalid frames as non-working sensor proof
        if (validZones == 0 || stagnant) return null

        return TofFrame(
            sequence = seq,
            deviceTimestampMs = ts,
            receivedAtElapsedMs = nowElapsedMs,
            distancesMm = distances,
            validityFlags = validity,
            sensorStatus = SensorHealthStatus.OK,
            provenance = DataProvenance.REAL_HARDWARE,
            hasPerZoneStatus = hasStatus,
            acquisitionFreshness = acquisitionFreshness,
            isDuplicateAcquisition = isDuplicate,
            rebootDetected = rebootDetected
        )
    }

    private fun parseImuFields(
        root: JSONObject,
        seq: Long,
        ts: Long,
        nowElapsedMs: Long
    ): ImuSample? {
        if (root.has("imuReady") && !root.optBoolean("imuReady", false)) return null

        var ax: Float? = null
        var ay: Float? = null
        var az: Float? = null
        var gx: Float? = null
        var gy: Float? = null
        var gz: Float? = null

        when {
            root.has("ax") && root.has("ay") && root.has("az") -> {
                ax = optFiniteFloat(root, "ax")
                ay = optFiniteFloat(root, "ay")
                az = optFiniteFloat(root, "az")
                gx = optFiniteFloat(root, "gx") ?: 0f
                gy = optFiniteFloat(root, "gy") ?: 0f
                gz = optFiniteFloat(root, "gz") ?: 0f
            }
            root.has("accelerometer") && root.has("gyroscope") -> {
                val acc = root.optJSONObject("accelerometer")
                val gyro = root.optJSONObject("gyroscope")
                if (acc != null && gyro != null) {
                    ax = optFiniteFloat(acc, "x")
                    ay = optFiniteFloat(acc, "y")
                    az = optFiniteFloat(acc, "z")
                    gx = optFiniteFloat(gyro, "x")
                    gy = optFiniteFloat(gyro, "y")
                    gz = optFiniteFloat(gyro, "z")
                }
            }
            root.has("imu") -> {
                val imu = root.optJSONObject("imu")
                if (imu != null) {
                    ax = optFiniteFloat(imu, "accel_x")
                    ay = optFiniteFloat(imu, "accel_y")
                    az = optFiniteFloat(imu, "accel_z")
                    gx = optFiniteFloat(imu, "gyro_x")
                    gy = optFiniteFloat(imu, "gyro_y")
                    gz = optFiniteFloat(imu, "gyro_z")
                }
            }
        }

        val fx = ax ?: return null
        val fy = ay ?: return null
        val fz = az ?: return null
        val rgx = gx ?: return null
        val rgy = gy ?: return null
        val rgz = gz ?: return null

        var finalAx = fx
        var finalAy = fy
        var finalAz = fz
        lastRawAccelX = fx
        lastRawAccelY = fy
        lastRawAccelZ = fz
        val rawMag = sqrt(fx * fx + fy * fy + fz * fz)
        lastRawAccelMagnitude = if (rawMag.isFinite()) rawMag else null
        lastImuGravityAxis = detectGravityAxis(fx, fy, fz)

        val finalGx: Float
        val finalGy: Float
        val finalGz: Float
        if (verifiedImuUnits) {
            finalAx = fx * verifiedAccelScaleToSi
            finalAy = fy * verifiedAccelScaleToSi
            finalAz = fz * verifiedAccelScaleToSi
            finalGx = rgx * verifiedGyroScaleToDps
            finalGy = rgy * verifiedGyroScaleToDps
            finalGz = rgz * verifiedGyroScaleToDps
        } else {
            // Heuristic conversion only for unverified legacy display; IMU stays unverified in fusion.
            if (rawMag in 0.4f..3.5f) {
                finalAx *= GRAVITY_MPS2
                finalAy *= GRAVITY_MPS2
                finalAz *= GRAVITY_MPS2
            }
            finalGx = rgx
            finalGy = rgy
            finalGz = rgz
        }

        return ImuSample(
            sequence = seq,
            deviceTimestampMs = ts,
            receivedAtElapsedMs = nowElapsedMs,
            accelX = finalAx,
            accelY = finalAy,
            accelZ = finalAz,
            gyroX = finalGx,
            gyroY = finalGy,
            gyroZ = finalGz,
            sensorStatus = SensorHealthStatus.OK,
            provenance = DataProvenance.REAL_HARDWARE
        )
    }

    private fun optFiniteFloat(obj: JSONObject, key: String): Float? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val d = obj.optDouble(key, Double.NaN)
        if (!d.isFinite()) return null
        val f = d.toFloat()
        return if (f.isFinite()) f else null
    }

    private fun isAllZeroImu(sample: ImuSample): Boolean {
        val accelZero = abs(sample.accelX) < 1e-4f && abs(sample.accelY) < 1e-4f && abs(sample.accelZ) < 1e-4f
        val gyroZero = abs(sample.gyroX) < 1e-4f && abs(sample.gyroY) < 1e-4f && abs(sample.gyroZ) < 1e-4f
        return accelZero && gyroZero
    }

    private fun updateState(state: ConnectionState) {
        _connectionState.value = state
        _sensorData.update { it.copy(connectionState = state) }
    }

    private fun detectGravityAxis(x: Float, y: Float, z: Float): String {
        val ax = abs(x); val ay = abs(y); val az = abs(z)
        return when {
            !ax.isFinite() || !ay.isFinite() || !az.isFinite() -> "UNKNOWN"
            ax >= ay && ax >= az -> if (x >= 0f) "+X (${"%.2f".format(ax)})" else "-X (${"%.2f".format(ax)})"
            ay >= ax && ay >= az -> if (y >= 0f) "+Y (${"%.2f".format(ay)})" else "-Y (${"%.2f".format(ay)})"
            else -> if (z >= 0f) "+Z (${"%.2f".format(az)})" else "-Z (${"%.2f".format(az)})"
        }
    }

    internal fun evaluateHealthSummary(
        consecutiveErrors: Int,
        responseAgeMs: Long?,
        validZones: Int,
        imuValid: Boolean,
        gravityErrorMps2: Float?,
        crossSensorOk: Boolean
    ): String {
        val issues = mutableListOf<String>()
        if (consecutiveErrors > 0) issues.add("net_err=$consecutiveErrors")
        if (responseAgeMs != null && responseAgeMs >= 2_000L) issues.add("age=${responseAgeMs}ms")
        if (validZones == 0) issues.add("tof_no_valid_zones")
        if (!imuValid) issues.add("imu_invalid")
        if (gravityErrorMps2 != null && gravityErrorMps2 > 3.5f) {
            issues.add("imu_gravity_err=${"%.2f".format(gravityErrorMps2)}")
        }
        val state = when {
            consecutiveErrors >= 4 -> "ERROR"
            consecutiveErrors >= 2 || (responseAgeMs != null && responseAgeMs >= 2_000L) -> "DEGRADED_LINK"
            validZones == 0 && !imuValid -> "SENSORS_INVALID"
            !crossSensorOk -> "PARTIAL"
            else -> "HEALTHY"
        }
        return if (issues.isEmpty()) {
            "$state (tof=$validZones/64, imu=OK, src=$timestampSource)"
        } else {
            "$state (${issues.joinToString(",")}; src=$timestampSource)"
        }
    }

    companion object {
        private const val TAG = "WifiSensorProvider"
        const val DEFAULT_SENSOR_PATH = "/sensors"
        private const val GRAVITY_MPS2 = 9.80665f
        private const val STAGNANT_LIMIT = 25
    }
}
