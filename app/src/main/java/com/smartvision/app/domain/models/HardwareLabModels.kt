package com.smartvision.app.domain.models

enum class ComponentTestStatus(val label: String) {
    NOT_VERIFIED("Not verified"),
    TESTING("Testing"),
    WORKING("Working"),
    CONNECTED("Connected"),
    DISCONNECTED("Disconnected"),
    UNAVAILABLE("Unavailable"),
    ERROR("Error")
}

data class ComponentTestResult(
    val componentName: String,
    val status: ComponentTestStatus,
    val details: String,
    val measuredLatencyMs: Long? = null
)

data class HardwareSelfTestReport(
    val generatedAtIso: String,
    val testModeLabel: String,
    val results: List<ComponentTestResult>,
    val packetRateHz: Float,
    val cameraFps: Float,
    val cameraResolution: String,
    val knownLimitations: List<String>,
    val engineeringDiagnostics: com.smartvision.app.hardwarelab.EngineeringDiagnosticsSnapshot? = null
)
