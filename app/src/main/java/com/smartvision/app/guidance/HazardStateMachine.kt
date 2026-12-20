package com.smartvision.app.guidance

import com.smartvision.app.domain.models.AudioPriority
import com.smartvision.app.domain.models.ObstacleHazard
import com.smartvision.app.domain.models.ObstacleRiskLevel
import com.smartvision.app.domain.models.RelativeDirection
import kotlin.math.abs

enum class HazardLifecycle {
    NEW,
    PERSISTING,
    ESCALATING,
    CLEARED,
    INVALIDATED
}

data class HazardDecisionOutcome(
    val hazardId: String,
    val lifecycle: HazardLifecycle,
    val shouldSpeak: Boolean,
    val suppressionReason: String?,
    val spokenMessage: String,
    val priority: AudioPriority
)

/**
 * Calm, event-based walking guidance policy with bounded hazard memory.
 * - Suppresses unchanged noncritical repeats indefinitely (even across wording changes,
 *   distance jitter, and ByteTrack ID churn).
 * - Suppresses routine awareness of stationary side obstacles when the user is still.
 * - Allows immediate speech for new critical hazards, escalations, and bounded
 *   persistent critical re-warnings.
 * - Expires cleared/invalidated hazards without asserting that the path is clear.
 */
class HazardStateMachine(
    private val maxEntries: Int = 16,
    private val matchWindowMs: Long = 4_000L,
    private val distanceJitterBandMm: Int = 350,
    private val clearFramesRequired: Int = 3,
    private val persistentCriticalIntervalMs: Long = 3_000L
) {
    private data class HazardMemoryEntry(
        val hazardId: String,
        var direction: RelativeDirection?,
        var label: String?,
        var lastTrackId: Int?,
        var lastDistanceMm: Int?,
        var currentRisk: ObstacleRiskLevel,
        var lastAnnouncedRisk: ObstacleRiskLevel?,
        var lastAnnouncedDistanceMm: Int?,
        var lastAnnouncedAtMs: Long,
        var lastSeenAtMs: Long,
        var consecutiveMissedFrames: Int = 0
    )

    private val entries = LinkedHashMap<String, HazardMemoryEntry>()
    private var nextId = 1L

    @Synchronized
    fun reset() {
        entries.clear()
        nextId = 1L
    }

    @Synchronized
    fun invalidateAll(): List<String> {
        val ids = entries.keys.toList()
        entries.clear()
        return ids
    }

    @Synchronized
    fun activeHazardIds(): Set<String> = entries.keys.toSet()

    @Synchronized
    fun evaluate(
        hazard: ObstacleHazard?,
        nowElapsedMs: Long,
        tofIsFresh: Boolean
    ): HazardDecisionOutcome? {
        // Expire entries that disappeared across fresh valid frames (never claim path is clear)
        val matchedKey: String? = if (hazard != null) findMatchingKey(hazard, nowElapsedMs) else null
        val toRemove = mutableListOf<String>()
        for ((key, entry) in entries) {
            if (key == matchedKey) {
                entry.consecutiveMissedFrames = 0
            } else if (tofIsFresh) {
                entry.consecutiveMissedFrames++
                if (entry.consecutiveMissedFrames >= clearFramesRequired) {
                    toRemove.add(key)
                }
            } else if ((nowElapsedMs - entry.lastSeenAtMs) > matchWindowMs) {
                toRemove.add(key)
            }
        }
        toRemove.forEach { entries.remove(it) }

        if (hazard == null || hazard.riskLevel == ObstacleRiskLevel.NONE) {
            return null
        }

        // Enforce bounded memory size
        while (entries.size >= maxEntries && matchedKey == null) {
            val oldest = entries.keys.firstOrNull() ?: break
            entries.remove(oldest)
        }

        val entry = if (matchedKey != null) {
            entries[matchedKey]!!
        } else {
            val newId = "hz_${nextId++}"
            HazardMemoryEntry(
                hazardId = newId,
                direction = hazard.direction,
                label = hazard.objectLabel,
                lastTrackId = hazard.trackId,
                lastDistanceMm = hazard.distanceMm,
                currentRisk = hazard.riskLevel,
                lastAnnouncedRisk = null,
                lastAnnouncedDistanceMm = null,
                lastAnnouncedAtMs = 0L,
                lastSeenAtMs = nowElapsedMs
            ).also { entries[newId] = it }
        }

        val prevRisk = entry.currentRisk
        entry.direction = hazard.direction
        entry.label = hazard.objectLabel ?: entry.label
        entry.lastTrackId = hazard.trackId ?: entry.lastTrackId
        entry.lastDistanceMm = hazard.distanceMm
        entry.currentRisk = hazard.riskLevel
        entry.lastSeenAtMs = nowElapsedMs

        val isNew = matchedKey == null
        val isEscalating = !isNew && isRiskHigher(hazard.riskLevel, prevRisk)
        val approachedSignificantly = entry.lastAnnouncedDistanceMm != null &&
            hazard.distanceMm != null &&
            (entry.lastAnnouncedDistanceMm!! - hazard.distanceMm) >= distanceJitterBandMm

        // Irrelevant stationary side object at AWARENESS level stays silent
        if (hazard.riskLevel == ObstacleRiskLevel.AWARENESS && !hazard.isCorridorRelevant) {
            return HazardDecisionOutcome(
                hazardId = entry.hazardId,
                lifecycle = if (isNew) HazardLifecycle.NEW else HazardLifecycle.PERSISTING,
                shouldSpeak = false,
                suppressionReason = "irrelevant_side_awareness",
                spokenMessage = hazard.spokenMessage,
                priority = hazard.priority
            )
        }

        val elapsedSinceAnnounce = nowElapsedMs - entry.lastAnnouncedAtMs
        return when {
            hazard.riskLevel == ObstacleRiskLevel.CRITICAL -> {
                val shouldSpeak = entry.lastAnnouncedRisk != ObstacleRiskLevel.CRITICAL ||
                    isNew ||
                    elapsedSinceAnnounce >= persistentCriticalIntervalMs
                if (shouldSpeak) {
                    entry.lastAnnouncedRisk = hazard.riskLevel
                    entry.lastAnnouncedDistanceMm = hazard.distanceMm
                    entry.lastAnnouncedAtMs = nowElapsedMs
                    HazardDecisionOutcome(
                        hazardId = entry.hazardId,
                        lifecycle = if (isNew) HazardLifecycle.NEW else if (isEscalating) HazardLifecycle.ESCALATING else HazardLifecycle.PERSISTING,
                        shouldSpeak = true,
                        suppressionReason = null,
                        spokenMessage = hazard.spokenMessage,
                        priority = AudioPriority.P0_CRITICAL
                    )
                } else {
                    HazardDecisionOutcome(
                        hazardId = entry.hazardId,
                        lifecycle = HazardLifecycle.PERSISTING,
                        shouldSpeak = false,
                        suppressionReason = "critical_re_warn_interval",
                        spokenMessage = hazard.spokenMessage,
                        priority = AudioPriority.P0_CRITICAL
                    )
                }
            }
            entry.lastAnnouncedRisk == null -> {
                entry.lastAnnouncedRisk = hazard.riskLevel
                entry.lastAnnouncedDistanceMm = hazard.distanceMm
                entry.lastAnnouncedAtMs = nowElapsedMs
                HazardDecisionOutcome(
                    hazardId = entry.hazardId,
                    lifecycle = HazardLifecycle.NEW,
                    shouldSpeak = true,
                    suppressionReason = null,
                    spokenMessage = hazard.spokenMessage,
                    priority = hazard.priority
                )
            }
            isEscalating || (approachedSignificantly && isRiskAtLeast(hazard.riskLevel, entry.lastAnnouncedRisk!!)) -> {
                entry.lastAnnouncedRisk = hazard.riskLevel
                entry.lastAnnouncedDistanceMm = hazard.distanceMm
                entry.lastAnnouncedAtMs = nowElapsedMs
                HazardDecisionOutcome(
                    hazardId = entry.hazardId,
                    lifecycle = HazardLifecycle.ESCALATING,
                    shouldSpeak = true,
                    suppressionReason = null,
                    spokenMessage = hazard.spokenMessage,
                    priority = hazard.priority
                )
            }
            else -> {
                // Suppress persisting unchanged noncritical hazard indefinitely (no 6s/8s loop)
                HazardDecisionOutcome(
                    hazardId = entry.hazardId,
                    lifecycle = HazardLifecycle.PERSISTING,
                    shouldSpeak = false,
                    suppressionReason = "persisting_unchanged",
                    spokenMessage = hazard.spokenMessage,
                    priority = hazard.priority
                )
            }
        }
    }

    private fun findMatchingKey(hazard: ObstacleHazard, nowElapsedMs: Long): String? {
        return entries.entries.firstOrNull { (_, e) ->
            val recent = (nowElapsedMs - e.lastSeenAtMs) <= matchWindowMs
            val sameDir = e.direction == hazard.direction
            val labelCompat = e.label == null || hazard.objectLabel == null || e.label == hazard.objectLabel
            val distCompat = e.lastDistanceMm == null || hazard.distanceMm == null ||
                abs(e.lastDistanceMm!! - hazard.distanceMm) <= distanceJitterBandMm * 2
            recent && sameDir && labelCompat && distCompat
        }?.key
    }

    private fun isRiskHigher(a: ObstacleRiskLevel, b: ObstacleRiskLevel): Boolean =
        riskRank(a) > riskRank(b)

    private fun isRiskAtLeast(a: ObstacleRiskLevel, b: ObstacleRiskLevel): Boolean =
        riskRank(a) >= riskRank(b)

    private fun riskRank(r: ObstacleRiskLevel): Int = when (r) {
        ObstacleRiskLevel.NONE -> 0
        ObstacleRiskLevel.AWARENESS -> 1
        ObstacleRiskLevel.WARNING -> 2
        ObstacleRiskLevel.CRITICAL -> 3
    }
}
