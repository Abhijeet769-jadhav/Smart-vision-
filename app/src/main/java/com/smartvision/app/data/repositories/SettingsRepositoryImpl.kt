package com.smartvision.app.data.repositories

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.smartvision.app.core.config.AppSettings
import com.smartvision.app.core.config.AppThemeMode
import com.smartvision.app.core.config.CameraToTofCalibration
import com.smartvision.app.core.config.DistanceThresholdsCm
import com.smartvision.app.core.config.OperatingHardwareMode
import com.smartvision.app.core.config.PerformanceProfileMode
import com.smartvision.app.core.config.TofZoneMappingConfig
import com.smartvision.app.core.config.WarningVerbosity
import com.smartvision.app.core.config.WifiTopologyMode
import com.smartvision.app.domain.repositories.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.smartVisionDataStore: DataStore<Preferences> by preferencesDataStore(name = "smartvision_settings")

@Singleton
class SettingsRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context
) : SettingsRepository {

    private object Keys {
        val HARDWARE_MODE = stringPreferencesKey("hardware_mode")
        val CAMERA_URL = stringPreferencesKey("esp32_camera_url")
        val WIFI_TOPOLOGY = stringPreferencesKey("wifi_topology")
        val LANGUAGE = stringPreferencesKey("language_code")
        val TTS_RATE = floatPreferencesKey("tts_rate")
        val TTS_PITCH = floatPreferencesKey("tts_pitch")
        val WARNING_VERBOSITY = stringPreferencesKey("warning_verbosity")
        val HAPTIC_FEEDBACK = booleanPreferencesKey("haptic_feedback")
        val HANDS_FREE_WAKE = booleanPreferencesKey("hands_free_wake_word")
        val CONFIDENCE = floatPreferencesKey("detection_confidence")
        val CRIT_CM = intPreferencesKey("threshold_critical_cm")
        val WARN_CM = intPreferencesKey("threshold_warning_cm")
        val AWARE_CM = intPreferencesKey("threshold_awareness_cm")
        val COOLDOWN_MS = longPreferencesKey("alert_cooldown_ms")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val HIGH_CONTRAST = booleanPreferencesKey("high_contrast")
        val LARGE_TYPE = booleanPreferencesKey("large_typography")
        val REDUCED_MOTION = booleanPreferencesKey("reduced_motion")
        val DEV_MODE = booleanPreferencesKey("developer_mode")
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_completed")
        val PERF_PROFILE = stringPreferencesKey("performance_profile")
        val PREFER_GPU = booleanPreferencesKey("prefer_gpu")
        val CAL_H_OFFSET = floatPreferencesKey("cal_horizontal_offset")
        val CAL_FLIP_H = booleanPreferencesKey("cal_flip_h")
        val CAL_FLIP_V = booleanPreferencesKey("cal_flip_v")
        val CAL_MADGWICK_BETA = floatPreferencesKey("cal_madgwick_beta")
    }

    override val settings: Flow<AppSettings> = context.smartVisionDataStore.data.map { prefs ->
        val mode = prefs[Keys.HARDWARE_MODE]?.let { runCatching { OperatingHardwareMode.valueOf(it) }.getOrNull() }
            ?: OperatingHardwareMode.REAL_HARDWARE_WIFI
        val topology = prefs[Keys.WIFI_TOPOLOGY]?.let { runCatching { WifiTopologyMode.valueOf(it) }.getOrNull() }
            ?: WifiTopologyMode.SHARED_WIFI
        val theme = prefs[Keys.THEME_MODE]?.let { runCatching { AppThemeMode.valueOf(it) }.getOrNull() }
            ?: AppThemeMode.SYSTEM
        val verbosity = prefs[Keys.WARNING_VERBOSITY]?.let { runCatching { WarningVerbosity.valueOf(it) }.getOrNull() }
            ?: WarningVerbosity.DETAILED

        val streamUrl = prefs[Keys.CAMERA_URL] ?: AppSettings.DEFAULT_ESP32_STREAM_URL
        val captureUrl = streamUrl.replace(":81/stream", "/capture").replace("/stream", "/capture")

        val perfProfile = prefs[Keys.PERF_PROFILE]?.let { runCatching { PerformanceProfileMode.valueOf(it) }.getOrNull() }
            ?: PerformanceProfileMode.AUTO

        AppSettings(
            hardwareMode = mode,
            esp32CameraUrl = streamUrl,
            esp32CaptureUrl = captureUrl,
            wifiTopology = topology,
            languageCode = prefs[Keys.LANGUAGE] ?: "en",
            ttsSpeechRate = prefs[Keys.TTS_RATE] ?: 1.0f,
            ttsSpeechPitch = prefs[Keys.TTS_PITCH] ?: 1.0f,
            warningVerbosity = verbosity,
            hapticFeedbackEnabled = prefs[Keys.HAPTIC_FEEDBACK] ?: true,
            handsFreeWakeWordEnabled = prefs[Keys.HANDS_FREE_WAKE] ?: true,
            detectionConfidenceThreshold = prefs[Keys.CONFIDENCE] ?: 0.45f,
            distanceThresholdsCm = DistanceThresholdsCm(
                criticalCm = prefs[Keys.CRIT_CM] ?: 50,
                warningCm = prefs[Keys.WARN_CM] ?: 100,
                awarenessCm = prefs[Keys.AWARE_CM] ?: 200
            ),
            alertCooldownMs = prefs[Keys.COOLDOWN_MS] ?: 2_500L,
            themeMode = theme,
            highContrastMode = prefs[Keys.HIGH_CONTRAST] ?: false,
            largeTypographyMode = prefs[Keys.LARGE_TYPE] ?: false,
            reducedMotion = prefs[Keys.REDUCED_MOTION] ?: false,
            developerModeEnabled = prefs[Keys.DEV_MODE] ?: false,
            onboardingCompleted = prefs[Keys.ONBOARDING_DONE] ?: false,
            performanceProfile = perfProfile,
            preferGpuAcceleration = prefs[Keys.PREFER_GPU] ?: true,
            calibration = CameraToTofCalibration(
                horizontalOffsetFraction = prefs[Keys.CAL_H_OFFSET] ?: 0f,
                madgwickBeta = prefs[Keys.CAL_MADGWICK_BETA] ?: 0.08f,
                zoneMapping = TofZoneMappingConfig(
                    flipHorizontal = prefs[Keys.CAL_FLIP_H] ?: false,
                    flipVertical = prefs[Keys.CAL_FLIP_V] ?: false
                )
            )
        )
    }

    override suspend fun setHardwareMode(mode: OperatingHardwareMode) {
        context.smartVisionDataStore.edit { it[Keys.HARDWARE_MODE] = mode.name }
    }

    override suspend fun setEsp32CameraUrl(url: String) {
        context.smartVisionDataStore.edit { it[Keys.CAMERA_URL] = url.trim() }
    }

    override suspend fun setWifiTopology(topology: WifiTopologyMode) {
        context.smartVisionDataStore.edit { it[Keys.WIFI_TOPOLOGY] = topology.name }
    }

    override suspend fun setLanguageCode(code: String) {
        context.smartVisionDataStore.edit { it[Keys.LANGUAGE] = code }
    }

    override suspend fun setTtsSpeechRate(rate: Float) {
        context.smartVisionDataStore.edit { it[Keys.TTS_RATE] = rate.coerceIn(0.6f, 1.8f) }
    }

    override suspend fun setTtsSpeechPitch(pitch: Float) {
        context.smartVisionDataStore.edit { it[Keys.TTS_PITCH] = pitch.coerceIn(0.7f, 1.5f) }
    }

    override suspend fun setWarningVerbosity(verbosity: WarningVerbosity) {
        context.smartVisionDataStore.edit { it[Keys.WARNING_VERBOSITY] = verbosity.name }
    }

    override suspend fun setHapticFeedback(enabled: Boolean) {
        context.smartVisionDataStore.edit { it[Keys.HAPTIC_FEEDBACK] = enabled }
    }

    override suspend fun setDetectionConfidence(threshold: Float) {
        context.smartVisionDataStore.edit { it[Keys.CONFIDENCE] = threshold.coerceIn(0.2f, 0.9f) }
    }

    override suspend fun setDistanceThresholds(thresholds: DistanceThresholdsCm) {
        context.smartVisionDataStore.edit {
            it[Keys.CRIT_CM] = thresholds.criticalCm
            it[Keys.WARN_CM] = thresholds.warningCm
            it[Keys.AWARE_CM] = thresholds.awarenessCm
        }
    }

    override suspend fun setAlertCooldownMs(cooldownMs: Long) {
        context.smartVisionDataStore.edit { it[Keys.COOLDOWN_MS] = cooldownMs.coerceIn(500L, 10_000L) }
    }

    override suspend fun setThemeMode(mode: AppThemeMode) {
        context.smartVisionDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    override suspend fun setHighContrast(enabled: Boolean) {
        context.smartVisionDataStore.edit { it[Keys.HIGH_CONTRAST] = enabled }
    }

    override suspend fun setLargeTypography(enabled: Boolean) {
        context.smartVisionDataStore.edit { it[Keys.LARGE_TYPE] = enabled }
    }

    override suspend fun setReducedMotion(enabled: Boolean) {
        context.smartVisionDataStore.edit { it[Keys.REDUCED_MOTION] = enabled }
    }

    override suspend fun setDeveloperMode(enabled: Boolean) {
        context.smartVisionDataStore.edit { it[Keys.DEV_MODE] = enabled }
    }

    override suspend fun setOnboardingCompleted(completed: Boolean) {
        context.smartVisionDataStore.edit { it[Keys.ONBOARDING_DONE] = completed }
    }

    override suspend fun setHandsFreeWakeWord(enabled: Boolean) {
        context.smartVisionDataStore.edit { it[Keys.HANDS_FREE_WAKE] = enabled }
    }

    override suspend fun setPerformanceProfile(profile: PerformanceProfileMode) {
        context.smartVisionDataStore.edit { it[Keys.PERF_PROFILE] = profile.name }
    }

    override suspend fun setPreferGpuAcceleration(enabled: Boolean) {
        context.smartVisionDataStore.edit { it[Keys.PREFER_GPU] = enabled }
    }

    override suspend fun setCalibration(calibration: CameraToTofCalibration) {
        context.smartVisionDataStore.edit {
            it[Keys.CAL_H_OFFSET] = calibration.horizontalOffsetFraction.coerceIn(-0.3f, 0.3f)
            it[Keys.CAL_FLIP_H] = calibration.zoneMapping.flipHorizontal
            it[Keys.CAL_FLIP_V] = calibration.zoneMapping.flipVertical
            it[Keys.CAL_MADGWICK_BETA] = calibration.madgwickBeta.coerceIn(0.01f, 0.5f)
        }
    }
}
