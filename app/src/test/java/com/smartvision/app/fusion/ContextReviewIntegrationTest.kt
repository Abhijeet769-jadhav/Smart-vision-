package com.smartvision.app.fusion

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.smartvision.app.core.config.CameraToTofCalibration
import com.smartvision.app.core.config.DistanceThresholdsCm
import com.smartvision.app.domain.models.HardwareSelfTestReport
import com.smartvision.app.guidance.ContextReviewCoordinator
import com.smartvision.app.guidance.ContextReviewSnapshot
import com.smartvision.app.guidance.SmartVisionFusionCoordinator
import com.smartvision.app.hardwarelab.DiagnosticReportExporter
import com.smartvision.app.hardwarelab.EngineeringDiagnosticsSnapshot
import com.smartvision.app.hardwarelab.ReportExportFormat
import com.smartvision.fusion.ContextReview
import com.smartvision.fusion.ContextReview.Action
import com.smartvision.fusion.ContextReview.Frame
import com.smartvision.fusion.ContextReview.Path
import com.smartvision.fusion.ContextReview.Track
import com.smartvision.fusion.ContextReview.Trend
import com.smartvision.fusion.ImuUnits
import com.smartvision.fusion.LatestCameraFrame
import com.smartvision.fusion.WalkingFusion
import com.smartvision.fusion.WalkingFusion.Config as WfConfig
import com.smartvision.fusion.WalkingFusion.Decision
import com.smartvision.fusion.WalkingFusion.Imu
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
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class ContextReviewIntegrationTest {

    private fun testFusion(): WalkingFusion {
        val cfg = WfConfig(1_000L, 500L, 400L, 150L, 2, 100, 600, 1_500, 4_000, 1.5, 90.0)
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
            override fun reliableMetres(zone: Int, mm: Int): Boolean = true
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

    private fun v2Scan(boot: Long, seq: Long, zone: Int, mm: Int, gyroZ: Double = 0.0): Scan {
        val grid = IntArray(WalkingFusion.ZONES) { 3_500 }.apply { this[zone] = mm }
        val status = IntArray(WalkingFusion.ZONES) { 5 }
        return Scan(false, boot, seq, 5L, seq, 5L, grid, status, Imu(0.0, 0.0, 9.81, 0.0, 0.0, gyroZ))
    }

    private fun v2Json(boot: Long, seq: Long, zone: Int, mm: Int): JSONObject = JSONObject().apply {
        val grid = IntArray(WalkingFusion.ZONES) { 3_500 }.apply { this[zone] = mm }
        val status = IntArray(WalkingFusion.ZONES) { 5 }
        put("sv_version", 2)
        put("boot_id", boot)
        put("tof_sequence", seq)
        put("tof_age_ms", 5)
        put("imu_sequence", seq)
        put("imu_age_ms", 5)
        put("distance", JSONArray().apply { grid.forEach { put(it) } })
        put("target_status", JSONArray().apply { status.forEach { put(it) } })
        put("ax", 0.0); put("ay", 0.0); put("az", 9.81)
        put("gx", 0.0); put("gy", 0.0); put("gz", 0.0)
    }

    @Test
    fun contextReview_approachingRecedingCrossingQuietAndCriticalFirst() {
        val limits = ContextReviewCoordinator.syntheticTestLimits()

        // 1. Approaching in path -> WOULD_FLAG_APPROACH
        run {
            val wf = testFusion()
            val cr = ContextReview(limits)
            var rev = cr.observe(null, null, 0, 0, 0, null)
            for (i in 0 until 4) {
                val t = 1_000L + i * 200L
                val fwd = 2_400 - i * 200
                val s = v2Scan(1, i.toLong(), 27, fwd)
                val d = wf.accept(s, t, t + 10, t + 10, null)
                rev = cr.observe(d, s, t, t + 10, t + 15, Frame(1, i.toLong(), t + 5, 1, true, Track(1, 27, fwd, -150, 150, true, false)))
            }
            assertEquals(Action.WOULD_FLAG_APPROACH, rev.proposal)
            assertEquals(Trend.APPROACHING, rev.findings.first().trend)
            assertEquals(Path.IN_PATH, rev.findings.first().path)
        }

        // 2. Receding -> KEEP
        run {
            val wf = testFusion()
            val cr = ContextReview(limits)
            var rev = cr.observe(null, null, 0, 0, 0, null)
            for (i in 0 until 4) {
                val t = 1_000L + i * 200L
                val fwd = 1_500 + i * 200
                val s = v2Scan(1, i.toLong(), 27, fwd)
                val d = wf.accept(s, t, t + 10, t + 10, null)
                rev = cr.observe(d, s, t, t + 10, t + 15, Frame(1, i.toLong(), t + 5, 1, true, Track(2, 27, fwd, -150, 150, true, false)))
            }
            assertEquals(Action.KEEP, rev.proposal)
            assertEquals(Trend.RECEDING, rev.findings.first().trend)
        }

        // 3. Steady side optional awareness -> WOULD_QUIET_SIDE
        run {
            val wf = testFusion()
            val cr = ContextReview(limits)
            var rev = cr.observe(null, null, 0, 0, 0, null)
            for (i in 0 until 4) {
                val t = 1_000L + i * 200L
                val s = v2Scan(1, i.toLong(), 24, 2_000)
                val d = wf.accept(s, t, t + 10, t + 10, null)
                rev = cr.observe(d, s, t, t + 10, t + 15, Frame(1, i.toLong(), t + 5, 1, true, Track(3, 24, 2_000, 900, 1_100, true, true)))
            }
            assertEquals(Action.WOULD_QUIET_SIDE, rev.proposal)
            assertEquals(Path.OUTSIDE, rev.findings.first().path)
        }

        // 4. Crossing obstacle entering path -> WOULD_FLAG_CROSSING
        run {
            val wf = testFusion()
            val cr = ContextReview(limits)
            var rev = cr.observe(null, null, 0, 0, 0, null)
            for (i in 0 until 4) {
                val t = 1_000L + i * 200L
                val left = 1_100 - i * 160
                val s = v2Scan(1, i.toLong(), 30, 1_600)
                val d = wf.accept(s, t, t + 10, t + 10, null)
                rev = cr.observe(d, s, t, t + 10, t + 15, Frame(1, i.toLong(), t + 5, 1, true, Track(4, 30, 1_600, left, left + 180, true, false)))
            }
            assertEquals(Action.WOULD_FLAG_CROSSING, rev.proposal)
            assertEquals(Path.ENTERING, rev.findings.first().path)
        }

        // 5. Simultaneous critical overrides side advisory -> CRITICAL_FIRST
        run {
            val wf = testFusion()
            val cr = ContextReview(limits)
            val s = v2Scan(1, 0, 27, 450)
            val d = wf.accept(s, 1_000, 1_010, 1_010, null)
            val side = Track(5, 24, 2_000, 900, 1_100, true, true)
            val rev = cr.observe(d, s, 1_000, 1_010, 1_015, Frame(1, 0, 1_005, 1, true, side))
            assertEquals(Action.CRITICAL_FIRST, rev.proposal)
            assertEquals("EXISTING_CRITICAL", rev.reason)
        }
    }

    @Test
    fun uncalibratedLiveCoordinator_reportsCalibrationRequiredAndZeroAudio() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val coord = ContextReviewCoordinator(parentScope = scope, limitsProvider = { null })
            coord.startSession(1L)
            val snapInit = coord.snapshot.value
            assertEquals(ContextReviewSnapshot.STATUS_CALIBRATION_REQUIRED, snapInit.status)
            assertFalse(snapInit.calibrationVerified)
            assertTrue(snapInit.missingFields.contains("sv_version: 2"))
            assertTrue(snapInit.missingFields.contains("target_status[64]"))
            assertTrue(snapInit.missingFields.contains("travel_frame_axis"))

            val wf = testFusion()
            val s = v2Scan(1, 1, 27, 1_200)
            val d = wf.accept(s, 1_000, 1_010, 1_010, null)
            coord.enqueue(1L, d, s, 1_000, 1_010, liveAudioEventId = "sv_1_99")
            coord.drainNowForTest()

            val snap = coord.snapshot.value
            assertEquals(ContextReviewSnapshot.STATUS_CALIBRATION_REQUIRED, snap.status)
            assertEquals("KEEP", snap.proposal)
            assertEquals("CALIBRATION_REQUIRED", snap.reason)
            assertEquals("sv_1_99", snap.liveAudioEventId)
            assertNull(snap.closingMmPerSecond)

            coord.stop()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun queueOverflow_dropsOldWorkAndResetsReviewerHistory() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val clock = AtomicLong(1_000L)
        val wf = testFusion()
        val limits = ContextReviewCoordinator.syntheticTestLimits()
        val firstFrameEntered = CountDownLatch(1)
        val releaseFirstFrame = CountDownLatch(1)
        val blockOnce = AtomicInteger(0)

        try {
            val frameRef = AtomicReference<Frame?>()
            val coord = ContextReviewCoordinator(
                parentScope = scope,
                limitsProvider = { limits },
                frameProvider = { _, _, _, _ ->
                    if (blockOnce.getAndIncrement() == 0) {
                        firstFrameEntered.countDown()
                        releaseFirstFrame.await(2, TimeUnit.SECONDS)
                    }
                    frameRef.get()
                },
                clockMs = { clock.get() },
                maxQueueDepth = 2
            )
            coord.startSession(1L)
            for (i in 0 until 6) {
                val t = 1_000L + i * 200L
                clock.set(t + 15)
                val s = v2Scan(1, i.toLong(), 27, 2_400 - i * 200)
                val d = wf.accept(s, t, t + 10, t + 10, null)
                frameRef.set(Frame(1, i.toLong(), t + 5, 1, true, Track(1, 27, 2_400 - i * 200, -150, 150, true, false)))
                coord.enqueue(1L, d, s, t, t + 10)
                if (i == 0) {
                    assertTrue("Consumer should enter first frame", firstFrameEntered.await(1, TimeUnit.SECONDS))
                }
            }
            // Queue capacity is 2; pushing 5 more items while consumer is blocked guarantees overflow
            releaseFirstFrame.countDown()
            coord.drainNowForTest()
            // Wait briefly for consumer coroutine to finish any last in-flight item
            val deadline = System.currentTimeMillis() + 1_000L
            while (coord.snapshot.value.queueDrops < 1L && System.currentTimeMillis() < deadline) {
                Thread.sleep(10L)
            }
            val snap = coord.snapshot.value
            assertTrue("Expected queueDrops >= 1 on overflow (got ${snap.queueDrops})", snap.queueDrops >= 1L)
            // Because reset() was forced after overflow, history cannot have >= 3 samples immediately
            if (snap.samples != null) {
                assertTrue("Expected reset history (< 3 samples), got ${snap.samples}", snap.samples!! < 3)
            }
            coord.stop()
        } finally {
            releaseFirstFrame.countDown()
            scope.cancel()
        }
    }

    @Test
    fun malformedLegacyUnpairedExpiryAndStop_neverReviveStoppedReviewer() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val clock = AtomicLong(1_000L)
        val wf = testFusion()
        val limits = ContextReviewCoordinator.syntheticTestLimits()

        try {
            val coord = ContextReviewCoordinator(
                parentScope = scope,
                limitsProvider = { limits },
                frameProvider = { _, _, _, _ -> null },
                clockMs = { clock.get() }
            )
            coord.startSession(7L)

            // Malformed/null scan -> NO_VERIFIED_RANGE
            val badD = wf.accept(null, 1_000, 1_010, 1_010, null)
            coord.enqueue(7L, badD, null, 1_000, 1_010)
            coord.drainNowForTest()
            assertEquals("NO_VERIFIED_RANGE", coord.snapshot.value.reason)

            // Legacy packet -> routed through observeLegacy with explicit low-confidence uncertainty
            val wfLegacy = testFusion()
            val legacyScan = Scan(true, -1, -1, -1, -1, -1, IntArray(64) { 1_200 }, null, null)
            val legacyD = wfLegacy.accept(legacyScan, 1_200, 1_210, 1_210, null)
            coord.enqueue(7L, legacyD, legacyScan, 1_200, 1_210)
            coord.drainNowForTest()
            assertEquals("LEGACY_LOW_CONFIDENCE:MOTION_OR_PATH_UNCERTAIN", coord.snapshot.value.reason)
            assertEquals("ANDROID_RECEIVE_ONLY", coord.snapshot.value.timestampSource)
            assertEquals("LOW_LEGACY_ANDROID_TIMED", coord.snapshot.value.confidenceLevel)

            // Unpaired valid v2 scan (null frame) -> MOTION_OR_PATH_UNCERTAIN
            val s = v2Scan(1, 2, 27, 1_400)
            val d = wf.accept(s, 1_400, 1_410, 1_410, null)
            clock.set(1_415)
            coord.enqueue(7L, d, s, 1_400, 1_410)
            coord.drainNowForTest()
            assertEquals("MOTION_OR_PATH_UNCERTAIN", coord.snapshot.value.reason)

            // Camera disconnect invalidates history
            coord.invalidateHistory("CAMERA_DISCONNECTED")
            assertEquals("CAMERA_DISCONNECTED", coord.snapshot.value.reason)

            // Stop permanently retires session 7; stale callback for gen 7 is ignored
            coord.stop()
            assertEquals(ContextReviewSnapshot.STATUS_STOPPED, coord.snapshot.value.status)
            coord.enqueue(7L, d, s, 1_600, 1_610)
            coord.drainNowForTest()
            assertEquals(ContextReviewSnapshot.STATUS_STOPPED, coord.snapshot.value.status)
            assertEquals("STOPPED", coord.snapshot.value.reason)

            // Fresh session 8 starts cleanly
            coord.startSession(8L)
            assertEquals(ContextReviewSnapshot.STATUS_ACTIVE_SHADOW, coord.snapshot.value.status)
            coord.stop()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun nanClosingSpeed_serializesStrictlyAsJsonNull() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val exporter = DiagnosticReportExporter(ctx)
        val snap = ContextReviewSnapshot(
            status = ContextReviewSnapshot.STATUS_ACTIVE_SHADOW,
            calibrationVerified = true,
            missingFields = emptyList(),
            proposal = Action.KEEP.name,
            reason = "COLLECTING_HISTORY",
            closingMmPerSecond = ContextReviewCoordinator.finiteOrNull(Double.NaN)
        )
        assertNull(snap.closingMmPerSecond)
        assertEquals("UNKNOWN", snap.closingSpeedDisplay())

        val diag = EngineeringDiagnosticsSnapshot(
            capturedAtElapsedMs = 1_000L,
            selectedNetworkInfo = "test",
            sensorHttpLatencyMs = 10L,
            sensorFreshnessMs = 5L,
            consecutiveSensorErrors = 0,
            totalWifiRecoveries = 0,
            cameraFrameAgeMs = null,
            cameraDecodeLatencyMs = 0L,
            cameraRetryCount = 0,
            rawTofDistancesMm = null,
            rawTofValidity = null,
            rawTofReceivedElapsedMs = 0L,
            contextReview = snap
        )
        val report = HardwareSelfTestReport(
            generatedAtIso = "2026-12-21T10:00:00Z",
            testModeLabel = "TEST",
            results = emptyList(),
            packetRateHz = 5f,
            cameraFps = 0f,
            cameraResolution = "0x0",
            knownLimitations = emptyList(),
            engineeringDiagnostics = diag
        )
        val jsonText = exporter.formatReport(report, ReportExportFormat.JSON)
        assertFalse("JSON export must never contain NaN", jsonText.contains("NaN"))
        val parsed = JSONObject(jsonText)
        val crObj = parsed.getJSONObject("engineering_diagnostics").getJSONObject("context_review")
        assertTrue("closing_mm_per_second must be JSON null", crObj.isNull("closing_mm_per_second"))

        // Also verify exporter guards directly even if a caller passes raw Double.NaN
        val rawNanReport = report.copy(
            engineeringDiagnostics = diag.copy(contextReview = snap.copy(closingMmPerSecond = Double.NaN))
        )
        val rawNanJson = exporter.formatReport(rawNanReport, ReportExportFormat.JSON)
        assertFalse("JSON export must guard raw Double.NaN", rawNanJson.contains("NaN"))
        assertTrue(
            "raw Double.NaN must serialize as JSON null",
            JSONObject(rawNanJson).getJSONObject("engineering_diagnostics").getJSONObject("context_review")
                .isNull("closing_mm_per_second")
        )
    }

    @Test
    fun blockedDetector_doesNotBlockLiveAlertOrContextObservation() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val inferStarted = CountDownLatch(1)
        val liveCritical = CountDownLatch(1)
        val contextObserved = CountDownLatch(1)
        val liveCount = AtomicInteger(0)

        try {
            val cam = LatestCameraFrame<Int>(
                scope = scope,
                release = {},
                infer = {
                    inferStarted.countDown()
                    Thread.sleep(2_500L)
                }
            )
            val ctxCoord = ContextReviewCoordinator(
                parentScope = scope,
                limitsProvider = { null },
                onEntryRecorded = { contextObserved.countDown() }
            )
            ctxCoord.startSession(1L)
            val fusionCoord = SmartVisionFusionCoordinator(
                scope = scope,
                thresholdsProvider = { DistanceThresholdsCm() },
                calibrationProvider = { CameraToTofCalibration(calibrationVerified = false) },
                imuUnits = null as ImuUnits?,
                watchdogMs = 250L,
                onLiveDecision = { d ->
                    if (d.alert?.risk == Risk.CRITICAL) {
                        liveCount.incrementAndGet()
                        liveCritical.countDown()
                    }
                },
                onShadowDecision = {},
                onLiveObservation = { d, scan, reqMs, respMs ->
                    ctxCoord.enqueue(1L, d, scan, reqMs, respMs, "ev_1")
                }
            )

            cam.offer(1)
            assertTrue(inferStarted.await(1, TimeUnit.SECONDS))

            val now = android.os.SystemClock.elapsedRealtime().coerceAtLeast(25L)
            fusionCoord.onSensors(v2Json(1, 1, 27, 300), now - 15L, now)

            assertTrue("Live critical alert must not block on detector", liveCritical.await(500, TimeUnit.MILLISECONDS))
            assertTrue("Context observation must run downstream without blocking", contextObserved.await(1, TimeUnit.SECONDS))
            assertEquals("Silent mode must add zero extra live alerts", 1, liveCount.get())

            cam.stop()
            fusionCoord.stop()
            ctxCoord.stop()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun syntheticFixtureReplay_executesAllScenariosWithoutAudio() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val coord = ContextReviewCoordinator(parentScope = scope, limitsProvider = { null })
            val snap = coord.runSyntheticFixtureReplay()
            assertNotNull(snap.syntheticCheckSummary)
            assertTrue(snap.syntheticCheckSummary!!.contains("SYNTHETIC FIXTURE"))
            assertTrue(snap.syntheticCheckSummary!!.contains("approach=WOULD_FLAG_APPROACH"))
            assertTrue(snap.syntheticCheckSummary!!.contains("recede=KEEP"))
            assertTrue(snap.syntheticCheckSummary!!.contains("steady_side=WOULD_QUIET_SIDE"))
            assertTrue(snap.syntheticCheckSummary!!.contains("crossing=WOULD_FLAG_CROSSING"))
            assertTrue(snap.syntheticCheckSummary!!.contains("critical_first=CRITICAL_FIRST"))
            assertTrue(snap.syntheticCheckSummary!!.contains("legacy_approach=WOULD_FLAG_APPROACH"))
            assertEquals(6, snap.syntheticCheckEntries.size)
            assertTrue(snap.syntheticCheckEntries.all { it.isSyntheticReplay && it.liveAudioEventId == null })
        } finally {
            scope.cancel()
        }
    }
}
