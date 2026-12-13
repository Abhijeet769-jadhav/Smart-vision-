package com.smartvision.app.domain.repositories

import com.smartvision.app.core.config.AppSettings
import com.smartvision.app.core.config.CameraToTofCalibration
import com.smartvision.app.core.config.OperatingHardwareMode
import com.smartvision.app.domain.models.CameraFrame
import com.smartvision.app.domain.models.CameraMetrics
import com.smartvision.app.domain.models.SensorFrame
import kotlinx.coroutines.flow.StateFlow

data class DiscoveredGlassesDevice(
    val name: String,
    val address: String,
    val signalDbm: Int = 0,
    val isSmartVisionCandidate: Boolean = true
)

interface SensorDataProvider {
    val sensorData: StateFlow<SensorFrame>
    val discoveredDevices: StateFlow<List<DiscoveredGlassesDevice>>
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

interface SettingsRepository {
    val settings: StateFlow<AppSettings>
    suspend fun setHardwareMode(mode: OperatingHardwareMode)
    suspend fun setEsp32Ip(hostOrUrl: String)
    suspend fun setCalibration(calibration: CameraToTofCalibration)
}
