package com.smartvision.app.fusion

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.smartvision.app.connectivity.WifiSensorProvider
import com.smartvision.app.core.config.CameraToTofCalibration
import com.smartvision.app.core.config.DistanceThresholdsCm
import com.smartvision.app.core.config.TofZoneMappingConfig
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.guidance.ContextReviewCoordinator
import com.smartvision.app.guidance.SmartVisionFusionCoordinator
import com.smartvision.app.hardwarelab.CalibrationAssistant
import com.smartvision.app.hardwarelab.CalibrationAssistantState
import com.smartvision.fusion.ContextReview
import com.smartvision.fusion.ContextReview.Action
import com.smartvision.fusion.ContextReview.Frame
import com.smartvision.fusion.ContextReview.Path
import com.smartvision.fusion.ContextReview.Track
import com.smartvision.fusion.ContextReview.Trend
import com.smartvision.fusion.ImuUnits
import com.smartvision.fusion.LatestCameraFrame
import com.smartvision.fusion.SensorPacket
import com.smartvision.fusion.WalkingFusion
import com.smartvision.fusion.WalkingFusion.Config as WfConfig
import com.smartvision.fusion.WalkingFusion.Imu
import com.smartvision.fusion.WalkingFusion.Motion
import com.smartvision.fusion.WalkingFusion.Policy
import com.smartvision.fusion.WalkingFusion.Risk
import com.smartvision.fusion.WalkingFusion.Scan
import com.smartvision.fusion.WalkingFusion.Side
import com.smartvision.fusion.WalkingFusion.State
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

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class LegacyFirmwareIntegrationTest {

    private fun legacyJson(distances: IntArray, ax: Double = 0.0, ay: Double = -1.0, az: Double = 0.0): JSONObject =
        JSONObject().apply {
            put("distance", JSONArray().apply { distances.forEach { put(it) } })
            put("ax", ax)
            put("ay", ay)
            put("az", az)
            put("gx", 0.0)
            put("gy", 0.0)
            put("gz", 0.0)
        }

    private fun legacyFusion(): WalkingFusion {
        val cfg = WfConfig(2_000L, 500L, 400L, 150L, 2, 100, 600, 1_500, 4_000, 1.5, 90.0)
        val policy = object : Policy {
            private val grid = IntArray(WalkingFusion.ZONES)
            override fun validLegacy(zone: Int, mm: Int): Boolean = mm in 100..4_000
            override fun update(filteredInputMm: IntArray, earliestReadMs: Long) {
                System.arraycopy(filteredInputMm, 0, grid, 0, WalkingFusion.ZONES)
            }
            override fun risk(zone: Int): Risk = when {
                grid[zone] !in 100..4_000 -> Risk.NONE
                grid[zone] < 600 -> Risk.CRITICAL
                grid[zone] < 1_500 -> Risk.WARNING
                grid[zone] < 2_500 -> Risk.AWARENESS
                else -> Risk.NONE
            }
            override fun reliableMetres(zone: Int, mm: Int): Boolean = false
            override fun mountedSide(zone: Int): Side = when (zone % 8) {
                in 0..2 -> Side.LEFT
                in 3..4 -> Side.CENTRE
                else -> Side.RIGHT
            }
            override fun inPath(zone: Int): Boolean = (zone % 8) in 3..4
            override fun reset() { grid.fill(0) }
        }
        return WalkingFusion(cfg, policy, false)
    }

    @Test
    fun sensorPacket_legacyImuParsedOnlyWhenVerifiedUnitsProvided() {
        val dists = IntArray(64) { 1_500 }
        val raw = legacyJson(dists, ax = 0.0, ay = -1.0, az = 0.0)

        val unverified = SensorPacket.read(raw, units = null)
        assertNotNull(unverified)
        assertTrue(unverified!!.legacy)
        assertNull("Unverified units must keep imu=null", unverified.imu)

        val verified = SensorPacket.read(raw, units = ImuUnits(9.80665, 1.0))
        assertNotNull(verified)
        assertTrue(verified!!.legacy)
        assertNotNull("Verified units must parse legacy IMU", verified.imu)
        assertEquals(9.80665, verified.imu!!.acceleration, 0.05)
    }

    @Test
    fun walkingFusion_legacyWithVerifiedImuClassifiesMotionAndNeverFabricatesStatus5Precision() {
        val wf = legacyFusion()
        val dists = IntArray(64) { 3_000 }.apply { this[27] = 900 }
        val s = Scan(true, -1, -1, -1, -1, -1, dists, null, Imu(0.0, -9.80665, 0.0, 0.0, 0.0, 0.0))

        val d = wf.accept(s, 1_000L, 1_020L, 1_020L, null)
        assertEquals(State.LEGACY_UNVERIFIED, d.state)
        assertEquals(Motion.STABLE, d.motion)
        assertNotNull(d.alert)
        assertEquals(0, d.alert!!.mm) // No fabricated status-5 metric precision on legacy packets
        assertEquals(Side.CENTRE, d.alert!!.side)

        // Rapid turn invalidates motion
        val turn = Scan(true, -1, -1, -1, -1, -1, dists, null, Imu(0.0, -9.80665, 0.0, 0.0, 0.0, 150.0))
        val dTurn = wf.accept(turn, 1_200L, 1_220L, 1_220L, null)
        assertEquals(Motion.MOVING, dTurn.motion)
    }

    @Test
    fun identicalStationaryLegacyPayloads_neverMarkedFrozenOrStale() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val provider = WifiSensorProvider(ctx)
        val payload = legacyJson(IntArray(64) { 1_800 }).toString()

        var t = 10_000L
        for (i in 0 until 50) {
            provider.parseSensorJson(payload, t)
            t += 100L
        }
        assertEquals(ConnectionState.LIVE, provider.connectionState.value)
        assertEquals("ANDROID_RECEIVE_ONLY", provider.timestampSource)
        assertTrue("Expected informational identicalPayloadCount >= 40", provider.identicalPayloadCount >= 40)
        assertTrue("Health must remain HEALTHY on stationary legacy feed", provider.sensorHealthSummary.startsWith("HEALTHY"))
    }

    @Test
    fun sensorHealth_flagsNetworkErrorsResponseAgeInvalidTofAndGravityError() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val provider = WifiSensorProvider(ctx)

        assertTrue(provider.evaluateHealthSummary(4, 100L, 64, true, 0.1f, true).startsWith("ERROR"))
        assertTrue(provider.evaluateHealthSummary(0, 2_500L, 64, true, 0.1f, true).startsWith("DEGRADED_LINK"))
        assertTrue(provider.evaluateHealthSummary(0, 50L, 0, false, null, false).startsWith("SENSORS_INVALID"))
        assertTrue(provider.evaluateHealthSummary(0, 50L, 64, true, 5.0f, false).contains("imu_gravity_err"))
        assertTrue(provider.evaluateHealthSummary(0, 50L, 64, true, 0.1f, true).startsWith("HEALTHY"))
    }

    @Test
    fun contextReview_observeLegacyReportsLowConfidenceAndVetoesQuietSide() {
        val limits = ContextReviewCoordinator.syntheticTestLimits()

        // 1. Approaching legacy observation -> WOULD_FLAG_APPROACH with LEGACY_LOW_CONFIDENCE prefix
        run {
            val wf = legacyFusion()
            val cr = ContextReview(limits)
            var rev = cr.observeLegacy(null, null, 0, 0, 0, null)
            for (i in 0 until 4) {
                val t = 1_000L + i * 200L
                val fwd = 2_400 - i * 200
                val dists = IntArray(64) { 3_500 }.apply { this[27] = fwd }
                val s = Scan(true, -1, -1, -1, -1, -1, dists, null, Imu(0.0, -9.80665, 0.0, 0.0, 0.0, 0.0))
                val d = wf.accept(s, t, t + 10, t + 10, null)
                val tr = Track(1, 27, fwd, -150, 150, true, false)
                rev = cr.observeLegacy(d, s, t, t + 10, t + 15, Frame(-1, (i + 1).toLong(), t + 5, 1, true, tr))
            }
            assertEquals(Action.WOULD_FLAG_APPROACH, rev.proposal)
            assertTrue(rev.reason.startsWith("LEGACY_LOW_CONFIDENCE:"))
            assertEquals(Trend.APPROACHING, rev.findings.first().trend)
            assertEquals(Path.IN_PATH, rev.findings.first().path)
        }

        // 2. Steady side on legacy packet -> WOULD_QUIET_SIDE MUST be vetoed without target_status
        run {
            val wf = legacyFusion()
            val cr = ContextReview(limits)
            var rev = cr.observeLegacy(null, null, 0, 0, 0, null)
            for (i in 0 until 4) {
                val t = 1_000L + i * 200L
                val dists = IntArray(64) { 3_500 }.apply { this[24] = 2_000 }
                val s = Scan(true, -1, -1, -1, -1, -1, dists, null, Imu(0.0, -9.80665, 0.0, 0.0, 0.0, 0.0))
                val d = wf.accept(s, t, t + 10, t + 10, null)
                val tr = Track(2, 24, 2_000, 900, 1_100, true, true)
                rev = cr.observeLegacy(d, s, t, t + 10, t + 15, Frame(-1, (i + 1).toLong(), t + 5, 1, true, tr))
            }
            assertEquals(Action.KEEP, rev.proposal)
            assertEquals("LEGACY_LOW_CONFIDENCE:NO_QUIET_WITHOUT_STATUS", rev.findings.first().reason)
        }
    }

    @Test
    fun legacyEmergencyWarning_firesIndependentlyDuringBlockedCameraInference() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val inferStarted = CountDownLatch(1)
        val criticalAlert = CountDownLatch(1)
        val alertCount = AtomicInteger(0)

        try {
            val cam = LatestCameraFrame<Int>(scope, release = {}, infer = {
                inferStarted.countDown()
                Thread.sleep(2_500L)
            })
            val fusionCoord = SmartVisionFusionCoordinator(
                scope = scope,
                thresholdsProvider = { DistanceThresholdsCm() },
                calibrationProvider = { CameraToTofCalibration(calibrationVerified = false) },
                imuUnits = null,
                watchdogMs = 250L,
                onLiveDecision = { d ->
                    if (d.alert?.risk == Risk.CRITICAL) {
                        alertCount.incrementAndGet()
                        criticalAlert.countDown()
                    }
                },
                onShadowDecision = {}
            )

            cam.offer(1)
            assertTrue(inferStarted.await(1, TimeUnit.SECONDS))

            val now = android.os.SystemClock.elapsedRealtime().coerceAtLeast(25L)
            val dists = IntArray(64) { 3_000 }.apply { this[27] = 350 }
            fusionCoord.onSensors(legacyJson(dists), now - 15L, now)

            assertTrue("Legacy critical warning must fire even while camera is blocked", criticalAlert.await(500, TimeUnit.MILLISECONDS))
            assertEquals(1L, fusionCoord.liveSession.androidResponseSequence())
            assertEquals(1, alertCount.get())

            cam.stop()
            fusionCoord.stop()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun calibrationAssistant_enforcesRealGravityAndTargetResidualEvidence() {
        // Reject missing / invalid / non-1g gravity readings
        assertFalse(CalibrationAssistant.evaluateGravity(null, null, null).accepted)
        assertFalse(CalibrationAssistant.evaluateGravity(0f, 0f, 0f).accepted)
        assertFalse(CalibrationAssistant.evaluateGravity(3.0f, 0f, 0f).accepted)

        // Accept g units (~1.0 g on -Y matching reported live ESP32-S3)
        val gRes = CalibrationAssistant.evaluateGravity(-0.024f, -1.010f, 0.015f)
        assertTrue(gRes.accepted)
        assertEquals(9.80665f, gRes.accelScaleToSi!!, 0.001f)
        assertEquals("-Y", gRes.dominantAxis)

        // Accept SI units (~9.81 m/s^2)
        val siRes = CalibrationAssistant.evaluateGravity(0f, -9.81f, 0f)
        assertTrue(siRes.accepted)
        assertEquals(1.0f, siRes.accelScaleToSi!!, 0.001f)

        // Refuse to mark calibration verified with incomplete measurements
        val baseState = CalibrationAssistantState(
            referenceDistanceMm = 1_200,
            imuUnitsVerified = true,
            detectedAccelScaleToSi = 9.80665f
        )
        assertNull(CalibrationAssistant.buildVerifiedCalibration(CameraToTofCalibration(), baseState))

        // Record actual L/C/R targets from 8x8 grid
        val mapping = TofZoneMappingConfig()
        val grid = IntArray(64) { 0 }.apply {
            this[25] = 1_180 // col 1 (LEFT)
            this[27] = 1_210 // col 3 (CENTRE)
            this[30] = 1_230 // col 6 (RIGHT)
        }
        val mL = CalibrationAssistant.recordTargetMeasurement("LEFT", 1_200, grid, mapping)!!
        val mC = CalibrationAssistant.recordTargetMeasurement("CENTRE", 1_200, grid, mapping)!!
        val mR = CalibrationAssistant.recordTargetMeasurement("RIGHT", 1_200, grid, mapping)!!
        val map = mapOf("LEFT" to mL, "CENTRE" to mC, "RIGHT" to mR)
        val residual = CalibrationAssistant.computeMeanAbsResidualMm(map)!!
        assertEquals(20f, residual, 0.01f)

        val ready = baseState.copy(measurements = map, meanAbsResidualMm = residual, horizontalOffsetFraction = 0.04f)
        val verified = CalibrationAssistant.buildVerifiedCalibration(CameraToTofCalibration(), ready)
        assertNotNull(verified)
        assertTrue(verified!!.calibrationVerified)
        assertTrue(verified.imuUnitsVerified)
        assertEquals(0.04f, verified.horizontalOffsetFraction, 0.001f)
    }
}
