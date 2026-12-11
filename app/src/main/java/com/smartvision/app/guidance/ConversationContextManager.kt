package com.smartvision.app.guidance

import android.os.SystemClock
import com.smartvision.app.domain.models.VoiceIntent
import com.smartvision.app.domain.models.VoiceIntentType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

data class ConversationContextState(
    val activeDestination: String? = null,
    val awaitingDestinationConfirmation: Boolean = false,
    val lastSpokenHazard: String? = null,
    val lastSpokenResponse: String? = null,
    val lastUpdatedElapsedMs: Long = 0L
)

/**
 * Multi-turn Contextual Conversation Manager for hands-free dialogues:
 * - Preserves pending or recently mentioned destination across turns
 * - Resolves contextual follow-ups ("open it in Google Maps", "repeat that", "yes/no/cancel")
 * - Expires stale turn context automatically after 60 seconds
 */
@Singleton
class ConversationContextManager @Inject constructor() {

    private val _state = MutableStateFlow(ConversationContextState())
    val state: StateFlow<ConversationContextState> = _state.asStateFlow()

    fun recordDestinationFocus(destination: String, awaitingConfirmation: Boolean, nowElapsedMs: Long = SystemClock.elapsedRealtime()) {
        _state.value = _state.value.copy(
            activeDestination = destination,
            awaitingDestinationConfirmation = awaitingConfirmation,
            lastUpdatedElapsedMs = nowElapsedMs
        )
    }

    fun clearDestinationConfirmation(nowElapsedMs: Long = SystemClock.elapsedRealtime()) {
        _state.value = _state.value.copy(
            awaitingDestinationConfirmation = false,
            lastUpdatedElapsedMs = nowElapsedMs
        )
    }

    fun recordHazard(spokenMessage: String, nowElapsedMs: Long = SystemClock.elapsedRealtime()) {
        _state.value = _state.value.copy(
            lastSpokenHazard = spokenMessage,
            lastUpdatedElapsedMs = nowElapsedMs
        )
    }

    fun recordAssistantResponse(spokenMessage: String, nowElapsedMs: Long = SystemClock.elapsedRealtime()) {
        _state.value = _state.value.copy(
            lastSpokenResponse = spokenMessage,
            lastUpdatedElapsedMs = nowElapsedMs
        )
    }

    fun resolveWithContext(parsed: VoiceIntent, nowElapsedMs: Long = SystemClock.elapsedRealtime()): VoiceIntent {
        val ctx = _state.value
        val fresh = ctx.lastUpdatedElapsedMs > 0L && (nowElapsedMs - ctx.lastUpdatedElapsedMs) <= CONTEXT_TTL_MS
        if (!fresh) {
            return parsed
        }

        val norm = parsed.rawTranscript.trim().lowercase()
        return when {
            parsed.intent == VoiceIntentType.OPEN_GOOGLE_MAPS && parsed.destination.isNullOrBlank() && !ctx.activeDestination.isNullOrBlank() ->
                parsed.copy(
                    destination = ctx.activeDestination,
                    slots = parsed.slots + ("context_resolved" to "activeDestination")
                )

            parsed.intent == VoiceIntentType.START_NAVIGATION && parsed.destination.isNullOrBlank() && !ctx.activeDestination.isNullOrBlank() ->
                parsed.copy(
                    destination = ctx.activeDestination,
                    slots = parsed.slots + ("context_resolved" to "activeDestination")
                )

            parsed.intent == VoiceIntentType.UNKNOWN && (norm.contains("more details") || norm.contains("explain") || norm == "what") && !ctx.lastSpokenHazard.isNullOrBlank() ->
                parsed.copy(
                    intent = VoiceIntentType.WHAT_IS_AHEAD,
                    slots = mapOf("context_resolved" to "lastSpokenHazard")
                )

            else -> parsed
        }
    }

    companion object {
        private const val CONTEXT_TTL_MS = 60_000L
    }
}
