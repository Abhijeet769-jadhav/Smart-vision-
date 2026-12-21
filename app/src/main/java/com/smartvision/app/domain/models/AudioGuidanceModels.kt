package com.smartvision.app.domain.models

/**
 * Audio priority model:
 * P0: Immediate danger and critical stop warnings
 * P1: Important obstacle and hardware failure warnings
 * P2: Navigation-related SmartVision announcements
 * P3: Voice command responses
 * P4: General status messages
 */
enum class AudioPriority(val level: Int) {
    P0_CRITICAL(0),
    P1_OBSTACLE_WARNING(1),
    P2_NAVIGATION(2),
    P3_VOICE_RESPONSE(3),
    P4_STATUS(4)
}

enum class SessionState(val label: String) {
    STOPPED("Stopped"),
    STARTING("Starting"),
    ACTIVE("Active"),
    DEGRADED("Degraded"),
    STOPPING("Stopping")
}

data class GuidanceEvent(
    val id: String,
    val dedupKey: String,
    val message: String,
    val priority: AudioPriority,
    val createdAtElapsedMs: Long,
    val expiresAfterMs: Long = 4_000L,
    val interruptLowerPriority: Boolean = priority.level <= AudioPriority.P1_OBSTACLE_WARNING.level,
    val sessionGeneration: Long = 0L,
    val hazardId: String? = null,
    val isCriticalPersistent: Boolean = false,
    val utteranceId: String? = null,
    val validityCheck: (() -> Boolean)? = null,
    val onDelivery: ((Boolean) -> Unit)? = null
)

enum class VoiceIntentType {
    START_ASSISTANCE,
    STOP_ASSISTANCE,
    NAVIGATE_TO,
    CONNECT_GLASSES,
    DISCONNECT_GLASSES,
    CONNECT_EARBUDS,
    DISCONNECT_EARBUDS,
    VOLUME_UP,
    VOLUME_DOWN,
    REPEAT_LAST_ALERT,
    CONNECTION_STATUS,
    CANCEL,
    UNKNOWN
}

data class VoiceIntent(
    val intent: VoiceIntentType,
    val destination: String? = null,
    val rawTranscript: String = ""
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
