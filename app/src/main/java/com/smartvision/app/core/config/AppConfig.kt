package com.smartvision.app.core.config

/**
 * Runtime configuration and user preferences defaults for SmartVision.
 * Glasses communicate over Wi-Fi (camera :81/stream, sensors /sensors);
 * Bluetooth is used exclusively by the smartphone for earbuds audio/microphone.
 */
enum class OperatingHardwareMode(val label: String) {
    REAL_HARDWARE_WIFI("SmartVision Glasses (Wi-Fi)"),
    PHONE_CAMERA_ONLY("Phone Camera (Diagnostic Only)")
}

enum class WarningVerbosity(val label: String) {
    CONCISE("Concise"),
    DETAILED("Detailed")
}

enum class PerformanceProfileMode(val label: String) {
    AUTO("Automatic (Adaptive)"),
    LITE("Lite (320p)"),
    BALANCED("Balanced (416p)"),
    PERFORMANCE("Performance (640p)")
}

data class DistanceThresholdsCm(
    val criticalCm: Int = 50,
    val warningCm: Int = 100,
    val awarenessCm: Int = 200
)

data class TofZoneMappingConfig(
    val leftCols: IntRange = 0..2,
    val centreCols: IntRange = 3..4,
    val rightCols: IntRange = 5..7,
    val flipHorizontal: Boolean = false,
    val flipVertical: Boolean = false
)

data class ImuAxisRemap(
    val accelXSource: Int = 0, val accelXSign: Float = 1f,
    val accelYSource: Int = 1, val accelYSign: Float = 1f,
    val accelZSource: Int = 2, val accelZSign: Float = 1f,
    val gyroXSource: Int = 0, val gyroXSign: Float = 1f,
    val gyroYSource: Int = 1, val gyroYSign: Float = 1f,
    val gyroZSource: Int = 2, val gyroZSign: Float = 1f
)

/**
 * Geometric & temporal calibration aligning camera FOV with VL53L5CX 8x8 zones and Madgwick AHRS.
 * Historical defaults (62/45 deg, 350 ms) are uncalibrated baselines pending physical measurement.
 */
data class CameraToTofCalibration(
    val version: Int = 1,
    val glassesId: String = "uncalibrated-default",
    val mountProfile: String = "unverified",
    val firmwareNote: String = "unknown",
    val calibrationVerified: Boolean = false,
    val residualErrorMm: Float? = null,
    val horizontalOffsetFraction: Float = 0f,
    val verticalOffsetFraction: Float = 0f,
    val cameraHorizontalFovDeg: Float = 62f,
    val cameraVerticalFovDeg: Float = 49f,
    val tofHorizontalFovDeg: Float = 45f,
    val tofVerticalFovDeg: Float = 45f,
    val timeSyncToleranceMs: Long = 350L,
    val madgwickBeta: Float = 0.08f,
    val imuUnitsVerified: Boolean = false,
    val imuAccelScaleToSi: Float = 9.80665f,
    val imuGyroScaleToDps: Float = 1.0f,
    val zoneMapping: TofZoneMappingConfig = TofZoneMappingConfig(),
    val imuAxisRemap: ImuAxisRemap = ImuAxisRemap()
)

data class AppSettings(
    val hardwareMode: OperatingHardwareMode = OperatingHardwareMode.REAL_HARDWARE_WIFI,
    val esp32Host: String = DEFAULT_ESP32_IP,
    val esp32CameraUrl: String = DEFAULT_ESP32_STREAM_URL,
    val esp32SensorUrl: String = DEFAULT_ESP32_SENSOR_URL,
    val ttsSpeechRate: Float = 1.0f,
    val ttsSpeechPitch: Float = 1.0f,
    val warningVerbosity: WarningVerbosity = WarningVerbosity.CONCISE,
    val detectionConfidenceThreshold: Float = 0.45f,
    val distanceThresholdsCm: DistanceThresholdsCm = DistanceThresholdsCm(),
    val alertCooldownMs: Long = 2_500L,
    val criticalCooldownMs: Long = 1_200L,
    val performanceProfile: PerformanceProfileMode = PerformanceProfileMode.AUTO,
    val preferGpuAcceleration: Boolean = false,
    val useCalibratedShadowFusion: Boolean = false,
    val useBrightnessEnhancement: Boolean = false,
    val calibration: CameraToTofCalibration = CameraToTofCalibration()
) {
    companion object {
        const val DEFAULT_ESP32_IP = "192.168.4.21"
        const val DEFAULT_ESP32_STREAM_URL = "http://192.168.4.21:81/stream"
        const val DEFAULT_ESP32_SENSOR_URL = "http://192.168.4.21/sensors"
        const val DEFAULT_ESP32_DASHBOARD_URL = "http://192.168.4.21/"
        const val DEFAULT_TARGET_WIDTH = 320
        const val DEFAULT_TARGET_HEIGHT = 240

        fun buildStreamUrl(hostOrUrl: String): String {
            val host = extractHost(hostOrUrl)
            return "http://$host:81/stream"
        }

        fun buildSensorUrl(hostOrUrl: String): String {
            val host = extractHost(hostOrUrl)
            return "http://$host/sensors"
        }

        fun extractHost(hostOrUrl: String): String {
            val trimmed = hostOrUrl.trim()
            if (trimmed.isEmpty()) return DEFAULT_ESP32_IP
            val withoutScheme = trimmed.removePrefix("http://").removePrefix("https://")
            val hostPort = withoutScheme.substringBefore('/')
            val hostOnly = hostPort.substringBefore(':').trim()
            return hostOnly.ifEmpty { DEFAULT_ESP32_IP }
        }
    }
}
