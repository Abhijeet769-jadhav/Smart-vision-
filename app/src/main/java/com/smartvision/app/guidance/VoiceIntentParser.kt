package com.smartvision.app.guidance

import com.smartvision.app.domain.models.VoiceIntent
import com.smartvision.app.domain.models.VoiceIntentType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Deterministic offline voice command parser without external LLMs.
 * Supports required English commands and isolates phrase dictionaries for future Hindi/Marathi support.
 */
@Singleton
class VoiceIntentParser @Inject constructor() {

    fun parse(rawTranscript: String, languageCode: String = "en"): VoiceIntent {
        val normalized = rawTranscript.trim()
            .lowercase()
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (normalized.isEmpty()) {
            return VoiceIntent(VoiceIntentType.UNKNOWN, rawTranscript = rawTranscript)
        }

        // Exact / confirmation intents first
        if (normalized in setOf("yes", "yeah", "confirm", "start route", "proceed", "ok", "okay")) {
            return VoiceIntent(VoiceIntentType.CONFIRM_YES, rawTranscript = rawTranscript)
        }
        if (normalized in setOf("no", "nope", "wrong", "decline")) {
            return VoiceIntent(VoiceIntentType.CONFIRM_NO, rawTranscript = rawTranscript)
        }
        if (normalized == "cancel" || normalized.startsWith("cancel ")) {
            return VoiceIntent(VoiceIntentType.CANCEL, rawTranscript = rawTranscript)
        }

        // Walking assistance
        if (normalized.contains("stop walking") || normalized.contains("stop assistance")) {
            return VoiceIntent(VoiceIntentType.STOP_WALKING_ASSISTANCE, rawTranscript = rawTranscript)
        }
        if (normalized.contains("start walking") || normalized.contains("walking assistance")) {
            return VoiceIntent(VoiceIntentType.START_WALKING_ASSISTANCE, rawTranscript = rawTranscript)
        }

        // Stop navigation
        if (normalized.contains("stop navigation") || normalized.contains("end navigation")) {
            return VoiceIntent(VoiceIntentType.STOP_NAVIGATION, rawTranscript = rawTranscript)
        }

        // Navigation with destination extraction
        val navPrefixes = listOf(
            "take me to ",
            "navigate to ",
            "i want to go to ",
            "go to ",
            "walk to ",
            "directions to "
        )
        for (prefix in navPrefixes) {
            val idx = normalized.indexOf(prefix)
            if (idx >= 0) {
                val dest = normalized.substring(idx + prefix.length).trim()
                if (dest.isNotEmpty()) {
                    return VoiceIntent(
                        intent = VoiceIntentType.START_NAVIGATION,
                        destination = dest.replaceFirstChar { it.uppercase() },
                        rawTranscript = rawTranscript
                    )
                }
            }
        }
        if (normalized.contains("start navigation")) {
            return VoiceIntent(VoiceIntentType.START_NAVIGATION, destination = null, rawTranscript = rawTranscript)
        }

        // Informational & status queries
        if (normalized.contains("where am i") || normalized.contains("my location")) {
            return VoiceIntent(VoiceIntentType.WHERE_AM_I, rawTranscript = rawTranscript)
        }
        if (normalized.contains("repeat instruction") || normalized == "repeat") {
            return VoiceIntent(VoiceIntentType.REPEAT_INSTRUCTION, rawTranscript = rawTranscript)
        }
        if (normalized.contains("how far") || normalized.contains("remaining distance")) {
            return VoiceIntent(VoiceIntentType.HOW_FAR_DESTINATION, rawTranscript = rawTranscript)
        }
        if (normalized.contains("what is ahead") || normalized.contains("whats ahead") || normalized.contains("what ahead")) {
            return VoiceIntent(VoiceIntentType.WHAT_IS_AHEAD, rawTranscript = rawTranscript)
        }
        if (normalized.contains("connect glasses") || normalized.contains("connect smart glasses")) {
            return VoiceIntent(VoiceIntentType.CONNECT_GLASSES, rawTranscript = rawTranscript)
        }
        if (normalized.contains("check battery") || normalized.contains("battery status")) {
            return VoiceIntent(VoiceIntentType.CHECK_BATTERY, rawTranscript = rawTranscript)
        }
        if (normalized.contains("device status") || normalized.contains("check status")) {
            return VoiceIntent(VoiceIntentType.CHECK_DEVICE_STATUS, rawTranscript = rawTranscript)
        }

        return VoiceIntent(VoiceIntentType.UNKNOWN, rawTranscript = rawTranscript)
    }

    companion object {
        val SUPPORTED_EXAMPLES = listOf(
            "Start walking assistance",
            "Stop walking assistance",
            "Take me to College Library",
            "Navigate to Main Gate",
            "I want to go to Bus Stop",
            "Where am I?",
            "Repeat instruction",
            "How far is my destination?",
            "What is ahead?",
            "Stop navigation",
            "Connect glasses",
            "Check device status",
            "Check battery",
            "Yes / No / Cancel"
        )
    }
}
