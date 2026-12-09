package com.smartvision.app.hardwarelab

import com.smartvision.app.connectivity.HardwareConnectionManager
import com.smartvision.app.connectivity.TofProcessor
import com.smartvision.app.domain.models.PlotSample
import com.smartvision.app.domain.models.PlotSignal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Arduino IDE Serial Plotter manager with bounded sample buffer, multi-signal selection,
 * time-window filtering, pause/resume, and CSV export.
 */
@Singleton
class SerialPlotterManager @Inject constructor(
    private val hardwareConnectionManager: HardwareConnectionManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val tofProcessor = TofProcessor()

    private val _samples = MutableStateFlow<List<PlotSample>>(emptyList())
    val samples: StateFlow<List<PlotSample>> = _samples.asStateFlow()

    private val _selectedSignals = MutableStateFlow(
        setOf(PlotSignal.ACCEL_X, PlotSignal.ACCEL_Y, PlotSignal.ACCEL_Z)
    )
    val selectedSignals: StateFlow<Set<PlotSignal>> = _selectedSignals.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    private val _windowSeconds = MutableStateFlow(10)
    val windowSeconds: StateFlow<Int> = _windowSeconds.asStateFlow()

    init {
        scope.launch {
            hardwareConnectionManager.sensorData.collect { frame ->
                if (_isPaused.value) return@collect
                if (frame.tof == null && frame.imu == null) return@collect

                val tofSummary = frame.tof?.let { tofProcessor.summarize(it) }
                val map = mutableMapOf<PlotSignal, Float>()
                frame.imu?.let { imu ->
                    map[PlotSignal.ACCEL_X] = imu.accelX
                    map[PlotSignal.ACCEL_Y] = imu.accelY
                    map[PlotSignal.ACCEL_Z] = imu.accelZ
                    map[PlotSignal.GYRO_X] = imu.gyroX
                    map[PlotSignal.GYRO_Y] = imu.gyroY
                    map[PlotSignal.GYRO_Z] = imu.gyroZ
                    map[PlotSignal.ROLL] = imu.rollDeg
                    map[PlotSignal.PITCH] = imu.pitchDeg
                }
                tofSummary?.let { tof ->
                    tof.minDistanceMm?.let { map[PlotSignal.MIN_DISTANCE_MM] = it.toFloat() }
                    tof.leftMinMm?.let { map[PlotSignal.LEFT_DISTANCE_MM] = it.toFloat() }
                    tof.centreMinMm?.let { map[PlotSignal.CENTRE_DISTANCE_MM] = it.toFloat() }
                    tof.rightMinMm?.let { map[PlotSignal.RIGHT_DISTANCE_MM] = it.toFloat() }
                }
                map[PlotSignal.PACKET_RATE_HZ] = frame.packetRateHz

                appendSample(PlotSample(timestampMs = System.currentTimeMillis(), values = map))
            }
        }
    }

    @Synchronized
    private fun appendSample(sample: PlotSample) {
        val current = _samples.value
        _samples.value = if (current.size >= MAX_PLOT_SAMPLES) {
            current.drop(current.size - MAX_PLOT_SAMPLES + 1) + sample
        } else {
            current + sample
        }
    }

    fun toggleSignal(signal: PlotSignal) {
        val current = _selectedSignals.value
        _selectedSignals.value = if (signal in current && current.size > 1) {
            current - signal
        } else {
            current + signal
        }
    }

    fun selectSignalPreset(signals: Set<PlotSignal>) {
        if (signals.isNotEmpty()) {
            _selectedSignals.value = signals
        }
    }

    fun togglePaused() {
        _isPaused.value = !_isPaused.value
    }

    fun setWindowSeconds(seconds: Int) {
        _windowSeconds.value = seconds.coerceIn(5, 30)
    }

    fun clear() {
        _samples.value = emptyList()
    }

    fun visibleSamples(nowMs: Long = System.currentTimeMillis()): List<PlotSample> {
        val cutoff = nowMs - (_windowSeconds.value * 1_000L)
        return _samples.value.filter { it.timestampMs >= cutoff }
    }

    fun exportCsv(): String {
        val signals = _selectedSignals.value.toList()
        val header = (listOf("timestamp_ms") + signals.map { "${it.name} (${it.unit})" }).joinToString(",")
        val rows = _samples.value.map { sample ->
            val cols = listOf(sample.timestampMs.toString()) + signals.map { sig ->
                sample.values[sig]?.toString() ?: ""
            }
            cols.joinToString(",")
        }
        return (listOf(header) + rows).joinToString("\n")
    }

    companion object {
        const val MAX_PLOT_SAMPLES = 250
    }
}
