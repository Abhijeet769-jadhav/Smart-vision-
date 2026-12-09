package com.smartvision.app.domain.models

/**
 * Explicit operational states required by the SmartVision implementation contract.
 * Simulated inputs must never masquerade as LIVE hardware inputs.
 */
enum class ConnectionState(val displayName: String, val isOperational: Boolean) {
    DISCONNECTED("Not Connected", false),
    CONNECTING("Connecting", false),
    LIVE("Live Hardware", true),
    STALE("Stale Data", false),
    DEGRADED("Degraded", true),
    SIMULATED("Simulated", true),
    ERROR("Error", false)
}

enum class DataProvenance {
    REAL_HARDWARE,
    PHONE_SENSOR,
    SIMULATED,
    UNAVAILABLE
}
