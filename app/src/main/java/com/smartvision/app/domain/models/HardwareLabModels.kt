package com.smartvision.app.domain.models

enum class DiagnosticCommand(val commandName: String, val description: String, val disruptiveToAssistance: Boolean = false) {
    PING("PING", "Measure BLE round-trip latency"),
    GET_STATUS("GET_STATUS", "Query ESP32 board and sensor status"),
    GET_VERSION("GET_VERSION", "Query firmware version and capabilities"),
    GET_SENSOR_STATUS("GET_SENSOR_STATUS", "Query VL53L5CX and LSM6DS0 health"),
    TEST_CAMERA("TEST_CAMERA", "Run onboard camera health check", disruptiveToAssistance = true),
    TEST_TOF("TEST_TOF", "Run VL53L5CX single-frame self-check", disruptiveToAssistance = true),
    TEST_IMU("TEST_IMU", "Run LSM6DS0 WHO_AM_I and sample check", disruptiveToAssistance = true),
    START_SENSOR_STREAM("START_SENSOR_STREAM", "Start 10 Hz BLE sensor stream"),
    STOP_SENSOR_STREAM("STOP_SENSOR_STREAM", "Stop BLE sensor stream", disruptiveToAssistance = true),
    START_CAMERA("START_CAMERA", "Start Wi-Fi camera HTTP server"),
    STOP_CAMERA("STOP_CAMERA", "Stop Wi-Fi camera HTTP server", disruptiveToAssistance = true),
    GET_BATTERY("GET_BATTERY", "Query battery telemetry if supported");

    companion object {
        fun fromInput(raw: String): DiagnosticCommand? {
            val normalized = raw.trim().uppercase()
            return entries.firstOrNull { it.commandName == normalized }
        }
    }
}

data class DiagnosticCommandResponse(
    val requestId: Int,
    val command: String,
    val status: String,
    val code: Int,
    val latencyMs: Long,
    val payloadJson: String,
    val isSimulated: Boolean = false
)

enum class LogSeverity(val tag: String) {
    INFO("INFO"),
    DATA("DATA"),
    WARN("WARN"),
    ERROR("ERROR"),
    RAW("RAW"),
    CMD("CMD")
}

data class SerialLogEntry(
    val id: Long,
    val timestampText: String,
    val epochMs: Long,
    val severity: LogSeverity,
    val message: String,
    val isSimulated: Boolean = false
)

enum class PlotSignal(val label: String, val unit: String) {
    ACCEL_X("Accel X", "m/s²"),
    ACCEL_Y("Accel Y", "m/s²"),
    ACCEL_Z("Accel Z", "m/s²"),
    GYRO_X("Gyro X", "°/s"),
    GYRO_Y("Gyro Y", "°/s"),
    GYRO_Z("Gyro Z", "°/s"),
    ROLL("Roll", "°"),
    PITCH("Pitch", "°"),
    MIN_DISTANCE_MM("Min Dist", "mm"),
    LEFT_DISTANCE_MM("Left Dist", "mm"),
    CENTRE_DISTANCE_MM("Centre Dist", "mm"),
    RIGHT_DISTANCE_MM("Right Dist", "mm"),
    PACKET_RATE_HZ("Packet Rate", "Hz")
}

data class PlotSample(
    val timestampMs: Long,
    val values: Map<PlotSignal, Float>
)

enum class ComponentTestStatus(val label: String) {
    PASS("PASS"),
    FAIL("FAIL"),
    NOT_CONNECTED("NOT CONNECTED"),
    NOT_SUPPORTED("NOT SUPPORTED"),
    NOT_TESTED("NOT TESTED")
}

data class ComponentTestResult(
    val componentName: String,
    val status: ComponentTestStatus,
    val isSimulated: Boolean,
    val details: String,
    val measuredLatencyMs: Long? = null
)

data class HardwareSelfTestReport(
    val generatedAtIso: String,
    val testModeLabel: String,
    val firmwareVersion: String?,
    val results: List<ComponentTestResult>,
    val packetRateHz: Float,
    val packetLossPercent: Float,
    val cameraFps: Float,
    val cameraResolution: String,
    val knownLimitations: List<String>
)
