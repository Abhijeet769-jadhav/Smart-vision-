package com.smartvision.app.guidance

import android.os.SystemClock
import com.smartvision.app.audio.AudioPriorityManager
import com.smartvision.app.domain.models.AudioPriority
import com.smartvision.app.domain.models.GuidanceEvent
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Convenience dispatcher that builds time-bounded [GuidanceEvent] instances and submits
 * them to [AudioPriorityManager].
 */
@Singleton
class AlertManager @Inject constructor(
    private val audioPriorityManager: AudioPriorityManager
) {
    fun emitAlert(
        dedupKey: String,
        message: String,
        priority: AudioPriority,
        expiresAfterMs: Long = defaultExpiryFor(priority),
        sessionGeneration: Long = 0L,
        hazardId: String? = null,
        utteranceId: String? = null,
        validityCheck: (() -> Boolean)? = null,
        onDelivery: ((Boolean) -> Unit)? = null
    ): Boolean {
        if (message.isBlank()) {
            onDelivery?.invoke(false)
            return false
        }
        val event = GuidanceEvent(
            id = UUID.randomUUID().toString(),
            dedupKey = dedupKey,
            message = message,
            priority = priority,
            createdAtElapsedMs = SystemClock.elapsedRealtime(),
            expiresAfterMs = expiresAfterMs,
            interruptLowerPriority = priority.level <= AudioPriority.P1_OBSTACLE_WARNING.level,
            sessionGeneration = sessionGeneration,
            hazardId = hazardId,
            utteranceId = utteranceId,
            validityCheck = validityCheck,
            onDelivery = onDelivery
        )
        return audioPriorityManager.submit(event)
    }

    fun cancelPendingHazards(sessionGeneration: Long) {
        audioPriorityManager.cancelPendingHazards(sessionGeneration)
    }

    fun clearAll() {
        audioPriorityManager.clearAll()
    }

    private fun defaultExpiryFor(priority: AudioPriority): Long = when (priority) {
        AudioPriority.P0_CRITICAL -> 2_500L
        AudioPriority.P1_OBSTACLE_WARNING -> 3_500L
        AudioPriority.P2_NAVIGATION -> 10_000L
        AudioPriority.P3_VOICE_RESPONSE -> 4_000L
        AudioPriority.P4_STATUS -> 6_000L
    }
}
