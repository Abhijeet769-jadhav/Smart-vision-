package com.smartvision.app.guidance

import com.smartvision.app.domain.models.VoiceIntent
import com.smartvision.app.domain.models.VoiceIntentType
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.min

/**
 * Offline Hybrid NLP command parser (no external cloud LLM):
 * 1. Layer 1: Deterministic exact/prefix rules & entity slot extraction.
 * 2. Layer 2: Normalized fuzzy token similarity matching against canonical templates
 *    to handle natural phrasing variants and minor offline ASR typos.
 */
@Singleton
class VoiceIntentParser @Inject constructor() {

    private data class CanonicalTemplate(
        val phrase: String,
        val intent: VoiceIntentType,
        val slots: Map<String, String> = emptyMap()
    )

    private val fuzzyTemplates = listOf(
        CanonicalTemplate("start walking assistance", VoiceIntentType.START_WALKING_ASSISTANCE),
        CanonicalTemplate("begin obstacle monitoring", VoiceIntentType.START_WALKING_ASSISTANCE),
        CanonicalTemplate("stop walking assistance", VoiceIntentType.STOP_WALKING_ASSISTANCE),
        CanonicalTemplate("end obstacle monitoring", VoiceIntentType.STOP_WALKING_ASSISTANCE),
        CanonicalTemplate("open google maps", VoiceIntentType.OPEN_GOOGLE_MAPS),
        CanonicalTemplate("launch google maps", VoiceIntentType.OPEN_GOOGLE_MAPS),
        CanonicalTemplate("where am i", VoiceIntentType.WHERE_AM_I),
        CanonicalTemplate("my current location", VoiceIntentType.WHERE_AM_I),
        CanonicalTemplate("repeat instruction", VoiceIntentType.REPEAT_INSTRUCTION),
        CanonicalTemplate("repeat last warning", VoiceIntentType.REPEAT_INSTRUCTION),
        CanonicalTemplate("how far is my destination", VoiceIntentType.HOW_FAR_DESTINATION),
        CanonicalTemplate("what is ahead", VoiceIntentType.WHAT_IS_AHEAD),
        CanonicalTemplate("anything in front", VoiceIntentType.WHAT_IS_AHEAD),
        CanonicalTemplate("stop navigation", VoiceIntentType.STOP_NAVIGATION),
        CanonicalTemplate("connect glasses", VoiceIntentType.CONNECT_GLASSES),
        CanonicalTemplate("check device status", VoiceIntentType.CHECK_DEVICE_STATUS),
        CanonicalTemplate("check battery", VoiceIntentType.CHECK_BATTERY),
        CanonicalTemplate("performance status", VoiceIntentType.READ_PERFORMANCE),
        CanonicalTemplate("thermal status", VoiceIntentType.READ_PERFORMANCE),
        CanonicalTemplate("switch to lite mode", VoiceIntentType.SET_PROFILE, mapOf("profile" to "LITE")),
        CanonicalTemplate("switch to balanced mode", VoiceIntentType.SET_PROFILE, mapOf("profile" to "BALANCED")),
        CanonicalTemplate("switch to performance mode", VoiceIntentType.SET_PROFILE, mapOf("profile" to "PERFORMANCE")),
        CanonicalTemplate("switch to auto mode", VoiceIntentType.SET_PROFILE, mapOf("profile" to "AUTO")),
        CanonicalTemplate("help commands", VoiceIntentType.HELP)
    )

    fun parse(rawTranscript: String, languageCode: String = "en"): VoiceIntent {
        val cleaned = rawTranscript.trim()
            .lowercase()
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            // Strip optional wake-word prefix if ASR captured the full utterance together
            .removePrefix("hey smart glasses")
            .trim()

        if (cleaned.isEmpty()) {
            return VoiceIntent(VoiceIntentType.UNKNOWN, rawTranscript = rawTranscript, confidence = 0f, parserSource = "empty")
        }

        // Layer 1: Deterministic exact & prefix slot extraction
        if (cleaned in setOf("yes", "yeah", "confirm", "start route", "proceed", "ok", "okay")) {
            return VoiceIntent(VoiceIntentType.CONFIRM_YES, rawTranscript = rawTranscript)
        }
        if (cleaned in setOf("no", "nope", "wrong", "decline")) {
            return VoiceIntent(VoiceIntentType.CONFIRM_NO, rawTranscript = rawTranscript)
        }
        if (cleaned == "cancel" || cleaned.startsWith("cancel ")) {
            return VoiceIntent(VoiceIntentType.CANCEL, rawTranscript = rawTranscript)
        }
        if (cleaned == "help" || cleaned.contains("what can you say") || cleaned.contains("list commands")) {
            return VoiceIntent(VoiceIntentType.HELP, rawTranscript = rawTranscript)
        }

        // Profile controls
        parseProfileCommand(cleaned, rawTranscript)?.let { return it }

        if (cleaned.contains("thermal") || cleaned.contains("performance") || cleaned.contains("ram status")) {
            return VoiceIntent(VoiceIntentType.READ_PERFORMANCE, rawTranscript = rawTranscript)
        }

        // Walking assistance
        if (cleaned.contains("stop walking") || cleaned.contains("stop assistance")) {
            return VoiceIntent(VoiceIntentType.STOP_WALKING_ASSISTANCE, rawTranscript = rawTranscript)
        }
        if (cleaned.contains("start walking") || cleaned.contains("walking assistance")) {
            return VoiceIntent(VoiceIntentType.START_WALKING_ASSISTANCE, rawTranscript = rawTranscript)
        }

        // Google Maps Android Intent explicit commands
        val mapsPrefixes = listOf(
            "open google maps to ",
            "launch google maps to ",
            "open maps to ",
            "navigate in google maps to ",
            "walk in google maps to "
        )
        for (prefix in mapsPrefixes) {
            val idx = cleaned.indexOf(prefix)
            if (idx >= 0) {
                val dest = cleaned.substring(idx + prefix.length).trim()
                if (dest.isNotEmpty()) {
                    return VoiceIntent(
                        intent = VoiceIntentType.OPEN_GOOGLE_MAPS,
                        destination = dest.replaceFirstChar { it.uppercase() },
                        rawTranscript = rawTranscript
                    )
                }
            }
        }
        if (cleaned.contains("open google maps") || cleaned.contains("launch google maps") || cleaned == "open maps") {
            return VoiceIntent(VoiceIntentType.OPEN_GOOGLE_MAPS, destination = null, rawTranscript = rawTranscript)
        }

        // Stop navigation
        if (cleaned.contains("stop navigation") || cleaned.contains("end navigation")) {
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
            val idx = cleaned.indexOf(prefix)
            if (idx >= 0) {
                val dest = cleaned.substring(idx + prefix.length).trim()
                if (dest.isNotEmpty()) {
                    return VoiceIntent(
                        intent = VoiceIntentType.START_NAVIGATION,
                        destination = dest.replaceFirstChar { it.uppercase() },
                        rawTranscript = rawTranscript
                    )
                }
            }
        }
        if (cleaned.contains("start navigation")) {
            return VoiceIntent(VoiceIntentType.START_NAVIGATION, destination = null, rawTranscript = rawTranscript)
        }

        // Informational & status queries
        if (cleaned.contains("where am i") || cleaned.contains("my location")) {
            return VoiceIntent(VoiceIntentType.WHERE_AM_I, rawTranscript = rawTranscript)
        }
        if (cleaned.contains("repeat instruction") || cleaned == "repeat" || cleaned == "repeat that") {
            return VoiceIntent(VoiceIntentType.REPEAT_INSTRUCTION, rawTranscript = rawTranscript)
        }
        if (cleaned.contains("how far") || cleaned.contains("remaining distance")) {
            return VoiceIntent(VoiceIntentType.HOW_FAR_DESTINATION, rawTranscript = rawTranscript)
        }
        if (cleaned.contains("what is ahead") || cleaned.contains("whats ahead") || cleaned.contains("what ahead") || cleaned.contains("what is in front")) {
            return VoiceIntent(VoiceIntentType.WHAT_IS_AHEAD, rawTranscript = rawTranscript)
        }
        if (cleaned.contains("connect glasses") || cleaned.contains("connect smart glasses")) {
            return VoiceIntent(VoiceIntentType.CONNECT_GLASSES, rawTranscript = rawTranscript)
        }
        if (cleaned.contains("check battery") || cleaned.contains("battery status")) {
            return VoiceIntent(VoiceIntentType.CHECK_BATTERY, rawTranscript = rawTranscript)
        }
        if (cleaned.contains("device status") || cleaned.contains("check status")) {
            return VoiceIntent(VoiceIntentType.CHECK_DEVICE_STATUS, rawTranscript = rawTranscript)
        }

        // Layer 2: Fuzzy Hybrid NLP similarity match
        var bestTemplate: CanonicalTemplate? = null
        var bestScore = 0f
        for (tpl in fuzzyTemplates) {
            val score = tokenPhraseSimilarity(cleaned, tpl.phrase)
            if (score > bestScore) {
                bestScore = score
                bestTemplate = tpl
            }
        }
        if (bestTemplate != null && bestScore >= FUZZY_ACCEPT_THRESHOLD) {
            return VoiceIntent(
                intent = bestTemplate.intent,
                rawTranscript = rawTranscript,
                slots = bestTemplate.slots,
                confidence = bestScore,
                parserSource = "hybrid_fuzzy"
            )
        }

        return VoiceIntent(
            intent = VoiceIntentType.UNKNOWN,
            rawTranscript = rawTranscript,
            confidence = bestScore,
            parserSource = "unmatched"
        )
    }

    private fun parseProfileCommand(cleaned: String, raw: String): VoiceIntent? {
        val mentionsMode = cleaned.contains("mode") || cleaned.contains("profile")
        if (!mentionsMode) return null
        val target = when {
            cleaned.contains("lite") || cleaned.contains("light") || cleaned.contains("power saver") -> "LITE"
            cleaned.contains("balanced") -> "BALANCED"
            cleaned.contains("performance") || cleaned.contains("high detail") -> "PERFORMANCE"
            cleaned.contains("auto") -> "AUTO"
            else -> return null
        }
        return VoiceIntent(
            intent = VoiceIntentType.SET_PROFILE,
            rawTranscript = raw,
            slots = mapOf("profile" to target),
            parserSource = "rule"
        )
    }

    internal fun tokenPhraseSimilarity(input: String, template: String): Float {
        val tokensA = input.split(" ").filter { it.isNotBlank() }
        val tokensB = template.split(" ").filter { it.isNotBlank() }
        if (tokensA.isEmpty() || tokensB.isEmpty()) return 0f

        var matchedSum = 0f
        for (tb in tokensB) {
            val bestTokenMatch = tokensA.maxOfOrNull { ta ->
                val maxLen = max(ta.length, tb.length).coerceAtLeast(1)
                val dist = levenshtein(ta, tb)
                1f - (dist.toFloat() / maxLen)
            } ?: 0f
            matchedSum += bestTokenMatch
        }
        val recallB = matchedSum / tokensB.size
        val lenRatio = min(tokensA.size, tokensB.size).toFloat() / max(tokensA.size, tokensB.size).toFloat()
        return (0.75f * recallB + 0.25f * lenRatio).coerceIn(0f, 1f)
    }

    private fun levenshtein(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prevDiag = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val tmp = dp[j]
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[j] = min(min(dp[j] + 1, dp[j - 1] + 1), prevDiag + cost)
                prevDiag = tmp
            }
        }
        return dp[b.length]
    }

    companion object {
        private const val FUZZY_ACCEPT_THRESHOLD = 0.72f

        val SUPPORTED_EXAMPLES = listOf(
            "Hey Smart Glasses",
            "Start walking assistance",
            "Stop walking assistance",
            "Take me to College Library",
            "Open Google Maps to Main Gate",
            "Where am I?",
            "What is ahead?",
            "Repeat instruction",
            "How far is my destination?",
            "Stop navigation",
            "Connect glasses",
            "Check device status",
            "Switch to Lite mode",
            "Performance status",
            "Yes / No / Cancel"
        )
    }
}
