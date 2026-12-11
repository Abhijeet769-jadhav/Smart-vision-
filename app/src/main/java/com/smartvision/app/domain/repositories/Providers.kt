package com.smartvision.app.domain.repositories

import com.smartvision.app.core.config.AppSettings
import com.smartvision.app.core.config.AppThemeMode
import com.smartvision.app.core.config.DistanceThresholdsCm
import com.smartvision.app.core.config.OperatingHardwareMode
import com.smartvision.app.core.config.WarningVerbosity
import com.smartvision.app.core.config.WifiTopologyMode
import com.smartvision.app.domain.models.CameraFrame
import com.smartvision.app.domain.models.CameraMetrics
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.domain.models.DestinationCandidate
import com.smartvision.app.domain.models.DiagnosticCommand
import com.smartvision.app.domain.models.DiagnosticCommandResponse
import com.smartvision.app.domain.models.GeoPoint
import com.smartvision.app.domain.models.SensorFrame
import com.smartvision.app.domain.models.SerialLogEntry
import com.smartvision.app.domain.models.WalkingRoute
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

data class BleDiscoveredDevice(
    val name: String,
    val address: String,
    val rssi: Int,
    val isSmartVisionCandidate: Boolean
)

interface SensorDataProvider {
    val sensorData: StateFlow<SensorFrame>
    val discoveredDevices: StateFlow<List<BleDiscoveredDevice>>
    val isScanning: StateFlow<Boolean>

    suspend fun startScan()
    suspend fun stopScan()
    suspend fun connect(deviceAddress: String? = null)
    suspend fun disconnect()
    suspend fun reconnect()
}

interface CameraFrameProvider {
    val latestFrame: StateFlow<CameraFrame?>
    val metrics: StateFlow<CameraMetrics>

    suspend fun startStream(streamUrl: String)
    suspend fun stopStream()
    suspend fun captureSingleFrame(): CameraFrame?
}

interface NavigationRouteProvider {
    val providerName: String

    suspend fun searchDestinations(query: String, near: GeoPoint?): Result<List<DestinationCandidate>>
    suspend fun buildWalkingRoute(
        origin: GeoPoint,
        destination: GeoPoint,
        destinationName: String
    ): Result<WalkingRoute>
}

interface DiagnosticTransportProvider {
    val serialLogs: Flow<SerialLogEntry>
    val connectionState: StateFlow<ConnectionState>
    val supportedCommands: StateFlow<Set<DiagnosticCommand>>

    suspend fun sendCommand(command: DiagnosticCommand): DiagnosticCommandResponse
}

interface SettingsRepository {
    val settings: Flow<AppSettings>

    suspend fun setHardwareMode(mode: OperatingHardwareMode)
    suspend fun setEsp32CameraUrl(url: String)
    suspend fun setWifiTopology(topology: WifiTopologyMode)
    suspend fun setLanguageCode(code: String)
    suspend fun setTtsSpeechRate(rate: Float)
    suspend fun setTtsSpeechPitch(pitch: Float)
    suspend fun setWarningVerbosity(verbosity: WarningVerbosity)
    suspend fun setHapticFeedback(enabled: Boolean)
    suspend fun setDetectionConfidence(threshold: Float)
    suspend fun setDistanceThresholds(thresholds: DistanceThresholdsCm)
    suspend fun setAlertCooldownMs(cooldownMs: Long)
    suspend fun setThemeMode(mode: AppThemeMode)
    suspend fun setHighContrast(enabled: Boolean)
    suspend fun setLargeTypography(enabled: Boolean)
    suspend fun setReducedMotion(enabled: Boolean)
    suspend fun setDeveloperMode(enabled: Boolean)
    suspend fun setOnboardingCompleted(completed: Boolean)
}
