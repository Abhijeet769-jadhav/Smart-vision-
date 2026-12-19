package com.smartvision.app.connectivity

import com.smartvision.app.core.config.TofZoneMappingConfig
import com.smartvision.app.domain.models.DataProvenance
import com.smartvision.app.domain.models.ImuSample
import com.smartvision.app.domain.models.SensorHealthStatus
import com.smartvision.app.domain.models.TofFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TofAndImuTest {

    @Test
    fun summarizesLeftCentreRightAndFiltersInvalidZones() {
        val processor = TofProcessor(staleThresholdMs = 2_000L, minAlpha = 1.0f, maxAlpha = 1.0f)
        val distances = IntArray(64) { 2500 }
        val validity = IntArray(64) { 5 }

        // Put multi-zone 700mm obstacle in LEFT (col 1), multi-zone 1200mm in CENTRE (col 3), invalid spike in RIGHT (col 6)
        distances[2 * 8 + 1] = 700
        distances[3 * 8 + 1] = 720
        distances[3 * 8 + 3] = 1200
        distances[4 * 8 + 3] = 1220
        distances[1 * 8 + 6] = 150
        validity[1 * 8 + 6] = 255 // Invalid zone should be ignored

        val frame = TofFrame(
            sequence = 1,
            deviceTimestampMs = 100,
            receivedAtElapsedMs = 1_000L,
            distancesMm = distances,
            validityFlags = validity,
            sensorStatus = SensorHealthStatus.OK,
            provenance = DataProvenance.REAL_HARDWARE
        )

        val summary = processor.summarize(frame, TofZoneMappingConfig(), nowElapsedMs = 1_100L)
        assertTrue(summary.isFresh)
        assertEquals(63, summary.validZoneCount)
        assertEquals(700, summary.leftMinMm)
        assertEquals(1200, summary.centreMinMm)
        assertEquals(2500, summary.rightMinMm)
    }

    @Test
    fun rejectsIsolatedSingleZoneOutlierSpike() {
        val processor = TofProcessor()
        val robust = processor.robustRegionMin(listOf(220, 1400, 1420, 1450))
        assertEquals(1400, robust)
    }

    @Test
    fun marksOldTofFrameStale() {
        val processor = TofProcessor(staleThresholdMs = 1_000L)
        val frame = TofFrame(
            sequence = 2,
            deviceTimestampMs = 100,
            receivedAtElapsedMs = 1_000L,
            distancesMm = IntArray(64) { 1000 },
            validityFlags = IntArray(64) { 5 }
        )
        val summary = processor.summarize(frame, nowElapsedMs = 3_000L)
        assertFalse(summary.isFresh)
    }

    @Test
    fun complementaryFilterEstimatesFlatOrientationAndZerosReference() {
        val filter = ImuFilter()
        val sample1 = ImuSample(
            sequence = 1, deviceTimestampMs = 100, receivedAtElapsedMs = 100,
            accelX = 0f, accelY = 0f, accelZ = 9.81f,
            gyroX = 0f, gyroY = 0f, gyroZ = 0f
        )
        val out1 = filter.update(sample1)
        assertEquals(0f, out1.rollDeg, 0.5f)
        assertEquals(0f, out1.pitchDeg, 0.5f)

        val tilted = sample1.copy(sequence = 2, deviceTimestampMs = 200, accelY = 9.81f, accelZ = 9.81f)
        filter.update(tilted)
        filter.zeroReference()
        val outAfterZero = filter.update(tilted.copy(sequence = 3, deviceTimestampMs = 300))
        assertEquals(0f, outAfterZero.rollDeg, 2.0f)
    }

    @Test
    fun adaptiveTofEstimatesRelativeClosingSpeedAndTimeToCollision() {
        val processor = TofProcessor(staleThresholdMs = 3_000L, minAlpha = 0.8f, maxAlpha = 0.9f)
        val f1 = TofFrame(
            sequence = 1, deviceTimestampMs = 1000, receivedAtElapsedMs = 1_000L,
            distancesMm = IntArray(64) { 2000 }, validityFlags = IntArray(64) { 5 }
        )
        val f2 = TofFrame(
            sequence = 2, deviceTimestampMs = 1500, receivedAtElapsedMs = 1_500L,
            distancesMm = IntArray(64) { 1200 }, validityFlags = IntArray(64) { 5 }
        )
        processor.summarize(f1, nowElapsedMs = 1_010L)
        val s2 = processor.summarize(f2, nowElapsedMs = 1_510L)
        assertTrue("Expected positive closing speed, got ${s2.centreClosingSpeedMps}", s2.centreClosingSpeedMps > 0.4f)
        assertTrue("Expected finite TTC, got ${s2.minTimeToCollisionSec}", (s2.minTimeToCollisionSec ?: 99f) < 5f)
    }

    @Test
    fun expiresStaleRegionDistanceAfterConsecutiveInvalidFrames() {
        val processor = TofProcessor(staleThresholdMs = 3_000L, maxMissingRegionFrames = 3)
        val valid = IntArray(64) { 2500 }
        val validity = IntArray(64) { 5 }
        valid[3 * 8 + 1] = 650 // LEFT region valid multi-zone close obstacle
        valid[4 * 8 + 1] = 660

        val f1 = TofFrame(1, 100, 1_000L, distancesMm = valid, validityFlags = validity)
        val s1 = processor.summarize(f1, nowElapsedMs = 1_050L)
        assertEquals(650, s1.leftMinMm)

        // Make LEFT completely invalid while CENTRE/RIGHT remain valid
        val leftGoneVal = IntArray(64) { idx -> if ((idx % 8) <= 2) 255 else 5 }
        val f2 = TofFrame(2, 200, 1_100L, distancesMm = valid, validityFlags = leftGoneVal)
        val f3 = TofFrame(3, 300, 1_200L, distancesMm = valid, validityFlags = leftGoneVal)
        val f4 = TofFrame(4, 400, 1_300L, distancesMm = valid, validityFlags = leftGoneVal)

        assertEquals(650, processor.summarize(f2, nowElapsedMs = 1_150L).leftMinMm)
        assertEquals(650, processor.summarize(f3, nowElapsedMs = 1_250L).leftMinMm)
        val s4 = processor.summarize(f4, nowElapsedMs = 1_350L)
        org.junit.Assert.assertNull("Expected LEFT to expire after 3 missing frames", s4.leftMinMm)
        assertTrue(s4.rightMinMm != null)
    }
}
