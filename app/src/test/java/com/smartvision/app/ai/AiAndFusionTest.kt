package com.smartvision.app.ai

import android.graphics.RectF
import com.smartvision.app.ai.tracking.ByteTracker
import com.smartvision.app.core.config.DistanceThresholdsCm
import com.smartvision.app.domain.models.AudioPriority
import com.smartvision.app.domain.models.DataProvenance
import com.smartvision.app.domain.models.DetectionResult
import com.smartvision.app.domain.models.ImuSample
import com.smartvision.app.domain.models.ObstacleRiskLevel
import com.smartvision.app.domain.models.RelativeDirection
import com.smartvision.app.domain.models.TofRegionSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class AiAndFusionTest {

    @Test
    fun directionClassifierPartitionsLeftCentreRight() {
        assertEquals(RelativeDirection.LEFT, DirectionClassifier.classify(RectF(0.05f, 0.2f, 0.25f, 0.8f)))
        assertEquals(RelativeDirection.CENTRE, DirectionClassifier.classify(RectF(0.40f, 0.2f, 0.60f, 0.8f)))
        assertEquals(RelativeDirection.RIGHT, DirectionClassifier.classify(RectF(0.75f, 0.2f, 0.95f, 0.8f)))
    }

    @Test
    fun postprocessorDecodesYoloTensorAndAppliesNms() {
        val post = DetectionPostprocessor()
        val transform = LetterboxTransform(
            inputSize = 640, scale = 1f, padX = 0f, padY = 0f, sourceWidth = 640, sourceHeight = 640
        )
        // [84, 3] tensor: 2 overlapping person detections + 1 car detection
        val tensor = Array(84) { FloatArray(3) }
        // Anchor 0: person at centre
        tensor[0][0] = 320f; tensor[1][0] = 320f; tensor[2][0] = 100f; tensor[3][0] = 200f
        tensor[4][0] = 0.90f
        // Anchor 1: overlapping person (should be suppressed by NMS)
        tensor[0][1] = 325f; tensor[1][1] = 322f; tensor[2][1] = 102f; tensor[3][1] = 198f
        tensor[4][1] = 0.70f
        // Anchor 2: car on left (class index 2)
        tensor[0][2] = 90f; tensor[1][2] = 300f; tensor[2][2] = 120f; tensor[3][2] = 120f
        tensor[6][2] = 0.82f

        val labels = listOf("person", "bicycle", "car")
        val results = post.decodeYoloOutput(
            outputTensor = tensor,
            transposedChannelsFirst = true,
            labels = labels,
            transform = transform,
            confidenceThreshold = 0.45f
        )

        assertEquals(2, results.size)
        assertEquals("person", results[0].label)
        assertEquals(RelativeDirection.CENTRE, results[0].direction)
        assertEquals("car", results[1].label)
        assertEquals(RelativeDirection.LEFT, results[1].direction)
    }

    @Test
    fun obstacleAnalyzerTriggersCriticalIndependentOfAiDetections() {
        val analyzer = ObstacleAnalyzer()
        val tof = TofRegionSummary(
            minDistanceMm = 380,
            maxDistanceMm = 2400,
            averageDistanceMm = 1400,
            leftMinMm = 2100,
            centreMinMm = 380,
            rightMinMm = 2200,
            validZoneCount = 60,
            isFresh = true,
            provenance = DataProvenance.REAL_HARDWARE
        )

        val (_, hazard) = analyzer.associateAndAnalyze(
            detections = emptyList(),
            tofSummary = tof,
            imuSample = null,
            thresholdsCm = DistanceThresholdsCm(),
            cameraProvenance = DataProvenance.UNAVAILABLE,
            nowElapsedMs = 1_000L
        )

        assertNotNull(hazard)
        assertEquals(ObstacleRiskLevel.CRITICAL, hazard!!.riskLevel)
        assertEquals(AudioPriority.P0_CRITICAL, hazard.priority)
        assertFalse(hazard.spokenMessage.contains("safe", ignoreCase = true))
    }

    @Test
    fun suppressesSemanticDistanceDuringRapidHeadTurn() {
        val analyzer = ObstacleAnalyzer()
        val det = DetectionResult(
            id = 1,
            label = "chair",
            confidence = 0.85f,
            boundingBoxNormalized = RectF(0.35f, 0.2f, 0.65f, 0.8f),
            direction = RelativeDirection.CENTRE
        )
        val tof = TofRegionSummary(
            minDistanceMm = 800,
            maxDistanceMm = 2000,
            averageDistanceMm = 1200,
            leftMinMm = 2000,
            centreMinMm = 800,
            rightMinMm = 2000,
            validZoneCount = 64,
            isFresh = true,
            provenance = DataProvenance.REAL_HARDWARE
        )
        val rapidImu = ImuSample(
            sequence = 1, deviceTimestampMs = 100, receivedAtElapsedMs = 100,
            accelX = 0f, accelY = 0f, accelZ = 9.81f,
            gyroX = 0f, gyroY = 0f, gyroZ = 160f // rapid yaw rotation > 120 deg/s
        )

        val (assoc, hazard) = analyzer.associateAndAnalyze(
            detections = listOf(det),
            tofSummary = tof,
            imuSample = rapidImu,
            thresholdsCm = DistanceThresholdsCm(),
            cameraProvenance = DataProvenance.REAL_HARDWARE,
            nowElapsedMs = 200L
        )

        assertFalse(assoc.first().distanceCertain)
        assertNull(assoc.first().associatedDistanceMm)
        assertNotNull(hazard)
        assertFalse(hazard!!.distanceReliable)
        assertTrue(hazard.spokenMessage.startsWith("Caution. Obstacle"))
    }

    @Test
    fun byteTrackerMaintainsIdsRecoversLowScoreDetectionsAndComputesExpansion() {
        val tracker = ByteTracker(highScoreThreshold = 0.45f, lowScoreThreshold = 0.20f)
        val frame1 = listOf(
            DetectionResult(
                id = 1,
                label = "person",
                confidence = 0.85f,
                boundingBoxNormalized = RectF(0.40f, 0.25f, 0.55f, 0.70f),
                direction = RelativeDirection.CENTRE
            )
        )
        val out1 = tracker.update(frame1, timestampMs = 1_000L)
        assertEquals(1, out1.size)
        val firstTrackId = out1.first().trackId
        assertNotNull(firstTrackId)

        // Frame 2: confidence dips to 0.30 (low stage 2 recovery) & box expands
        val frame2 = listOf(
            DetectionResult(
                id = 1,
                label = "person",
                confidence = 0.30f,
                boundingBoxNormalized = RectF(0.36f, 0.20f, 0.60f, 0.80f),
                direction = RelativeDirection.CENTRE
            )
        )
        val out2 = tracker.update(frame2, timestampMs = 1_500L)
        assertEquals(1, out2.size)
        assertEquals(firstTrackId, out2.first().trackId)
        assertTrue(out2.first().boxExpansionRatePerSec > 0f)
    }

    @Test
    fun dynamicRiskAssessmentEscalatesFastClosingObstacleBeforeStaticCriticalThreshold() {
        val analyzer = ObstacleAnalyzer()
        val tofFastApproach = TofRegionSummary(
            minDistanceMm = 750,
            maxDistanceMm = 2000,
            averageDistanceMm = 1400,
            leftMinMm = 2000,
            centreMinMm = 750,
            rightMinMm = 2000,
            validZoneCount = 60,
            isFresh = true,
            provenance = DataProvenance.REAL_HARDWARE,
            centreClosingSpeedMps = 1.8f,
            maxClosingSpeedMps = 1.8f,
            minTimeToCollisionSec = 0.42f,
            timestampElapsedMs = 1_000L
        )
        val (_, hazard) = analyzer.associateAndAnalyze(
            detections = emptyList(),
            tofSummary = tofFastApproach,
            imuSample = null,
            thresholdsCm = DistanceThresholdsCm(criticalCm = 50, warningCm = 100, awarenessCm = 200),
            cameraProvenance = DataProvenance.REAL_HARDWARE,
            frameTimestampElapsedMs = 1_050L,
            nowElapsedMs = 1_100L
        )
        assertNotNull(hazard)
        assertEquals(ObstacleRiskLevel.CRITICAL, hazard!!.riskLevel)
        assertEquals(AudioPriority.P0_CRITICAL, hazard.priority)
    }

    @Test
    fun conciseModeIncludesMetresWhenObjectDistanceIsReliable() {
        val analyzer = ObstacleAnalyzer()
        val det = DetectionResult(
            id = 1,
            label = "person",
            confidence = 0.85f,
            boundingBoxNormalized = RectF(0.35f, 0.15f, 0.65f, 0.85f),
            direction = RelativeDirection.CENTRE,
            timestampElapsedMs = 1_000L
        )
        val tof = TofRegionSummary(
            minDistanceMm = 900,
            maxDistanceMm = 2000,
            averageDistanceMm = 1400,
            leftMinMm = 2000,
            centreMinMm = 900,
            rightMinMm = 2000,
            validZoneCount = 60,
            isFresh = true,
            provenance = DataProvenance.REAL_HARDWARE,
            timestampElapsedMs = 1_020L
        )
        val (_, hazard) = analyzer.associateAndAnalyze(
            detections = listOf(det),
            tofSummary = tof,
            imuSample = null,
            thresholdsCm = DistanceThresholdsCm(criticalCm = 50, warningCm = 100, awarenessCm = 200),
            cameraProvenance = DataProvenance.REAL_HARDWARE,
            verbosity = com.smartvision.app.core.config.WarningVerbosity.CONCISE,
            frameTimestampElapsedMs = 1_000L,
            nowElapsedMs = 1_050L
        )
        assertNotNull(hazard)
        assertTrue("Expected metres in concise reliable warning, got: ${hazard!!.spokenMessage}", hazard.spokenMessage.contains("0.9 metres"))
    }

    @Test
    fun conciseModeWithholdsMetresWhenDistanceAssociationIsUnreliable() {
        val analyzer = ObstacleAnalyzer()
        val tof = TofRegionSummary(
            minDistanceMm = 900,
            maxDistanceMm = 2000,
            averageDistanceMm = 1400,
            leftMinMm = 2000,
            centreMinMm = 900,
            rightMinMm = 2000,
            validZoneCount = 60,
            isFresh = true,
            provenance = DataProvenance.REAL_HARDWARE,
            timestampElapsedMs = 1_020L
        )
        val (_, hazard) = analyzer.associateAndAnalyze(
            detections = emptyList(),
            tofSummary = tof,
            imuSample = null,
            thresholdsCm = DistanceThresholdsCm(criticalCm = 50, warningCm = 100, awarenessCm = 200),
            cameraProvenance = DataProvenance.REAL_HARDWARE,
            verbosity = com.smartvision.app.core.config.WarningVerbosity.CONCISE,
            frameTimestampElapsedMs = 1_000L,
            nowElapsedMs = 1_050L
        )
        assertNotNull(hazard)
        assertFalse("Expected no numeric metres when object association is absent, got: ${hazard!!.spokenMessage}", hazard.spokenMessage.contains("metres"))
    }
}
