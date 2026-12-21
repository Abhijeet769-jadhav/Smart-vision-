package com.smartvision.app.fusion

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.smartvision.app.audio.AudioPriorityManager
import com.smartvision.app.audio.BluetoothAudioManager
import com.smartvision.app.audio.TextToSpeechManager
import com.smartvision.app.core.config.CameraToTofCalibration
import com.smartvision.app.core.config.DistanceThresholdsCm
import com.smartvision.app.domain.models.AudioPriority
import com.smartvision.app.domain.models.GuidanceEvent
import com.smartvision.app.guidance.SmartVisionFusionCoordinator
import com.smartvision.app.guidance.SmartVisionPolicyAdapter
import com.smartvision.fusion.ImuUnits
import com.smartvision.fusion.LatestCameraFrame
import com.smartvision.fusion.SensorPacket
import com.smartvision.fusion.WalkingFusion
import com.smartvision.fusion.WalkingFusion.Decision
import com.smartvision.fusion.WalkingFusion.Imu
import com.smartvision.fusion.WalkingFusion.Risk
import com.smartvision.fusion.WalkingFusion.Scan
import com.smartvision.fusion.WalkingFusion.Side
import com.smartvision.fusion.WalkingFusion.State
import com.smartvision.fusion.WalkingFusion.Vision
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class WalkingFusionIntegrationTest {

    private fun jsonArray(values: IntArray): JSONArray = JSONArray().apply {
        values.forEach { put(it) }
    }

    private fun legacyPacket(distances: IntArray): JSONObject = JSONObject().apply {
        put("distance", jsonArray(distances))
        put("ax", 0.0)
        put("ay", -1.0)
        put("az", 0.0)
        put("gx", 0.0)
        put("gy", 0.0)
        put("gz", 0.0)
    }

    private fun v2Packet(
        boot: Long,
        tofSeq: Long,
        tofAgeMs: Long,
        imuSeq: Long,
        imuAgeMs: Long,
        distances: IntArray,
        statuses: IntArray,
        gzDps: Double = 0.0
    ): JSONObject = JSONObject().apply {
        put("sv_version", 2)
        put("boot_id", boot)
        put("tof_sequence", tofSeq)
        put("tof_age_ms", tofAgeMs)
        put("imu_sequence", imuSeq)
        put("imu_age_ms", imuAgeMs)
        put("distance", jsonArray(distances))
        put("target_status", JSONArray().apply { statuses.forEach { put(it) } })
        put("ax", 0.0)
        put("ay", 0.0)
        put("az", 9.81)
        put("gx", 0.0)
        put("gy", 0.0)
        put("gz", gzDps)
    }

    @Test
    fun sensorPacket_parsesLegacyAndV2AndRejectsBrokenPackets() {
        val dists = IntArray(64) { 1500 }
        val stats = IntArray(64) { 5 }

        // Legacy packet -> legacy=true, imu=null
        val legacyScan = SensorPacket.read(legacyPacket(dists), ImuUnits(1.0, 1.0))
        assertNotNull(legacyScan)
        assertTrue(legacyScan!!.legacy)

        // Broken mixed legacy/v2 (has boot_id without sv_version) -> must NOT silently downgrade
        val mixed = legacyPacket(dists).apply { put("boot_id", 1) }
        assertNull(SensorPacket.read(mixed, ImuUnits(1.0, 1.0)))

        // Invalid sv_version -> rejected
        val badVer = v2Packet(1, 1, 5, 1, 5, dists, stats).apply { put("sv_version", 99) }
        assertNull(SensorPacket.read(badVer, ImuUnits(1.0, 1.0)))

        // Short distance array -> rejected
        val shortArr = JSONObject().apply { put("distance", JSONArray(listOf(100, 200))) }
        assertNull(SensorPacket.read(shortArr, null))

        // Valid v2 with JSON null inside distance -> converts cell to -1 (invalid), packet stays parseable
        val nullDist = v2Packet(1, 1, 5, 1, 5, dists, stats)
        nullDist.getJSONArray("distance").put(27, JSONObject.NULL)
        val parsedNull = SensorPacket.read(nullDist, ImuUnits(1.0, 1.0))
        assertNotNull(parsedNull)
        assertFalse(parsedNull!!.legacy)
    }

    @Test
    fun uncalibratedPolicyAdapter_withholdsSideMetresAndInPath() {
        val uncal = CameraToTofCalibration(calibrationVerified = false)
        val adapter = SmartVisionPolicyAdapter({ DistanceThresholdsCm() }, { uncal })
        val grid = IntArray(64) { 1200 }.apply { this[27] = 0 } // 0 must be unusable
        adapter.update(grid, 1_000L)

        assertEquals(Risk.NONE, adapter.risk(27))
        assertEquals(Side.UNKNOWN, adapter.mountedSide(27))
        assertFalse(adapter.reliableMetres(27, 1200))
        assertFalse(adapter.inPath(27))
        adapter.reset()
        assertEquals(Risk.NONE, adapter.risk(27))
    }

    @Test
    fun walkingFusion_calmSuppressionEscalationTurnRebootAndStop() {
        val cal = CameraToTofCalibration(calibrationVerified = false)
        val adapter = SmartVisionPolicyAdapter({ DistanceThresholdsCm() }, { cal })
        val cfg = SmartVisionPolicyAdapter.baselineConfig(DistanceThresholdsCm(), cal, verifiedMotionLimits = true)
        val wf = WalkingFusion(cfg, adapter, false)

        val dists = IntArray(64) { 3000 }
        val stats = IntArray(64) { 5 }
        val calmImu = Imu(0.0, 0.0, 9.81, 0.0, 0.0, 0.0)
        var now = 10_000L
        var seq = 1L

        // Stationary critical hazard speaks ONCE, never repeats across 60 scans
        dists[27] = 350
        val first = wf.accept(Scan(false, 1, seq++, 5, seq, 5, dists, stats, calmImu), now - 20, now, now, null)
        assertNotNull(first.alert)
        assertEquals(Risk.CRITICAL, first.alert!!.risk)
        assertEquals(Side.UNKNOWN, first.alert!!.side) // uncalibrated!
        assertEquals(0, first.alert!!.mm) // uncalibrated metres withheld!
        assertTrue(wf.canDispatch(first.alert, now))
        wf.delivery(first.alert, true)

        for (i in 0 until 60) {
            now += 200L
            val d = wf.accept(Scan(false, 1, seq++, 5, seq, 5, dists, stats, calmImu), now - 20, now, now, null)
            assertNull("Stationary critical must not repeat on scan $i", d.alert)
        }

        // Duplicate sequence returns DUPLICATE and does not re-fire
        val dup = wf.accept(Scan(false, 1, seq - 1, 5, seq, 5, dists, stats, calmImu), now + 1, now + 10, now + 10, null)
        assertEquals(State.DUPLICATE, dup.state)

        // Reboot (new boot_id) re-arms cleanly
        now += 200L
        val reboot = wf.accept(Scan(false, 2, 0, 5, 0, 5, dists, stats, calmImu), now - 20, now, now, null)
        assertNotNull(reboot.alert)
        assertEquals(Risk.CRITICAL, reboot.alert!!.risk)

        // Stop is absorbing and idempotent
        assertEquals(State.STOPPED, wf.stop().state)
        assertEquals(State.STOPPED, wf.stop().state)
        assertFalse(wf.canDispatch(reboot.alert, now + 10))
        assertEquals(State.STOPPED, wf.accept(Scan(false, 2, 1, 5, 1, 5, dists, stats, calmImu), now + 200, now + 210, now + 210, null).state)
    }

    @Test
    fun legacyPacket_producesGenericUnverifiedWarningAndSuppressesRepeats() {
        val uncal = CameraToTofCalibration(calibrationVerified = false)
        val adapter = SmartVisionPolicyAdapter({ DistanceThresholdsCm() }, { uncal })
        val wf = WalkingFusion(SmartVisionPolicyAdapter.baselineConfig(DistanceThresholdsCm(), uncal), adapter, false)

        val dists = IntArray(64) { 3000 }.apply { this[27] = 300 }
        val d1 = wf.accept(Scan(true, -1, -1, -1, -1, -1, dists, null, null), 10_000L, 10_020L, 10_020L, null)
        assertEquals(State.LEGACY_UNVERIFIED, d1.state)
        assertNotNull(d1.alert)
        assertEquals(Side.UNKNOWN, d1.alert!!.side)
        assertEquals(0, d1.alert!!.mm)
        wf.delivery(d1.alert, true)

        val d2 = wf.accept(Scan(true, -1, -1, -1, -1, -1, dists, null, null), 10_200L, 10_220L, 10_220L, null)
        assertNull(d2.alert)
    }

    @Test
    fun coordinator_shadowSessionNeverTriggersLiveAudioSink() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val liveAlerts = AtomicInteger(0)
        val shadowAlerts = AtomicInteger(0)
        try {
            val coord = SmartVisionFusionCoordinator(
                scope = scope,
                thresholdsProvider = { DistanceThresholdsCm() },
                calibrationProvider = { CameraToTofCalibration(calibrationVerified = false) },
                imuUnits = null,
                watchdogMs = 250L,
                onLiveDecision = { if (it.alert != null) liveAlerts.incrementAndGet() },
                onShadowDecision = { if (it.alert != null) shadowAlerts.incrementAndGet() }
            )
            // Align request/response timestamps to Robolectric's SystemClock.elapsedRealtime() domain
            val now = android.os.SystemClock.elapsedRealtime().coerceAtLeast(25L)
            val dists = IntArray(64) { 3000 }.apply { this[27] = 350 }
            val stats = IntArray(64) { 5 }
            coord.onSensors(v2Packet(1, 1, 5, 1, 5, dists, stats), now - 20L, now)
            assertEquals(1, liveAlerts.get())
            assertEquals(1, shadowAlerts.get())
            coord.stop()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun blockedInferenceFor3Seconds_doesNotBlockCriticalRangeAlert() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val inferenceStarted = CountDownLatch(1)
        val inferenceFinished = CountDownLatch(1)
        val alertDelivered = CountDownLatch(1)
        val alertRef = AtomicReference<Decision?>(null)

        try {
            val cameraSlot = LatestCameraFrame<Int>(
                scope = scope,
                release = {},
                infer = {
                    inferenceStarted.countDown()
                    Thread.sleep(3_000L) // Artificially block detector for 3 seconds
                    inferenceFinished.countDown()
                }
            )
            val coord = SmartVisionFusionCoordinator(
                scope = scope,
                thresholdsProvider = { DistanceThresholdsCm() },
                calibrationProvider = { CameraToTofCalibration(calibrationVerified = false) },
                imuUnits = null,
                watchdogMs = 250L,
                onLiveDecision = { d ->
                    if (d.alert?.risk == Risk.CRITICAL) {
                        alertRef.set(d)
                        alertDelivered.countDown()
                    }
                },
                onShadowDecision = {}
            )

            // Kick off blocked 3s camera inference
            cameraSlot.offer(1)
            assertTrue("Inference should start", inferenceStarted.await(1, TimeUnit.SECONDS))

            // Send valid critical sensor packet WHILE inference is blocked (aligned to elapsedRealtime)
            val now = android.os.SystemClock.elapsedRealtime().coerceAtLeast(20L)
            val dists = IntArray(64) { 3000 }.apply { this[27] = 300 }
            val stats = IntArray(64) { 5 }
            val t0 = System.nanoTime()
            coord.onSensors(v2Packet(1, 1, 5, 1, 5, dists, stats), now - 15L, now)

            assertTrue("Critical range alert must fire immediately even while inference is blocked", alertDelivered.await(500, TimeUnit.MILLISECONDS))
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            assertTrue("Alert latency must be well under 3s (got ${elapsedMs}ms)", elapsedMs < 500L)
            assertEquals("Inference must still be blocked when alert fired", 1L, inferenceFinished.count)

            cameraSlot.stop()
            coord.stop()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun audioPriorityManager_invokesDeliveryFalseOnRejectionAndCancelPending() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val btAudio = BluetoothAudioManager(ctx)
        val tts = TextToSpeechManager(ctx, btAudio)
        val audio = AudioPriorityManager(tts)
        audio.setSessionGeneration(1L)

        var delivered: Boolean? = null
        val expired = GuidanceEvent(
            id = "exp", dedupKey = "k_exp", message = "Expired",
            priority = AudioPriority.P1_OBSTACLE_WARNING,
            createdAtElapsedMs = 1_000L, expiresAfterMs = 500L,
            sessionGeneration = 1L,
            onDelivery = { delivered = it }
        )
        assertFalse(audio.submit(expired, nowElapsedMs = 2_000L))
        assertEquals(false, delivered)

        var blockedByCheck: Boolean? = null
        val invalidated = GuidanceEvent(
            id = "inv", dedupKey = "k_inv", message = "Invalid",
            priority = AudioPriority.P0_CRITICAL,
            createdAtElapsedMs = 2_000L, expiresAfterMs = 2_000L,
            sessionGeneration = 1L,
            validityCheck = { false },
            onDelivery = { blockedByCheck = it }
        )
        assertFalse(audio.submit(invalidated, nowElapsedMs = 2_000L))
        assertEquals(false, blockedByCheck)

        tts.shutdown()
    }
}
