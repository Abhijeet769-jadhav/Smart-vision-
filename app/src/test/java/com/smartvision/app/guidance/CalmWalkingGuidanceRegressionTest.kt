package com.smartvision.app.guidance

import android.content.Context
import android.graphics.RectF
import androidx.test.core.app.ApplicationProvider
import com.smartvision.app.ai.ObstacleAnalyzer
import com.smartvision.app.audio.AudioPriorityManager
import com.smartvision.app.audio.BluetoothAudioManager
import com.smartvision.app.audio.TextToSpeechManager
import com.smartvision.app.connectivity.ImuFilter
import com.smartvision.app.connectivity.TofProcessor
import com.smartvision.app.core.config.CameraToTofCalibration
import com.smartvision.app.core.config.DistanceThresholdsCm
import com.smartvision.app.core.config.WarningVerbosity
import com.smartvision.app.domain.models.AcquisitionFreshness
import com.smartvision.app.domain.models.AudioPriority
import com.smartvision.app.domain.models.DataProvenance
import com.smartvision.app.domain.models.DetectionResult
import com.smartvision.app.domain.models.GuidanceEvent
import com.smartvision.app.domain.models.ImuSample
import com.smartvision.app.domain.models.MotionState
import com.smartvision.app.domain.models.ObstacleHazard
import com.smartvision.app.domain.models.ObstacleRiskLevel
import com.smartvision.app.domain.models.RelativeDirection
import com.smartvision.app.domain.models.TofFrame
import com.smartvision.app.domain.models.TofRegionSummary
import com.smartvision.app.hardwarelab.LocalJsonlReplaySource
import com.smartvision.app.hardwarelab.LocalJsonlSessionRecorder
import com.smartvision.app.hardwarelab.SyncFrameRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class CalmWalkingGuidanceRegressionTest {

    private fun makeTofSummary(
        leftMm: Int? = null,
        centreMm: Int? = null,
        rightMm: Int? = null,
        centreSpeed: Float = 0f,
        leftSpeed: Float = 0f,
        ts: Long = 1_000L,
        isFresh: Boolean = true,
        hasStatus: Boolean = true
    ): TofRegionSummary {
        val vals = listOfNotNull(leftMm, centreMm, rightMm)
        return TofRegionSummary(
            minDistanceMm = vals.minOrNull(),
            maxDistanceMm = vals.maxOrNull(),
            averageDistanceMm = if (vals.isNotEmpty()) vals.average().toInt() else null,
            leftMinMm = leftMm,
            centreMinMm = centreMm,
            rightMinMm = rightMm,
            validZoneCount = if (vals.isNotEmpty()) 20 else 0,
            isFresh = isFresh,
            provenance = DataProvenance.REAL_HARDWARE,
            leftClosingSpeedMps = leftSpeed,
            centreClosingSpeedMps = centreSpeed,
            maxClosingSpeedMps = maxOf(leftSpeed, centreSpeed),
            timestampElapsedMs = ts,
            hasPerZoneStatus = hasStatus
        )
    }

    @Test
    fun scenario1_twoQuietMinutesWithStationaryLeftChairProducesZeroRoutineSpeech() {
        val analyzer = ObstacleAnalyzer()
        val sm = HazardStateMachine()
        val chairDet = DetectionResult(
            id = 1, label = "chair", confidence = 0.8f,
            boundingBoxNormalized = RectF(0.05f, 0.25f, 0.30f, 0.80f),
            direction = RelativeDirection.LEFT, trackId = 1, timestampElapsedMs = 0L
        )
        var spoken = 0
        for (sec in 0..120 step 2) {
            val t = sec * 1_000L
            val tof = makeTofSummary(leftMm = 1400, centreMm = 2600, rightMm = 2800, ts = t)
            val (_, hazard) = analyzer.associateAndAnalyze(
                detections = listOf(chairDet.copy(trackId = sec % 3 + 1, timestampElapsedMs = t)),
                tofSummary = tof,
                imuSample = null,
                thresholdsCm = DistanceThresholdsCm(),
                cameraProvenance = DataProvenance.REAL_HARDWARE,
                verbosity = WarningVerbosity.CONCISE,
                frameTimestampElapsedMs = t,
                nowElapsedMs = t
            )
            val outcome = sm.evaluate(hazard, t, tofIsFresh = true)
            if (outcome?.shouldSpeak == true) spoken++
        }
        assertEquals(0, spoken)
    }

    @Test
    fun scenario2_persistingNonCriticalHazardWithJitterAndTrackChurnSpeaksOnceIn60s() {
        val sm = HazardStateMachine()
        var spoken = 0
        for (sec in 0..60) {
            val t = sec * 1_000L
            val jitterMm = 900 + ((sec % 5) - 2) * 40
            val hazard = ObstacleHazard(
                riskLevel = ObstacleRiskLevel.WARNING,
                direction = RelativeDirection.CENTRE,
                objectLabel = "chair",
                distanceMm = jitterMm,
                distanceReliable = true,
                spokenMessage = "Caution. Chair ${"%.1f".format(jitterMm / 1000.0)} metres directly ahead.",
                priority = AudioPriority.P1_OBSTACLE_WARNING,
                sourceProvenance = DataProvenance.REAL_HARDWARE,
                timestampElapsedMs = t,
                trackId = sec + 100, // constant track ID churn
                isCorridorRelevant = true
            )
            if (sm.evaluate(hazard, t, tofIsFresh = true)?.shouldSpeak == true) spoken++
        }
        assertEquals(1, spoken)
    }

    @Test
    fun scenario3_clearedHazardWarnsAgainWhenItReturns() {
        val sm = HazardStateMachine(clearFramesRequired = 3)
        val h = ObstacleHazard(
            riskLevel = ObstacleRiskLevel.WARNING,
            direction = RelativeDirection.CENTRE,
            objectLabel = "chair",
            distanceMm = 900,
            distanceReliable = true,
            spokenMessage = "Caution. Chair 0.9 metres directly ahead.",
            priority = AudioPriority.P1_OBSTACLE_WARNING,
            sourceProvenance = DataProvenance.REAL_HARDWARE,
            timestampElapsedMs = 1_000L,
            isCorridorRelevant = true
        )
        assertTrue(sm.evaluate(h, 1_000L, tofIsFresh = true)!!.shouldSpeak)
        // Clear across 3 fresh valid frames
        sm.evaluate(null, 1_200L, tofIsFresh = true)
        sm.evaluate(null, 1_400L, tofIsFresh = true)
        sm.evaluate(null, 1_600L, tofIsFresh = true)
        assertTrue(sm.activeHazardIds().isEmpty())
        // Re-entry must speak again
        assertTrue(sm.evaluate(h.copy(timestampElapsedMs = 2_000L), 2_000L, tofIsFresh = true)!!.shouldSpeak)
    }

    @Test
    fun scenario4_stationaryWearerWithNewCriticalObstacleSpeaksImmediately() {
        val sm = HazardStateMachine()
        val warn = ObstacleHazard(
            riskLevel = ObstacleRiskLevel.WARNING, direction = RelativeDirection.LEFT,
            objectLabel = "chair", distanceMm = 950, distanceReliable = true,
            spokenMessage = "Caution. Chair 1.0 metres on your left.",
            priority = AudioPriority.P1_OBSTACLE_WARNING,
            sourceProvenance = DataProvenance.REAL_HARDWARE, timestampElapsedMs = 1_000L
        )
        val crit = ObstacleHazard(
            riskLevel = ObstacleRiskLevel.CRITICAL, direction = RelativeDirection.CENTRE,
            objectLabel = null, distanceMm = 420, distanceReliable = false,
            spokenMessage = "Stop. Obstacle directly ahead.",
            priority = AudioPriority.P0_CRITICAL,
            sourceProvenance = DataProvenance.REAL_HARDWARE, timestampElapsedMs = 1_200L
        )
        assertTrue(sm.evaluate(warn, 1_000L, tofIsFresh = true)!!.shouldSpeak)
        val critOut = sm.evaluate(crit, 1_200L, tofIsFresh = true)!!
        assertTrue(critOut.shouldSpeak)
        assertEquals(AudioPriority.P0_CRITICAL, critOut.priority)
    }

    @Test
    fun scenario5_chairAheadAt1200mmSpeaksOnceWithMetres() {
        val analyzer = ObstacleAnalyzer()
        val sm = HazardStateMachine()
        val chair = DetectionResult(
            id = 1, label = "chair", confidence = 0.9f,
            boundingBoxNormalized = RectF(0.35f, 0.2f, 0.65f, 0.8f),
            direction = RelativeDirection.CENTRE, trackId = 7, timestampElapsedMs = 1_000L
        )
        val tof = makeTofSummary(centreMm = 1200, ts = 1_000L)
        val (_, h) = analyzer.associateAndAnalyze(
            listOf(chair), tof, null, DistanceThresholdsCm(), DataProvenance.REAL_HARDWARE,
            WarningVerbosity.CONCISE, frameTimestampElapsedMs = 1_000L, nowElapsedMs = 1_000L
        )
        assertNotNull(h)
        assertTrue(h!!.spokenMessage.contains("Chair 1.2 metres"))
        assertTrue(sm.evaluate(h, 1_000L, tofIsFresh = true)!!.shouldSpeak)
        // Continuous observation across 20s must not repeat
        for (t in 2_000L..20_000L step 1_000L) {
            assertFalse(sm.evaluate(h.copy(timestampElapsedMs = t), t, tofIsFresh = true)!!.shouldSpeak)
        }
    }

    @Test
    fun scenario6_shadow2dAbstainsOnAmbiguousPoleInFrontOfPerson() {
        val analyzer = ObstacleAnalyzer()
        val distances = IntArray(64) { 2000 }
        // Close undetected pole at row 4 col 4
        distances[4 * 8 + 4] = 800
        val tof = TofFrame(
            sequence = 1, deviceTimestampMs = 100, receivedAtElapsedMs = 1_000L,
            distancesMm = distances, validityFlags = IntArray(64) { 5 }, hasPerZoneStatus = true
        )
        val person = DetectionResult(
            id = 1, label = "person", confidence = 0.88f,
            boundingBoxNormalized = RectF(0.30f, 0.15f, 0.70f, 0.90f),
            direction = RelativeDirection.CENTRE, timestampElapsedMs = 1_000L
        )
        val (shadow, note) = analyzer.evaluateCalibratedShadow(listOf(person), tof, CameraToTofCalibration(), 1_000L)
        assertTrue(note.contains("shadow_2d_matched=0/1"))
        assertFalse("Must abstain on incoherent depth spread (800 vs 2000 mm)", shadow.first().distanceCertain)
        assertNull(shadow.first().associatedDistanceMm)
    }

    @Test
    fun scenario7_rapidHeadTurnWithholdsSideClaim() {
        val analyzer = ObstacleAnalyzer()
        val tof = makeTofSummary(leftMm = 400, ts = 1_000L)
        val fastTurn = ImuSample(1, 100, 1_000L, 0f, 0f, 9.81f, 0f, 0f, 180f)
        val (_, h) = analyzer.associateAndAnalyze(
            emptyList(), tof, fastTurn, DistanceThresholdsCm(), DataProvenance.REAL_HARDWARE,
            WarningVerbosity.CONCISE, frameTimestampElapsedMs = 1_000L, nowElapsedMs = 1_000L
        )
        assertNotNull(h)
        assertNull(h!!.direction)
        assertFalse(h.spokenMessage.contains("left", ignoreCase = true))
        assertFalse(h.spokenMessage.contains("right", ignoreCase = true))
        assertTrue(h.spokenMessage.contains("nearby"))
    }

    @Test
    fun scenario8_criticalStaticHazardBeatsFasterLowerGradeWarning() {
        val analyzer = ObstacleAnalyzer()
        val tof = makeTofSummary(
            leftMm = 450, // static CRITICAL
            centreMm = 1400, centreSpeed = 3.0f, // effectiveDist 350mm, but >1300mm so WARNING only!
            ts = 1_000L
        )
        val (_, h) = analyzer.associateAndAnalyze(
            emptyList(), tof, null, DistanceThresholdsCm(), DataProvenance.REAL_HARDWARE,
            WarningVerbosity.CONCISE, frameTimestampElapsedMs = 1_000L, nowElapsedMs = 1_000L
        )
        assertNotNull(h)
        assertEquals(ObstacleRiskLevel.CRITICAL, h!!.riskLevel)
        assertEquals(RelativeDirection.LEFT, h.direction)
        assertTrue(h.suppressedCandidates.any { it.startsWith("CENTRE:WARNING") })
    }

    @Test
    fun scenario9_stUldRawStatus1RejectedAndStreamFreezeExpires() {
        val frame = TofFrame(
            sequence = 1, deviceTimestampMs = 100, receivedAtElapsedMs = 1_000L,
            distancesMm = IntArray(64) { 600 },
            validityFlags = IntArray(64) { 1 }, // raw ST status 1 MUST be rejected
            hasPerZoneStatus = true
        )
        assertFalse(frame.isZoneValid(0))

        val proc = TofProcessor(staleThresholdMs = 2_000L)
        val okFrame = TofFrame(
            sequence = 2, deviceTimestampMs = 200, receivedAtElapsedMs = 1_000L,
            distancesMm = IntArray(64) { 800 },
            validityFlags = IntArray(64) { 5 },
            hasPerZoneStatus = true
        )
        assertTrue(proc.summarize(okFrame, nowElapsedMs = 1_100L).isFresh)
        val expired = proc.expireIfStale(nowElapsedMs = 4_000L)!!
        assertFalse(expired.isFresh)
        assertNull(expired.centreMinMm)
        assertEquals(AcquisitionFreshness.STALE, expired.acquisitionFreshness)
    }

    @Test
    fun scenario10_duplicateCachedSampleAndRebootDoNotInflateSpeed() {
        val proc = TofProcessor(staleThresholdMs = 5_000L)
        val f1 = TofFrame(1, 100, 1_000L, distancesMm = IntArray(64) { 1500 }, validityFlags = IntArray(64) { 5 }, hasPerZoneStatus = true, acquisitionFreshness = AcquisitionFreshness.CONFIRMED_FRESH)
        val dup = f1.copy(receivedAtElapsedMs = 1_100L, isDuplicateAcquisition = true, acquisitionFreshness = AcquisitionFreshness.DUPLICATE)
        val reboot = TofFrame(1, 10, 1_200L, distancesMm = IntArray(64) { 1500 }, validityFlags = IntArray(64) { 5 }, hasPerZoneStatus = true, rebootDetected = true)

        proc.summarize(f1, nowElapsedMs = 1_010L)
        val sDup = proc.summarize(dup, nowElapsedMs = 1_110L)
        assertTrue(sDup.isDuplicateAcquisition)
        assertEquals(0f, sDup.centreClosingSpeedMps, 0.001f)
        val sReboot = proc.summarize(reboot, nowElapsedMs = 1_210L)
        assertEquals(0f, sReboot.centreClosingSpeedMps, 0.001f)
    }

    @Test
    fun scenario11_staleSessionGenerationAndValidityCheckDropQueuedSpeech() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val btAudio = BluetoothAudioManager(ctx)
        val tts = TextToSpeechManager(ctx, btAudio)
        val audio = AudioPriorityManager(tts)
        audio.setSessionGeneration(2L)

        val oldGenEvent = GuidanceEvent(
            id = "e1", dedupKey = "k1", message = "Old ghost alert",
            priority = AudioPriority.P0_CRITICAL, createdAtElapsedMs = 1_000L,
            sessionGeneration = 1L
        )
        assertFalse(audio.submit(oldGenEvent, nowElapsedMs = 1_000L))

        val invalidatedEvent = GuidanceEvent(
            id = "e2", dedupKey = "k2", message = "Invalidated alert",
            priority = AudioPriority.P1_OBSTACLE_WARNING, createdAtElapsedMs = 1_000L,
            sessionGeneration = 2L, validityCheck = { false }
        )
        assertFalse(audio.submit(invalidatedEvent, nowElapsedMs = 1_000L))
        tts.shutdown()
    }

    @Test
    fun scenario12_imuBiasStabilityCheckAndRecorderReplayRoundTrip() {
        val imuFilter = ImuFilter()
        val stable = (0 until 10).map { i ->
            ImuSample(i.toLong(), i * 100L, i * 100L, 0f, -9.81f, 0f, 0.5f, -0.2f, 0.1f)
        }
        val cal = imuFilter.captureStationaryBias(stable)
        assertTrue(cal.accepted)
        val updated = imuFilter.update(stable.last())
        assertEquals(MotionState.STATIONARY, updated.motionState)
        assertTrue(updated.yawDriftUncertain)

        val tmpDir = File(System.getProperty("java.io.tmpdir"), "sv_rec_test_${System.currentTimeMillis()}")
        val rec = LocalJsonlSessionRecorder()
        assertTrue(rec.startSession(tmpDir, mapOf("test" to "true")))
        rec.record(SyncFrameRecord(1_000L, 1L, 980L, null, IntArray(64) { 1200 }, IntArray(64) { 5 }, 990L, updated))
        rec.stopSession()
        val loaded = LocalJsonlReplaySource().loadSession(tmpDir)
        assertEquals(1, loaded.size)
        assertEquals(1200, loaded.first().rawTofDistancesMm!![0])
        assertTrue(rec.deleteSession(tmpDir))
    }

    @Test
    fun scenario13_shadow2dDoesNotMutateInputBoundingBoxes() {
        val analyzer = ObstacleAnalyzer()
        val tof = TofFrame(
            sequence = 1, deviceTimestampMs = 100, receivedAtElapsedMs = 1_000L,
            distancesMm = IntArray(64) { 1500 }, validityFlags = IntArray(64) { 5 }, hasPerZoneStatus = true
        )
        val detA = DetectionResult(
            id = 1, label = "person", confidence = 0.85f,
            boundingBoxNormalized = RectF(0.20f, 0.10f, 0.60f, 0.90f),
            direction = RelativeDirection.CENTRE, timestampElapsedMs = 1_000L
        )
        val detB = DetectionResult(
            id = 2, label = "car", confidence = 0.80f,
            boundingBoxNormalized = RectF(0.45f, 0.25f, 0.90f, 0.85f),
            direction = RelativeDirection.RIGHT, timestampElapsedMs = 1_000L
        )
        analyzer.evaluateCalibratedShadow(listOf(detA, detB), tof, CameraToTofCalibration(), 1_000L)
        assertEquals(0.20f, detA.boundingBoxNormalized.left, 0.0001f)
        assertEquals(0.60f, detA.boundingBoxNormalized.right, 0.0001f)
        assertEquals(0.45f, detB.boundingBoxNormalized.left, 0.0001f)
        assertEquals(0.90f, detB.boundingBoxNormalized.right, 0.0001f)
    }

    @Test
    fun scenario14_clearAllResetsCooldownKeysAcrossSessionRestart() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val btAudio = BluetoothAudioManager(ctx)
        val tts = TextToSpeechManager(ctx, btAudio)
        val audio = AudioPriorityManager(tts)
        audio.setSessionGeneration(1L)

        val e1 = GuidanceEvent(
            id = "e1", dedupKey = "hazard_hz_1_CRITICAL", message = "Stop. Obstacle ahead.",
            priority = AudioPriority.P0_CRITICAL, createdAtElapsedMs = 1_000L, sessionGeneration = 1L
        )
        assertTrue(audio.submit(e1, nowElapsedMs = 1_000L))

        // Session restart resets hazard IDs back to hz_1; clearAll() must allow the new session's CRITICAL alert immediately
        audio.clearAll()
        audio.setSessionGeneration(2L)
        val e2 = GuidanceEvent(
            id = "e2", dedupKey = "hazard_hz_1_CRITICAL", message = "Stop. Obstacle ahead.",
            priority = AudioPriority.P0_CRITICAL, createdAtElapsedMs = 1_200L, sessionGeneration = 2L
        )
        assertTrue("New session critical alert must not be suppressed by previous session dedupKey", audio.submit(e2, nowElapsedMs = 1_200L))
        tts.shutdown()
    }
}
