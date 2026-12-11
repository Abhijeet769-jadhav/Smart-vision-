package com.smartvision.app.core.config

/**
 * Runtime configuration and user preferences defaults for SmartVision V1.0.
 * Thresholds and timeouts are experimental prototype starting points.
 */
enum class OperatingHardwareMode(val label: String, val isSimulated: Boolean) {
    FULL_SIMULATION("Full Simulation", true),
    PHONE_CAMERA_TEST("Phone Camera + Simulated Sensors", true),
    REAL_HARDWARE("Real Hardware (ESP32 BLE + Wi-Fi)", false),
    REAL_HARDWARE_WIFI("Real Hardware (Wi-Fi All-in-One)", false),
    NAVIGATION_TEST("GPS Navigation Test", false)
}

enum class WifiTopologyMode(val label: String) {
    ESP32_SOFT_AP("ESP32 Access Point (192.168.4.1)"),
    SMARTPHONE_HOTSPOT("Smartphone Hotspot"),
    SHARED_WIFI("Shared Local Wi-Fi")
}

enum class AppThemeMode {
    SYSTEM,
    LIGHT,
    DARK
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

data class AppSettings(
    val hardwareMode: OperatingHardwareMode = OperatingHardwareMode.FULL_SIMULATION,
    val esp32CameraUrl: String = DEFAULT_ESP32_STREAM_URL,
    val esp32CaptureUrl: String = DEFAULT_ESP32_CAPTURE_URL,
    val wifiTopology: WifiTopologyMode = WifiTopologyMode.ESP32_SOFT_AP,
    val languageCode: String = "en",
    val ttsSpeechRate: Float = 1.0f,
    val detectionConfidenceThreshold: Float = 0.45f,
    val distanceThresholdsCm: DistanceThresholdsCm = DistanceThresholdsCm(),
    val alertCooldownMs: Long = 2_500L,
    val criticalCooldownMs: Long = 1_200L,
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val highContrastMode: Boolean = false,
    val largeTypographyMode: Boolean = false,
    val reducedMotion: Boolean = false,
    val developerModeEnabled: Boolean = false,
    val onboardingCompleted: Boolean = false
) {
    companion object {
        const val DEFAULT_ESP32_STREAM_URL = "http://192.168.4.1/stream"
        const val DEFAULT_ESP32_CAPTURE_URL = "http://192.168.4.1/capture"
        const val DEFAULT_TARGET_WIDTH = 320
        const val DEFAULT_TARGET_HEIGHT = 240
    }
}
