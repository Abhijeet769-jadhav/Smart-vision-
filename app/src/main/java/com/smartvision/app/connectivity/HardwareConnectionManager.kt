package com.smartvision.app.connectivity

import com.smartvision.app.core.config.AppSettings
import com.smartvision.app.core.config.OperatingHardwareMode
import com.smartvision.app.domain.models.CameraFrame
import com.smartvision.app.domain.models.CameraMetrics
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.domain.models.DiagnosticCommand
import com.smartvision.app.domain.models.DiagnosticCommandResponse
import com.smartvision.app.domain.models.SensorFrame
import com.smartvision.app.domain.models.SerialLogEntry
import com.smartvision.app.domain.repositories.BleDiscoveredDevice
import com.smartvision.app.domain.repositories.CameraFrameProvider
import com.smartvision.app.domain.repositories.DiagnosticTransportProvider
import com.smartvision.app.domain.repositories.SensorDataProvider
import com.smartvision.app.domain.repositories.SettingsRepository
import com.smartvision.app.simulation.MockCameraProvider
import com.smartvision.app.simulation.MockSensorProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates the active hardware/simulation providers based on [OperatingHardwareMode].
 * Never silently replaces real hardware with simulation: switching providers is explicit
 * and reflected in ConnectionState and DataProvenance.
 */
@Singleton
class HardwareConnectionManager @Inject constructor(
    private val bleManager: BleManager,
    private val wifiCameraManager: WifiCameraManager,
    private val wifiSensorProvider: WifiSensorProvider,
    val phoneCameraProvider: PhoneCameraProvider,
    private val mockSensorProvider: MockSensorProvider,
    private val mockCameraProvider: MockCameraProvider,
    private val settingsRepository: SettingsRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _currentMode = MutableStateFlow(OperatingHardwareMode.FULL_SIMULATION)
    val currentMode: StateFlow<OperatingHardwareMode> = _currentMode.asStateFlow()

    private var latestSettings: AppSettings = AppSettings()

    init {
        scope.launch {
            settingsRepository.settings.collect { s ->
                val previousMode = _currentMode.value
                latestSettings = s
                wifiSensorProvider.setBaseUrlFromCameraUrl(s.esp32CameraUrl)
                _currentMode.value = s.hardwareMode
                if (previousMode != s.hardwareMode) {
                    stopAllStreams()
                }
            }
        }
    }

    private fun activeSensorProvider(mode: OperatingHardwareMode): SensorDataProvider = when (mode) {
        OperatingHardwareMode.REAL_HARDWARE -> bleManager
        OperatingHardwareMode.REAL_HARDWARE_WIFI -> wifiSensorProvider
        OperatingHardwareMode.FULL_SIMULATION,
        OperatingHardwareMode.PHONE_CAMERA_TEST,
        OperatingHardwareMode.NAVIGATION_TEST -> mockSensorProvider
    }

    private fun activeCameraProvider(mode: OperatingHardwareMode): CameraFrameProvider = when (mode) {
        OperatingHardwareMode.REAL_HARDWARE,
        OperatingHardwareMode.REAL_HARDWARE_WIFI -> wifiCameraManager
        OperatingHardwareMode.PHONE_CAMERA_TEST -> phoneCameraProvider
        OperatingHardwareMode.FULL_SIMULATION,
        OperatingHardwareMode.NAVIGATION_TEST -> mockCameraProvider
    }

    private fun activeDiagnosticProvider(mode: OperatingHardwareMode): DiagnosticTransportProvider = when (mode) {
        OperatingHardwareMode.REAL_HARDWARE -> bleManager
        OperatingHardwareMode.REAL_HARDWARE_WIFI -> wifiSensorProvider
        OperatingHardwareMode.FULL_SIMULATION,
        OperatingHardwareMode.PHONE_CAMERA_TEST,
        OperatingHardwareMode.NAVIGATION_TEST -> mockSensorProvider
    }

    @Suppress("OPT_IN_USAGE")
    val sensorData: StateFlow<SensorFrame> = _currentMode
        .flatMapLatest { activeSensorProvider(it).sensorData }
        .stateIn(scope, SharingStarted.Eagerly, SensorFrame())

    @Suppress("OPT_IN_USAGE")
    val discoveredDevices: StateFlow<List<BleDiscoveredDevice>> = _currentMode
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

    @Suppress("OPT_IN_USAGE")
    val diagnosticConnectionState: StateFlow<ConnectionState> = _currentMode
        .flatMapLatest { activeDiagnosticProvider(it).connectionState }
        .stateIn(scope, SharingStarted.Eagerly, ConnectionState.DISCONNECTED)

    @Suppress("OPT_IN_USAGE")
    val serialLogs: Flow<SerialLogEntry> = _currentMode
        .flatMapLatest { activeDiagnosticProvider(it).serialLogs }

    val discoveredBleServices: StateFlow<List<String>> = bleManager.discoveredServiceSummary

    suspend fun startBleScan() = activeSensorProvider(_currentMode.value).startScan()
    suspend fun stopBleScan() = activeSensorProvider(_currentMode.value).stopScan()
    suspend fun connectGlasses(address: String? = null) = activeSensorProvider(_currentMode.value).connect(address)
    suspend fun disconnectGlasses() = activeSensorProvider(_currentMode.value).disconnect()
    suspend fun reconnectGlasses() = activeSensorProvider(_currentMode.value).reconnect()

    suspend fun startCameraStream() {
        activeCameraProvider(_currentMode.value).startStream(latestSettings.esp32CameraUrl)
    }

    suspend fun stopCameraStream() {
        activeCameraProvider(_currentMode.value).stopStream()
    }

    suspend fun captureTestFrame(): CameraFrame? =
        activeCameraProvider(_currentMode.value).captureSingleFrame()

    suspend fun sendDiagnosticCommand(command: DiagnosticCommand): DiagnosticCommandResponse =
        activeDiagnosticProvider(_currentMode.value).sendCommand(command)

    fun zeroImuReference() {
        when (_currentMode.value) {
            OperatingHardwareMode.REAL_HARDWARE_WIFI -> wifiSensorProvider.zeroImuReference()
            OperatingHardwareMode.REAL_HARDWARE -> Unit
            else -> mockSensorProvider.zeroImuReference()
        }
    }

    private suspend fun stopAllStreams() {
        runCatching { bleManager.disconnect() }
        runCatching { wifiSensorProvider.disconnect() }
        runCatching { wifiCameraManager.stopStream() }
        runCatching { phoneCameraProvider.stopStream() }
        runCatching { mockSensorProvider.disconnect() }
        runCatching { mockCameraProvider.stopStream() }
    }
}
