package com.smartvision.fusion

import android.os.SystemClock
import com.smartvision.fusion.WalkingFusion.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * One worker plus at most one waiting camera frame. Use owned frames, never
 * recycle a shared Preview bitmap. The parent supplies an inference dispatcher.
 */
class LatestCameraFrame<T : Any>(
    scope: CoroutineScope,
    private val release: (T) -> Unit,
    private val infer: suspend (T) -> Unit
) {
    private val queue = Channel<T>(Channel.CONFLATED, onUndeliveredElement = release)
    private val worker = scope.launch {
        try {
            for (frame in queue) try { infer(frame) } finally { release(frame) }
        } finally {
            queue.cancel()
        }
    }
    fun offer(frame: T) {
        if (queue.trySend(frame).isFailure) release(frame)
    }
    fun stop() {
        queue.cancel()
        worker.cancel()
    }
}

/** Only use conversion factors after confirming firmware units and mount. */
data class ImuUnits(val accelToSi: Double, val gyroToDps: Double) {
    init { require(accelToSi.isFinite() && accelToSi > 0 && gyroToDps.isFinite() && gyroToDps > 0) }
}

object SensorPacket {
    /** Return null for malformed/unknown formats, never silently downgrade a broken v2 packet. */
    fun read(json: JSONObject, units: ImuUnits?): Scan? {
        fun integral(x: Any?): Long? {
            val d = (x as? Number)?.toDouble() ?: return null
            return if (d.isFinite() && d == d.toLong().toDouble()) d.toLong() else null
        }
        fun field(name: String) = integral(json.opt(name)) ?: -1L
        fun grid(key: String): IntArray? {
            val a = json.optJSONArray(key) ?: return null
            if (a.length() != 64) return null
            return IntArray(64) { i ->
                integral(a.opt(i))?.takeIf { it in 0L..65535L }?.toInt() ?: -1
            }
        }
        fun readImu(u: ImuUnits?): Imu? = u?.let {
            val v = listOf("ax", "ay", "az", "gx", "gy", "gz").map { key ->
                (json.opt(key) as? Number)?.toDouble() ?: Double.NaN
            }
            if (v.all { d -> d.isFinite() }) Imu(
                v[0] * it.accelToSi, v[1] * it.accelToSi, v[2] * it.accelToSi,
                v[3] * it.gyroToDps, v[4] * it.gyroToDps, v[5] * it.gyroToDps
            ) else null
        }
        val mm = grid("distance") ?: return null
        if (!json.has("sv_version")) {
            if (listOf("boot_id", "tof_sequence", "tof_age_ms", "target_status").any { json.has(it) })
                return null
            // Legacy fixed firmware: parse IMU only when caller supplies verified ImuUnits.
            return Scan(true, -1, -1, -1, -1, -1, mm, null, readImu(units))
        }
        if (field("sv_version") != 2L) return null
        val status = grid("target_status") ?: return null
        return Scan(false, field("boot_id"), field("tof_sequence"), field("tof_age_ms"),
            field("imu_sequence"), field("imu_age_ms"), mm, status, readImu(units))
    }
}

/**
 * Call sensors() at the single-flight HTTP boundary. Keep sink nonblocking.
 * Give the watchdog a supervised scope separate from inference and network I/O.
 * Camera timestamps are Android JPEG start-of-image receipt, never inference finish.
 */
class FusionSession(
    scope: CoroutineScope, config: Config, policy: Policy,
    watchdogMs: Long, private val units: ImuUnits?,
    enableRawCandidates: Boolean = false,
    private val sink: (Decision) -> Unit,
    private val onObservation: ((Decision, Scan?, Long, Long) -> Unit)? = null
) {
    private val core = WalkingFusion(config, policy, enableRawCandidates)
    private var closed = false
    private var latest: Vision? = null
    private var lastState: State? = null
    private var cameraBarrier = -1L
    private var lastRequest = -1L
    private var boot: Long? = null
    @Volatile private var androidResponseSeq = 0L
    init { require(watchdogMs in 1L..config.rangeMs) }
    /** Monotonic Android-side HTTP response sequence (distinct from hardware tof_sequence). */
    fun androidResponseSequence(): Long = androidResponseSeq
    private val timer = scope.launch {
        while (true) {
            delay(watchdogMs)
            expire()
        }
    }
    private fun forgetCamera(now: Long) {
        latest = null
        cameraBarrier = maxOf(now, cameraBarrier)
    }
    @Synchronized private fun expire() {
        if (closed) return
        val now = SystemClock.elapsedRealtime()
        val d = core.tick(now)
        if (d.cancelPending || (d.state == State.UNAVAILABLE && lastState != d.state)) {
            if (d.state == State.UNAVAILABLE) forgetCamera(now)
            lastState = d.state
            sink(d)
            onObservation?.invoke(d, null, -1L, -1L)
        }
    }
    @Synchronized fun camera(result: Vision?) {
        if (closed) return
        val now = SystemClock.elapsedRealtime()
        if (result == null) forgetCamera(now)
        else if (result.timeMs > cameraBarrier && result.timeMs <= now &&
            result.timeMs >= (latest?.timeMs ?: -1L)) latest = result
    }
    @Synchronized fun sensors(packet: JSONObject, requestMs: Long, receivedMs: Long) {
        if (closed || requestMs <= lastRequest) return
        lastRequest = requestMs
        androidResponseSeq++
        val sample = SensorPacket.read(packet, units)
        val now = SystemClock.elapsedRealtime()
        if (boot != sample?.boot) {
            boot = sample?.boot
            forgetCamera(now)
        }
        val d = core.accept(sample, requestMs, receivedMs, now, latest)
        if (d.motion != Motion.STABLE) forgetCamera(now)
        lastState = d.state
        sink(d)
        onObservation?.invoke(d, sample, requestMs, receivedMs)
    }
    fun canDispatch(a: Alert) = core.canDispatch(a, SystemClock.elapsedRealtime())
    fun delivery(a: Alert, started: Boolean) = core.delivery(a, started)
    @Synchronized fun stop() {
        if (closed) return
        closed = true
        timer.cancel()
        latest = null
        val d = core.stop()
        sink(d)
        onObservation?.invoke(d, null, -1L, -1L)
    }
}
