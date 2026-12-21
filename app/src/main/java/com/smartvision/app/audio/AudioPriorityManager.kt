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
    private val lastMessageByKey = ConcurrentHashMap<String, String>()
    private var activeEvent: GuidanceEvent? = null
    private var interruptedNavigationEvent: GuidanceEvent? = null
    @Volatile
    private var activeSessionGeneration: Long = 0L

    private val _currentSpokenAlert = MutableStateFlow<GuidanceEvent?>(null)
    val currentSpokenAlert: StateFlow<GuidanceEvent?> = _currentSpokenAlert.asStateFlow()

    var defaultCooldownMs: Long = 2_500L
    var criticalCooldownMs: Long = 1_200L
    var sameMessageWarningBackoffMs: Long = 6_000L
    var sameMessageAwarenessBackoffMs: Long = 8_000L

    fun setSessionGeneration(gen: Long) {
        activeSessionGeneration = gen
    }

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
            event.onDelivery?.invoke(false)
            return false
        }
        if (event.sessionGeneration != 0L && event.sessionGeneration != activeSessionGeneration) {
            event.onDelivery?.invoke(false)
            return false
        }
        if (event.validityCheck != null && !event.validityCheck.invoke()) {
            event.onDelivery?.invoke(false)
            return false
        }

        val baseCooldown = if (event.priority == AudioPriority.P0_CRITICAL) criticalCooldownMs else defaultCooldownMs
        val lastAt = lastSpokenByKey[event.dedupKey]
        val isIdenticalRepeat = lastMessageByKey[event.dedupKey] == event.message
        val effectiveCooldown = when {
            !isIdenticalRepeat -> baseCooldown
            event.priority == AudioPriority.P1_OBSTACLE_WARNING -> maxOf(baseCooldown, sameMessageWarningBackoffMs)
            event.priority == AudioPriority.P4_STATUS -> maxOf(baseCooldown, sameMessageAwarenessBackoffMs)
            else -> baseCooldown
        }
        if (lastAt != null && (nowElapsedMs - lastAt) < effectiveCooldown) {
            event.onDelivery?.invoke(false)
            return false
        }

        val current = activeEvent
        if (current != null && ttsManager.isSpeaking.value) {
            if (event.priority.level < current.priority.level && event.interruptLowerPriority) {
                if (current.priority == AudioPriority.P2_NAVIGATION) {
                    interruptedNavigationEvent = current.copy(expiresAfterMs = 15_000L)
                }
                // Do not let routine lower-priority chatter pile up behind urgent speech
                if (event.priority == AudioPriority.P0_CRITICAL) {
                    val dropped = queue.filter { it.priority.level >= AudioPriority.P3_VOICE_RESPONSE.level }
                    queue.removeAll(dropped.toSet())
                    dropped.forEach { it.onDelivery?.invoke(false) }
                }
                dispatchImmediately(event, nowElapsedMs)
                return true
            }
            if (queue.none { it.dedupKey == event.dedupKey }) {
                queue.add(event)
            } else {
                event.onDelivery?.invoke(false)
            }
            return true
        }

        dispatchImmediately(event, nowElapsedMs)
        return true
    }

    @Synchronized
    fun cancelPendingHazards(sessionGeneration: Long = activeSessionGeneration) {
        val toDrop = queue.filter {
            it.hazardId != null && (sessionGeneration == 0L || it.sessionGeneration == sessionGeneration)
        }
        if (toDrop.isNotEmpty()) {
            queue.removeAll(toDrop.toSet())
            toDrop.forEach { it.onDelivery?.invoke(false) }
        }
        val active = activeEvent
        if (active != null && active.hazardId != null &&
            (sessionGeneration == 0L || active.sessionGeneration == sessionGeneration)
        ) {
            activeEvent = null
            _currentSpokenAlert.value = null
            ttsManager.stop()
            active.onDelivery?.invoke(false)
        }
    }

    @Synchronized
    fun clearAll() {
        val dropped = queue.toList()
        queue.clear()
        dropped.forEach { it.onDelivery?.invoke(false) }
        lastSpokenByKey.clear()
        lastMessageByKey.clear()
        interruptedNavigationEvent = null
        val prevActive = activeEvent
        activeEvent = null
        _currentSpokenAlert.value = null
        ttsManager.stop()
        prevActive?.onDelivery?.invoke(false)
    }

    @Synchronized
    private fun onUtteranceFinished(nowElapsedMs: Long = SystemClock.elapsedRealtime()) {
        activeEvent = null
        pruneExpired(nowElapsedMs)

        while (true) {
            val next = queue.poll() ?: break
            val sessionOk = next.sessionGeneration == 0L || next.sessionGeneration == activeSessionGeneration
            val validOk = next.validityCheck == null || next.validityCheck.invoke()
            if (sessionOk && validOk) {
                dispatchImmediately(next, nowElapsedMs)
                return
            } else {
                next.onDelivery?.invoke(false)
            }
        }

        val pendingNav = interruptedNavigationEvent
        interruptedNavigationEvent = null
        if (pendingNav != null && (nowElapsedMs - pendingNav.createdAtElapsedMs) <= pendingNav.expiresAfterMs) {
            dispatchImmediately(pendingNav.copy(message = "Resuming navigation. ${pendingNav.message}"), nowElapsedMs)
        }
    }

    private fun dispatchImmediately(event: GuidanceEvent, nowElapsedMs: Long) {
        if (event.validityCheck != null && !event.validityCheck.invoke()) {
            event.onDelivery?.invoke(false)
            return
        }
        activeEvent = event
        lastSpokenByKey[event.dedupKey] = nowElapsedMs
        lastMessageByKey[event.dedupKey] = event.message
        _currentSpokenAlert.value = event
        ttsManager.speak(
            text = event.message,
            interrupt = event.interruptLowerPriority,
            utteranceId = event.utteranceId,
            onDelivery = event.onDelivery
        )
    }

    private fun pruneExpired(nowElapsedMs: Long) {
        val it = queue.iterator()
        while (it.hasNext()) {
            val item = it.next()
            if (nowElapsedMs - item.createdAtElapsedMs > item.expiresAfterMs) {
                it.remove()
                item.onDelivery?.invoke(false)
            }
        }
    }
}
