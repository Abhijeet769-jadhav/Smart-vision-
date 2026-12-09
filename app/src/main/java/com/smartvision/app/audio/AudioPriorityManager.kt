package com.smartvision.app.audio

import android.os.SystemClock
import com.smartvision.app.domain.models.AudioPriority
import com.smartvision.app.domain.models.GuidanceEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.PriorityQueue
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Priority-based audio arbitration engine:
 * - P0/P1 obstacle & critical events interrupt lower-priority navigation/awareness speech.
 * - Enforces duplicate suppression cooldowns and drops expired stale messages.
 * - Resumes interrupted P2 navigation instructions after higher-priority alerts finish.
 */
@Singleton
class AudioPriorityManager @Inject constructor(
    private val ttsManager: TextToSpeechManager
) {
    private val comparator = compareBy<GuidanceEvent> { it.priority.level }
        .thenBy { it.createdAtElapsedMs }

    private val queue = PriorityQueue(comparator)
    private val lastSpokenByKey = ConcurrentHashMap<String, Long>()
    private var activeEvent: GuidanceEvent? = null
    private var interruptedNavigationEvent: GuidanceEvent? = null

    private val _currentSpokenAlert = MutableStateFlow<GuidanceEvent?>(null)
    val currentSpokenAlert: StateFlow<GuidanceEvent?> = _currentSpokenAlert.asStateFlow()

    var defaultCooldownMs: Long = 2_500L
    var criticalCooldownMs: Long = 1_200L

    init {
        ttsManager.setOnIdleListener {
            onUtteranceFinished()
        }
    }

    @Synchronized
    fun submit(
        event: GuidanceEvent,
        nowElapsedMs: Long = SystemClock.elapsedRealtime()
    ): Boolean {
        pruneExpired(nowElapsedMs)

        // Drop already expired events
        if (nowElapsedMs - event.createdAtElapsedMs > event.expiresAfterMs) {
            return false
        }

        // Duplicate cooldown check
        val cooldown = if (event.priority == AudioPriority.P0_CRITICAL) criticalCooldownMs else defaultCooldownMs
        val lastAt = lastSpokenByKey[event.dedupKey]
        if (lastAt != null && (nowElapsedMs - lastAt) < cooldown) {
            return false
        }

        val current = activeEvent
        if (current != null && ttsManager.isSpeaking.value) {
            if (event.priority.level < current.priority.level && event.interruptLowerPriority) {
                // Save interrupted navigation instruction for resumption if still fresh
                if (current.priority == AudioPriority.P2_NAVIGATION) {
                    interruptedNavigationEvent = current.copy(expiresAfterMs = 15_000L)
                }
                dispatchImmediately(event, nowElapsedMs)
                return true
            }
            // Otherwise queue by priority (avoid duplicate dedupKey already queued)
            if (queue.none { it.dedupKey == event.dedupKey }) {
                queue.add(event)
            }
            return true
        }

        dispatchImmediately(event, nowElapsedMs)
        return true
    }

    @Synchronized
    fun clearAll() {
        queue.clear()
        interruptedNavigationEvent = null
        activeEvent = null
        ttsManager.stop()
    }

    @Synchronized
    private fun onUtteranceFinished(nowElapsedMs: Long = SystemClock.elapsedRealtime()) {
        activeEvent = null
        pruneExpired(nowElapsedMs)

        val next = queue.poll()
        if (next != null) {
            dispatchImmediately(next, nowElapsedMs)
            return
        }

        val pendingNav = interruptedNavigationEvent
        interruptedNavigationEvent = null
        if (pendingNav != null && (nowElapsedMs - pendingNav.createdAtElapsedMs) <= pendingNav.expiresAfterMs) {
            dispatchImmediately(pendingNav.copy(message = "Resuming navigation. ${pendingNav.message}"), nowElapsedMs)
        }
    }

    private fun dispatchImmediately(event: GuidanceEvent, nowElapsedMs: Long) {
        activeEvent = event
        lastSpokenByKey[event.dedupKey] = nowElapsedMs
        _currentSpokenAlert.value = event
        ttsManager.speak(event.message, interrupt = event.interruptLowerPriority)
    }

    private fun pruneExpired(nowElapsedMs: Long) {
        val it = queue.iterator()
        while (it.hasNext()) {
            val item = it.next()
            if (nowElapsedMs - item.createdAtElapsedMs > item.expiresAfterMs) {
                it.remove()
            }
        }
    }
}
