package com.smartvision.app.connectivity

import com.smartvision.app.core.config.AppSettings
import com.smartvision.app.core.config.OperatingHardwareMode
import com.smartvision.app.domain.models.CameraFrame
import com.smartvision.app.domain.models.CameraMetrics
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.domain.models.SensorFrame
import com.smartvision.app.domain.repositories.CameraFrameProvider
import com.smartvision.app.domain.repositories.DiscoveredGlassesDevice
import com.smartvision.app.domain.repositories.SensorDataProvider
import com.smartvision.app.domain.repositories.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sensor provider used in PHONE_CAMERA_ONLY mode where external Wi-Fi glasses sensors
 * are not active. Never fabricates or simulates ToF/IMU readings.
 */
@Singleton
class UnavailableSensorProvider @Inject constructor() : SensorDataProvider {
    override val sensorData: StateFlow<SensorFrame> = MutableStateFlow(SensorFrame(connectionState = ConnectionState.DISCONNECTED))
    override val discoveredDevices: StateFlow<List<DiscoveredGlassesDevice>> = MutableStateFlow(emptyList())
    override val isScanning: StateFlow<Boolean> = MutableStateFlow(false)

    override suspend fun startScan() {}
    override suspend fun stopScan() {}
    override suspend fun connect(deviceAddress: String?) {}
    override suspend fun disconnect() {}
    override suspend fun reconnect() {}
}

/**
 * Single source of truth coordinating Wi-Fi glasses (:81/stream, /sensors) and
 * diagnostic Smartphone CameraX fallback. Never auto-connects on startup.
 */
@Singleton
class HardwareConnectionManager @Inject constructor(
    private val wifiCameraManager: WifiCameraManager,
    private val wifiSensorProvider: WifiSensorProvider,
    val phoneCameraProvider: PhoneCameraProvider,
    private val unavailableSensorProvider: UnavailableSensorProvider,
    private val settingsRepository: SettingsRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _currentMode = MutableStateFlow(OperatingHardwareMode.REAL_HARDWARE_WIFI)
    val currentMode: StateFlow<OperatingHardwareMode> = _currentMode.asStateFlow()

    private var latestSettings: AppSettings = AppSettings()

    init {
        scope.launch {
            settingsRepository.settings.collect { s ->
                val previousMode = _currentMode.value
                latestSettings = s
                wifiSensorProvider.setHost(s.esp32Host)
                wifiSensorProvider.setMadgwickBeta(s.calibration.madgwickBeta)
                wifiSensorProvider.setImuAxisRemap(s.calibration.imuAxisRemap)
                wifiSensorProvider.configureVerifiedImuUnits(
                    accelToSi = s.calibration.imuAccelScaleToSi,
                    gyroToDps = s.calibration.imuGyroScaleToDps,
                    verified = s.calibration.imuUnitsVerified
                )
                _currentMode.value = s.hardwareMode
                if (previousMode != s.hardwareMode) {
                    stopAllStreams()
                }
            }
        }
    }

    private fun activeSensorProvider(mode: OperatingHardwareMode): SensorDataProvider = when (mode) {
        OperatingHardwareMode.REAL_HARDWARE_WIFI -> wifiSensorProvider
        OperatingHardwareMode.PHONE_CAMERA_ONLY -> unavailableSensorProvider
    }

    private fun activeCameraProvider(mode: OperatingHardwareMode): CameraFrameProvider = when (mode) {
        OperatingHardwareMode.REAL_HARDWARE_WIFI -> wifiCameraManager
        OperatingHardwareMode.PHONE_CAMERA_ONLY -> phoneCameraProvider
    }

    @Suppress("OPT_IN_USAGE")
    val sensorData: StateFlow<SensorFrame> = _currentMode
        .flatMapLatest { activeSensorProvider(it).sensorData }
        .stateIn(scope, SharingStarted.Eagerly, SensorFrame())

    @Suppress("OPT_IN_USAGE")
    val discoveredDevices: StateFlow<List<DiscoveredGlassesDevice>> = _currentMode
        .flatMapLatest { activeSensorProvider(it).discoveredDevices }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    @Suppress("OPT_IN_USAGE")
    val isScanning: StateFlow<Boolean> = _currentMode
        .flatMapLatest { activeSensorProvider(it).isScanning }
        .stateIn(scope, SharingStarted.Eagerly, false)

    @Suppress("OPT_IN_USAGE")
    val latestCameraFrame: StateFlow<CameraFrame?> = _currentMode
        .flatMapLatest { activeCameraProvider(it).latestFrame }
        .stateIn(scope, SharingStarted.Eagerly, null)

    @Suppress("OPT_IN_USAGE")
    val cameraMetrics: StateFlow<CameraMetrics> = _currentMode
        .flatMapLatest { activeCameraProvider(it).metrics }
        .stateIn(scope, SharingStarted.Eagerly, CameraMetrics())

    val sensorLastError: StateFlow<String?> = wifiSensorProvider.lastError

    suspend fun startGlassesScan() = activeSensorProvider(_currentMode.value).startScan()
    suspend fun stopGlassesScan() = activeSensorProvider(_currentMode.value).stopScan()

    suspend fun connectGlasses(address: String? = null) {
        val targetHost = address?.takeIf { it.isNotBlank() } ?: latestSettings.esp32Host
        activeSensorProvider(_currentMode.value).connect(targetHost)
    }

    suspend fun disconnectGlasses() {
        activeSensorProvider(_currentMode.value).disconnect()
        wifiCameraManager.stopStream()
    }

    suspend fun reconnectGlasses() {
        disconnectGlasses()
        connectGlasses()
    }

    suspend fun probeEsp32Host(host: String = latestSettings.esp32Host): Boolean =
        wifiSensorProvider.probeOnce(host)

    suspend fun startCameraStream() {
        val url = AppSettings.buildStreamUrl(latestSettings.esp32Host)
        activeCameraProvider(_currentMode.value).startStream(url)
    }

    suspend fun stopCameraStream() {
        activeCameraProvider(_currentMode.value).stopStream()
    }

    suspend fun captureTestFrame(): CameraFrame? =
        activeCameraProvider(_currentMode.value).captureSingleFrame()

    fun zeroImuReference() {
        if (_currentMode.value == OperatingHardwareMode.REAL_HARDWARE_WIFI) {
            wifiSensorProvider.zeroImuReference()
        }
    }

    fun calibrateImuStationary(): Boolean {
        return if (_currentMode.value == OperatingHardwareMode.REAL_HARDWARE_WIFI) {
            wifiSensorProvider.calibrateGyroBias()
        } else false
    }

    fun captureImuStationaryBiasWithDetails(): BiasCalibrationResult {
        return if (_currentMode.value == OperatingHardwareMode.REAL_HARDWARE_WIFI) {
            wifiSensorProvider.captureImuStationaryBiasWithDetails()
        } else {
            BiasCalibrationResult(false, 0, Float.NaN, 0f, 0f, 0f, "External IMU unavailable in Phone Camera mode.")
        }
    }

    fun resetImuCalibration() {
        if (_currentMode.value == OperatingHardwareMode.REAL_HARDWARE_WIFI) {
            wifiSensorProvider.resetImuCalibration()
        }
    }

    fun setImuAxisRemap(remap: com.smartvision.app.core.config.ImuAxisRemap) {
        wifiSensorProvider.setImuAxisRemap(remap)
    }

    fun setRawSensorCallback(cb: ((org.json.JSONObject, Long, Long) -> Unit)?) {
        wifiSensorProvider.setRawSensorCallback(cb)
    }

    fun rawAccelSnapshot(): Triple<Float?, Float?, Float?> = Triple(
        wifiSensorProvider.lastRawAccelX,
        wifiSensorProvider.lastRawAccelY,
        wifiSensorProvider.lastRawAccelZ
    )

    fun rawAccelMagnitude(): Float? = wifiSensorProvider.lastRawAccelMagnitude
    fun imuGravityAxis(): String = wifiSensorProvider.lastImuGravityAxis
    fun androidResponseSequence(): Long = wifiSensorProvider.androidResponseSequence()
    fun timestampSource(): String = wifiSensorProvider.timestampSource
    fun sensorHealthSummary(): String = wifiSensorProvider.sensorHealthSummary

    fun captureEngineeringDiagnostics(): com.smartvision.app.hardwarelab.EngineeringDiagnosticsSnapshot {
        val now = android.os.SystemClock.elapsedRealtime()
        val tsSource = wifiSensorProvider.timestampSource
        val hwStatus = if (tsSource == "FIRMWARE_V2") {
            "FIRMWARE_V2 (boot_id/age_ms present; exposure time unknown)"
        } else {
            "ANDROID_RECEIVE_ONLY (fixed legacy firmware; no hardware timestamps)"
        }
        return com.smartvision.app.hardwarelab.EngineeringDiagnosticsSnapshot(
            capturedAtElapsedMs = now,
            selectedNetworkInfo = wifiSensorProvider.selectedNetworkInfo,
            sensorHttpLatencyMs = wifiSensorProvider.lastHttpLatencyMs,
            sensorFreshnessMs = wifiSensorProvider.currentSensorFreshnessMs(now),
            consecutiveSensorErrors = wifiSensorProvider.consecutivePollErrors,
            totalWifiRecoveries = wifiSensorProvider.totalWifiRecoveries,
            identicalSensorPayloadCount = wifiSensorProvider.identicalPayloadCount,
            cameraFrameAgeMs = wifiCameraManager.currentFrameAgeMs(now),
            cameraDecodeLatencyMs = wifiCameraManager.lastDecodeLatencyMs,
            cameraRetryCount = wifiCameraManager.streamRetryCount,
            hardwareCaptureTimestampStatus = hwStatus,
            rawTofDistancesMm = wifiSensorProvider.lastRawTofDistancesMm?.copyOf(),
            rawTofValidity = wifiSensorProvider.lastRawTofValidity?.copyOf(),
            rawTofReceivedElapsedMs = wifiSensorProvider.lastRawTofReceivedElapsedMs,
            androidResponseSequence = wifiSensorProvider.androidResponseSequence(),
            timestampSource = tsSource,
            sensorHealthSummary = wifiSensorProvider.sensorHealthSummary
        )
    }

    private suspend fun stopAllStreams() {
        runCatching { wifiSensorProvider.disconnect() }
        runCatching { wifiCameraManager.stopStream() }
        runCatching { phoneCameraProvider.stopStream() }
    }
}
