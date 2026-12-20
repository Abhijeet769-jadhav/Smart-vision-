package com.smartvision.app.hardwarelab

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bounded engineering trace entry explaining a perception, fusion, hazard, or speech decision.
 * Minimal release logging: entries stay in-memory inside this capped ring buffer unless exported.
 */
data class DecisionTraceEntry(
    val sessionId: String,
    val frameId: Long?,
    val acquisitionId: Long?,
    val trackId: Int?,
    val hazardId: String?,
    val utteranceId: String?,
    val sourceType: String,
    val monotonicElapsedMs: Long,
    val sourceTimestampMs: Long?,
    val confidence: Float?,
    val validityProvenance: String,
    val associationReason: String,
    val riskBefore: String,
    val riskAfter: String,
    val suppressionReason: String?,
    val queueAgeMs: Long?,
    val outputMessage: String?
)

@Singleton
class DecisionTraceBuffer @Inject constructor() {
    private val maxEntries = 200
    private val buffer = ArrayDeque<DecisionTraceEntry>(maxEntries)
    private val _recentEntries = MutableStateFlow<List<DecisionTraceEntry>>(emptyList())
    val recentEntries: StateFlow<List<DecisionTraceEntry>> = _recentEntries.asStateFlow()

    @Synchronized
    fun record(entry: DecisionTraceEntry) {
        if (buffer.size >= maxEntries) {
            buffer.removeFirst()
        }
        buffer.addLast(entry)
        _recentEntries.value = buffer.toList()
    }

    @Synchronized
    fun snapshot(): List<DecisionTraceEntry> = buffer.toList()

    @Synchronized
    fun clear() {
        buffer.clear()
        _recentEntries.value = emptyList()
    }

    fun formatCompact(limit: Int = 12): String {
        val entries = snapshot().takeLast(limit)
        if (entries.isEmpty()) return "No trace events recorded."
        return entries.joinToString("\n") { e ->
            val sup = e.suppressionReason?.let { " [sup=$it]" } ?: ""
            val msg = e.outputMessage?.let { " -> \"$it\"" } ?: ""
            "t=${e.monotonicElapsedMs} ${e.sourceType} h=${e.hazardId ?: "-"} ${e.riskBefore}->${e.riskAfter} (${e.associationReason})$sup$msg"
        }
    }
}
