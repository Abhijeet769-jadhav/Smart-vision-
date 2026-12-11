package com.smartvision.app.domain.models

/**
 * Audio priority model:
 * P0: Critical proximity warning or essential assistance failure
 * P1: Important obstacle warning
 * P2: Immediate navigation instruction
 * P3: General object awareness
 * P4: Status and informational messages
 */
enum class AudioPriority(val level: Int) {
    P0_CRITICAL(0),
    P1_OBSTACLE_WARNING(1),
    P2_NAVIGATION(2),
    P3_OBJECT_AWARENESS(3),
    P4_STATUS(4)
}

data class GuidanceEvent(
    val id: String,
    val dedupKey: String,
    val message: String,
    val priority: AudioPriority,
    val createdAtElapsedMs: Long,
    val expiresAfterMs: Long = 4_000L,
    val interruptLowerPriority: Boolean = priority.level <= AudioPriority.P1_OBSTACLE_WARNING.level
)

enum class VoiceIntentType {
    START_WALKING_ASSISTANCE,
    STOP_WALKING_ASSISTANCE,
    START_NAVIGATION,
    OPEN_GOOGLE_MAPS,
    WHERE_AM_I,
    REPEAT_INSTRUCTION,
    HOW_FAR_DESTINATION,
    WHAT_IS_AHEAD,
    STOP_NAVIGATION,
    CONFIRM_YES,
    CONFIRM_NO,
    CANCEL,
    CONNECT_GLASSES,
    CHECK_DEVICE_STATUS,
    CHECK_BATTERY,
    SET_PROFILE,
    READ_PERFORMANCE,
    HELP,
    UNKNOWN
}

data class VoiceIntent(
    val intent: VoiceIntentType,
    val destination: String? = null,
    val rawTranscript: String = "",
    val slots: Map<String, String> = emptyMap(),
    val confidence: Float = 1.0f,
    val parserSource: String = "rule"
)

data class AudioDeviceStatus(
    val bluetoothConnected: Boolean = false,
    val deviceName: String? = null,
    val hasOutputRoute: Boolean = false,
    val hasUsableMicrophone: Boolean = false,
    val activeRouteLabel: String = "Phone Speaker / Mic",
    val scoActive: Boolean = false,
    val ttsReady: Boolean = false,
    val errorMessage: String? = null
)
