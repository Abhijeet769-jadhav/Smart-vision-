package com.smartvision.app.data.repositories

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.smartvision.app.core.config.AppSettings
import com.smartvision.app.core.config.CameraToTofCalibration
import com.smartvision.app.core.config.OperatingHardwareMode
import com.smartvision.app.core.config.TofZoneMappingConfig
import com.smartvision.app.domain.repositories.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

private val Context.smartVisionDataStore: DataStore<Preferences> by preferencesDataStore(name = "smartvision_settings")

@Singleton
class SettingsRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context
) : SettingsRepository {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private object Keys {
        val HARDWARE_MODE = stringPreferencesKey("hardware_mode")
        val ESP32_IP = stringPreferencesKey("esp32_ip")
        val CAL_H_OFFSET = floatPreferencesKey("cal_horizontal_offset")
        val CAL_FLIP_H = booleanPreferencesKey("cal_flip_h")
        val CAL_FLIP_V = booleanPreferencesKey("cal_flip_v")
        val CAL_MADGWICK_BETA = floatPreferencesKey("cal_madgwick_beta")
    }

    override val settings: StateFlow<AppSettings> = context.smartVisionDataStore.data.map { prefs ->
        val mode = prefs[Keys.HARDWARE_MODE]?.let {
            runCatching { OperatingHardwareMode.valueOf(it) }.getOrNull()
        } ?: OperatingHardwareMode.REAL_HARDWARE_WIFI
        val host = AppSettings.extractHost(prefs[Keys.ESP32_IP] ?: AppSettings.DEFAULT_ESP32_IP)
        AppSettings(
            hardwareMode = mode,
            esp32Host = host,
            esp32CameraUrl = AppSettings.buildStreamUrl(host),
            esp32SensorUrl = AppSettings.buildSensorUrl(host),
            calibration = CameraToTofCalibration(
                horizontalOffsetFraction = prefs[Keys.CAL_H_OFFSET] ?: 0f,
                madgwickBeta = prefs[Keys.CAL_MADGWICK_BETA] ?: 0.08f,
                zoneMapping = TofZoneMappingConfig(
                    flipHorizontal = prefs[Keys.CAL_FLIP_H] ?: false,
                    flipVertical = prefs[Keys.CAL_FLIP_V] ?: false
                )
            )
        )
    }.stateIn(scope, SharingStarted.Eagerly, AppSettings())

    override suspend fun setHardwareMode(mode: OperatingHardwareMode) {
        context.smartVisionDataStore.edit { it[Keys.HARDWARE_MODE] = mode.name }
    }

    override suspend fun setEsp32Ip(hostOrUrl: String) {
        val host = AppSettings.extractHost(hostOrUrl)
        context.smartVisionDataStore.edit { it[Keys.ESP32_IP] = host }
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
