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
 * Unified Audio Priority Controller:
 * - Enforces P0–P4 priority arbitration (urgent P0/P1 obstacle warnings interrupt lower-priority speech)
 * - Enforces per-key cooldowns and drops expired stale alerts
 * - Saves and automatically resumes interrupted P2 navigation instructions
 * - Coordinates TTS speaking state cleanly with wake-word / speech-capture echo suppression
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

    fun isSpeechActive(): Boolean = ttsManager.isSpeaking.value || activeEvent != null

    @Synchronized
    fun submit(
        event: GuidanceEvent,
        nowElapsedMs: Long = SystemClock.elapsedRealtime()
    ): Boolean {
        pruneExpired(nowElapsedMs)

        if (nowElapsedMs - event.createdAtElapsedMs > event.expiresAfterMs) {
            return false
        }

        val cooldown = if (event.priority == AudioPriority.P0_CRITICAL) criticalCooldownMs else defaultCooldownMs
        val lastAt = lastSpokenByKey[event.dedupKey]
        if (lastAt != null && (nowElapsedMs - lastAt) < cooldown) {
            return false
        }

        val current = activeEvent
        if (current != null && ttsManager.isSpeaking.value) {
            if (event.priority.level < current.priority.level && event.interruptLowerPriority) {
                if (current.priority == AudioPriority.P2_NAVIGATION) {
                    interruptedNavigationEvent = current.copy(expiresAfterMs = 15_000L)
                }
                dispatchImmediately(event, nowElapsedMs)
                return true
            }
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
        _currentSpokenAlert.value = null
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
