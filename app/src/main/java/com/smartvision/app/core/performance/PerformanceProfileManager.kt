package com.smartvision.app.core.performance

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import com.smartvision.app.core.config.PerformanceProfileMode
import com.smartvision.app.domain.repositories.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

data class DevicePerformanceSnapshot(
    val requestedProfile: PerformanceProfileMode = PerformanceProfileMode.AUTO,
    val effectiveTier: PerformanceProfileMode = PerformanceProfileMode.LITE,
    val targetInputSize: Int = 320,
    val targetInferenceIntervalMs: Long = 260L,
    val allowGpuDelegate: Boolean = false,
    val thermalStatusCode: Int = 0,
    val thermalStatusLabel: String = "Nominal",
    val totalRamMb: Long = 0L,
    val availableRamMb: Long = 0L,
    val batteryPercent: Int? = null,
    val isCharging: Boolean = false,
    val cpuCores: Int = 4,
    val isCompatibleBaselineDevice: Boolean = true
)

/**
 * Monitors Android Thermal API (API 29+), RAM headroom, CPU cores, and battery level to
 * automatically schedule Lite (320p stability baseline), Balanced (416p), or Performance (640p) AI profiles.
 */
@Singleton
class PerformanceProfileManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager

    private val _snapshot = MutableStateFlow(computeSnapshot(PerformanceProfileMode.AUTO, false))
    val snapshot: StateFlow<DevicePerformanceSnapshot> = _snapshot.asStateFlow()

    private var requestedMode = PerformanceProfileMode.AUTO
    private var preferGpu = false
    private var currentThermalCode = readThermalStatus()

    private val thermalListener = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        PowerManager.OnThermalStatusChangedListener { status ->
            currentThermalCode = status
            refresh()
        }
    } else null

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            thermalListener?.let { listener ->
                runCatching { powerManager?.addThermalStatusListener(listener) }
            }
        }
        scope.launch {
            settingsRepository.settings.collect { s ->
                requestedMode = s.performanceProfile
                preferGpu = s.preferGpuAcceleration
                refresh()
            }
        }
    }

    fun refresh() {
        currentThermalCode = readThermalStatus()
        _snapshot.value = computeSnapshot(requestedMode, preferGpu)
    }

    internal fun resolveForInputs(
        requested: PerformanceProfileMode,
        preferGpu: Boolean,
        thermalStatus: Int,
        totalRamMb: Long,
        availableRamMb: Long,
        batteryPercent: Int?,
        isCharging: Boolean,
        cpuCores: Int
    ): DevicePerformanceSnapshot {
        val meetsBaseline = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && totalRamMb >= 3_500L
        val severeThermal = thermalStatus >= THERMAL_SEVERE
        val moderateThermal = thermalStatus >= THERMAL_MODERATE
        val lowBattery = batteryPercent != null && batteryPercent <= 20 && !isCharging
        val tightMemory = availableRamMb in 1L..900L

        val effectiveTier = when {
            severeThermal || (lowBattery && requested == PerformanceProfileMode.AUTO) || tightMemory ->
                PerformanceProfileMode.LITE
            requested == PerformanceProfileMode.LITE ->
                PerformanceProfileMode.LITE
            requested == PerformanceProfileMode.BALANCED ->
                if (moderateThermal) PerformanceProfileMode.LITE else PerformanceProfileMode.BALANCED
            requested == PerformanceProfileMode.PERFORMANCE ->
                if (moderateThermal) PerformanceProfileMode.BALANCED else PerformanceProfileMode.PERFORMANCE
            else -> { // AUTO: 320p stability baseline; scale up only with ample RAM/CPU & nominal thermal
                when {
                    thermalStatus > 0 || totalRamMb < 5_800L || cpuCores < 8 || lowBattery -> PerformanceProfileMode.LITE
                    totalRamMb >= 7_500L && cpuCores >= 8 && availableRamMb >= 2_500L && (batteryPercent == null || batteryPercent >= 50 || isCharging) ->
                        PerformanceProfileMode.PERFORMANCE
                    else -> PerformanceProfileMode.BALANCED
                }
            }
        }

        val inputSize = when (effectiveTier) {
            PerformanceProfileMode.LITE -> 320
            PerformanceProfileMode.BALANCED -> 416
            PerformanceProfileMode.PERFORMANCE -> 640
            PerformanceProfileMode.AUTO -> 320
        }

        val baseIntervalMs = when (effectiveTier) {
            PerformanceProfileMode.LITE -> 280L
            PerformanceProfileMode.BALANCED -> 170L
            PerformanceProfileMode.PERFORMANCE -> 120L
            PerformanceProfileMode.AUTO -> 280L
        }
        val finalIntervalMs = if (severeThermal) maxOf(baseIntervalMs, 550L)
        else if (moderateThermal) maxOf(baseIntervalMs, 320L)
        else baseIntervalMs

        val allowGpu = preferGpu && !severeThermal && effectiveTier != PerformanceProfileMode.LITE

        return DevicePerformanceSnapshot(
            requestedProfile = requested,
            effectiveTier = effectiveTier,
            targetInputSize = inputSize,
            targetInferenceIntervalMs = finalIntervalMs,
            allowGpuDelegate = allowGpu,
            thermalStatusCode = thermalStatus,
            thermalStatusLabel = thermalLabel(thermalStatus),
            totalRamMb = totalRamMb,
            availableRamMb = availableRamMb,
            batteryPercent = batteryPercent,
            isCharging = isCharging,
            cpuCores = cpuCores,
            isCompatibleBaselineDevice = meetsBaseline
        )
    }

    private fun computeSnapshot(requested: PerformanceProfileMode, preferGpu: Boolean): DevicePerformanceSnapshot {
        val memInfo = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memInfo)
        val totalMb = memInfo.totalMem / (1024L * 1024L)
        val availMb = memInfo.availMem / (1024L * 1024L)
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

        val batteryIntent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batteryPct = if (level >= 0 && scale > 0) (level * 100) / scale else null
        val plugged = batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val charging = plugged != 0

        return resolveForInputs(
            requested = requested,
            preferGpu = preferGpu,
            thermalStatus = currentThermalCode,
            totalRamMb = totalMb,
            availableRamMb = availMb,
            batteryPercent = batteryPct,
            isCharging = charging,
            cpuCores = cores
        )
    }

    private fun readThermalStatus(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { powerManager?.currentThermalStatus ?: 0 }.getOrDefault(0)
        } else 0
    }

    private fun thermalLabel(code: Int): String = when (code) {
        0 -> "Nominal"
        1 -> "Light"
        2 -> "Moderate (Throttling)"
        3 -> "Severe (Lite Protection)"
        4 -> "Critical"
        5 -> "Emergency"
        else -> "Thermal Code $code"
    }

    companion object {
        const val THERMAL_MODERATE = 2
        const val THERMAL_SEVERE = 3
    }
}
