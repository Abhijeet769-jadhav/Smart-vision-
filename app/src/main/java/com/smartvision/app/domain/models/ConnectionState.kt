package com.smartvision.app.domain.models

/**
 * Explicit operational states for hardware and sensor streams.
 */
enum class ConnectionState(val displayName: String, val isOperational: Boolean) {
    DISCONNECTED("Not Connected", false),
    CONNECTING("Connecting", false),
    LIVE("Connected", true),
    STALE("Stale Data", false),
    DEGRADED("Degraded", true),
    ERROR("Connection Lost", false)
}

enum class DataProvenance {
    REAL_HARDWARE,
    PHONE_SENSOR,
    UNAVAILABLE
}
