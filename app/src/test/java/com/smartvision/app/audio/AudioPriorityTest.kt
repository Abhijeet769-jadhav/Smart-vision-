package com.smartvision.app.audio

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.smartvision.app.domain.models.AudioPriority
import com.smartvision.app.domain.models.GuidanceEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class AudioPriorityTest {

    @Test
    fun enforcesCooldownAndDropsExpiredEvents() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val btAudio = BluetoothAudioManager(ctx)
        val tts = TextToSpeechManager(ctx, btAudio)
        val priorityMgr = AudioPriorityManager(tts).apply {
            defaultCooldownMs = 2_500L
            criticalCooldownMs = 1_000L
        }

        val nav = GuidanceEvent(
            id = "1",
            dedupKey = "nav_1",
            message = "Turn left in 20 metres.",
            priority = AudioPriority.P2_NAVIGATION,
            createdAtElapsedMs = 1_000L,
            expiresAfterMs = 5_000L
        )
        assertTrue(priorityMgr.submit(nav, nowElapsedMs = 1_100L))
        // Duplicate within cooldown suppressed
        assertFalse(priorityMgr.submit(nav.copy(id = "2", createdAtElapsedMs = 1_500L), nowElapsedMs = 1_500L))

        // Expired event rejected
        val expired = GuidanceEvent(
            id = "3",
            dedupKey = "old_warn",
            message = "Obstacle ahead",
            priority = AudioPriority.P1_OBSTACLE_WARNING,
            createdAtElapsedMs = 100L,
            expiresAfterMs = 1_000L
        )
        assertFalse(priorityMgr.submit(expired, nowElapsedMs = 2_000L))

        // Critical event with distinct key succeeds immediately
        val crit = GuidanceEvent(
            id = "4",
            dedupKey = "crit_centre",
            message = "Stop. Obstacle very close directly ahead.",
            priority = AudioPriority.P0_CRITICAL,
            createdAtElapsedMs = 2_100L,
            expiresAfterMs = 2_000L
        )
        assertTrue(priorityMgr.submit(crit, nowElapsedMs = 2_100L))
        assertEquals("Stop. Obstacle very close directly ahead.", priorityMgr.currentSpokenAlert.value?.message)

        tts.shutdown()
    }

    @Test
    fun backsOffIdenticalRepeatedWarningsWhileAllowingChangedOrCriticalAlerts() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val btAudio = BluetoothAudioManager(ctx)
        val tts = TextToSpeechManager(ctx, btAudio)
        val priorityMgr = AudioPriorityManager(tts).apply {
            defaultCooldownMs = 2_500L
            criticalCooldownMs = 1_200L
            sameMessageWarningBackoffMs = 6_000L
        }

        val w1 = GuidanceEvent(
            id = "w1",
            dedupKey = "hazard_WARNING_CENTRE",
            message = "Caution. Person 0.9 metres directly ahead.",
            priority = AudioPriority.P1_OBSTACLE_WARNING,
            createdAtElapsedMs = 1_000L,
            expiresAfterMs = 5_000L
        )
        assertTrue(priorityMgr.submit(w1, nowElapsedMs = 1_000L))
        // Same exact message after defaultCooldownMs (3s) is suppressed by same-message backoff (6s)
        assertFalse(priorityMgr.submit(w1.copy(id = "w2", createdAtElapsedMs = 4_000L), nowElapsedMs = 4_000L))
        // Changed message after defaultCooldownMs (3s) is spoken promptly
        val wChanged = w1.copy(id = "w3", message = "Caution. Person 0.7 metres directly ahead.", createdAtElapsedMs = 4_100L)
        assertTrue(priorityMgr.submit(wChanged, nowElapsedMs = 4_100L))
        // Identical message after full backoff (6.5s later) is spoken again
        assertTrue(priorityMgr.submit(wChanged.copy(id = "w4", createdAtElapsedMs = 10_600L), nowElapsedMs = 10_600L))

        tts.shutdown()
    }
}
