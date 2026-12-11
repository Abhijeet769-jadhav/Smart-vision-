package com.smartvision.app.core.config

/**
 * Runtime configuration and user preferences defaults for SmartVision V1.0.
 * Production builds contain real hardware and smartphone-sensor modes only.
 */
enum class OperatingHardwareMode(val label: String) {
    REAL_HARDWARE_WIFI("ESP32 Wi-Fi All-in-One (:81/:82)"),
    REAL_HARDWARE("ESP32 BLE GATT + Wi-Fi"),
    PHONE_CAMERA_ONLY("Phone CameraX (Local AI Only)")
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

enum class WarningVerbosity(val label: String) {
    CONCISE("Concise"),
    DETAILED("Detailed")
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
    val hardwareMode: OperatingHardwareMode = OperatingHardwareMode.REAL_HARDWARE_WIFI,
    val esp32CameraUrl: String = DEFAULT_ESP32_STREAM_URL,
    val esp32CaptureUrl: String = DEFAULT_ESP32_CAPTURE_URL,
    val wifiTopology: WifiTopologyMode = WifiTopologyMode.SHARED_WIFI,
    val languageCode: String = "en",
    val ttsSpeechRate: Float = 1.0f,
    val ttsSpeechPitch: Float = 1.0f,
    val warningVerbosity: WarningVerbosity = WarningVerbosity.DETAILED,
    val hapticFeedbackEnabled: Boolean = true,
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
        const val DEFAULT_ESP32_STREAM_URL = "http://192.168.4.1:81/stream"
        const val DEFAULT_ESP32_CAPTURE_URL = "http://192.168.4.1/capture"
        const val DEFAULT_TARGET_WIDTH = 320
        const val DEFAULT_TARGET_HEIGHT = 240
    }
}
