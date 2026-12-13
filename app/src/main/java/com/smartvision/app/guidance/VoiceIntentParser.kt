package com.smartvision.app.guidance

import com.smartvision.app.domain.models.VoiceIntent
import com.smartvision.app.domain.models.VoiceIntentType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Lightweight deterministic command parser supporting SmartVision's essential voice commands.
 */
@Singleton
class VoiceIntentParser @Inject constructor() {

    fun parse(rawTranscript: String): VoiceIntent {
        val cleaned = rawTranscript.trim()
            .lowercase()
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .removePrefix("hey smart glasses")
            .trim()

        if (cleaned.isEmpty()) {
            return VoiceIntent(VoiceIntentType.UNKNOWN, rawTranscript = rawTranscript)
        }

        if (cleaned == "cancel" || cleaned.startsWith("cancel ")) {
            return VoiceIntent(VoiceIntentType.CANCEL, rawTranscript = rawTranscript)
        }

        if (cleaned.contains("stop assistance") || cleaned.contains("stop walking")) {
            return VoiceIntent(VoiceIntentType.STOP_ASSISTANCE, rawTranscript = rawTranscript)
        }
        if (cleaned.contains("start assistance") || cleaned.contains("start walking") || cleaned == "assist") {
            return VoiceIntent(VoiceIntentType.START_ASSISTANCE, rawTranscript = rawTranscript)
        }

        if (cleaned.contains("disconnect glasses") || cleaned.contains("disconnect smart glasses")) {
            return VoiceIntent(VoiceIntentType.DISCONNECT_GLASSES, rawTranscript = rawTranscript)
        }
        if (cleaned.contains("connect glasses") || cleaned.contains("connect smart glasses")) {
            return VoiceIntent(VoiceIntentType.CONNECT_GLASSES, rawTranscript = rawTranscript)
        }

        if (cleaned.contains("disconnect earbuds") || cleaned.contains("disconnect bluetooth") || cleaned.contains("disconnect headphones")) {
            return VoiceIntent(VoiceIntentType.DISCONNECT_EARBUDS, rawTranscript = rawTranscript)
        }
        if (cleaned.contains("connect earbuds") || cleaned.contains("connect bluetooth") || cleaned.contains("connect headphones")) {
            return VoiceIntent(VoiceIntentType.CONNECT_EARBUDS, rawTranscript = rawTranscript)
        }

        if (cleaned.contains("volume up") || cleaned.contains("louder") || cleaned.contains("increase volume")) {
            return VoiceIntent(VoiceIntentType.VOLUME_UP, rawTranscript = rawTranscript)
        }
        if (cleaned.contains("volume down") || cleaned.contains("quieter") || cleaned.contains("decrease volume")) {
            return VoiceIntent(VoiceIntentType.VOLUME_DOWN, rawTranscript = rawTranscript)
        }

        if (cleaned.contains("repeat last alert") || cleaned == "repeat" || cleaned.contains("repeat alert") || cleaned.contains("repeat instruction")) {
            return VoiceIntent(VoiceIntentType.REPEAT_LAST_ALERT, rawTranscript = rawTranscript)
        }

        if (cleaned.contains("connection status") || cleaned.contains("device status") || cleaned == "status") {
            return VoiceIntent(VoiceIntentType.CONNECTION_STATUS, rawTranscript = rawTranscript)
        }

        val navPrefixes = listOf(
            "navigate to ",
            "take me to ",
            "go to ",
            "walk to ",
            "open google maps to ",
            "directions to "
        )
        for (prefix in navPrefixes) {
            val idx = cleaned.indexOf(prefix)
            if (idx >= 0) {
                val dest = cleaned.substring(idx + prefix.length).trim()
                if (dest.isNotEmpty()) {
                    return VoiceIntent(
                        intent = VoiceIntentType.NAVIGATE_TO,
                        destination = dest.replaceFirstChar { it.uppercase() },
                        rawTranscript = rawTranscript
                    )
                }
            }
        }
        if (cleaned == "navigate" || cleaned.contains("open google maps")) {
            return VoiceIntent(VoiceIntentType.NAVIGATE_TO, destination = null, rawTranscript = rawTranscript)
        }

        return VoiceIntent(VoiceIntentType.UNKNOWN, rawTranscript = rawTranscript)
    }
}
