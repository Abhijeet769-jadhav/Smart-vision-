package com.smartvision.app.hardwarelab

import android.content.Context
import com.smartvision.app.domain.models.HardwareSelfTestReport
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

enum class ReportExportFormat(val extension: String) {
    TXT("txt"),
    CSV("csv"),
    JSON("json")
}

/**
 * Formats and exports hardware diagnostic reports in TXT, CSV, and JSON.
 * Privacy-by-default: never includes GPS coordinates, camera frames, or microphone audio.
 */
@Singleton
class DiagnosticReportExporter @Inject constructor(
    @ApplicationContext private val context: Context
) {
    fun formatReport(report: HardwareSelfTestReport, format: ReportExportFormat): String = when (format) {
        ReportExportFormat.TXT -> formatTxt(report)
        ReportExportFormat.CSV -> formatCsv(report)
        ReportExportFormat.JSON -> formatJson(report)
    }

    fun writeReportFile(report: HardwareSelfTestReport, format: ReportExportFormat): File {
        val dir = File(context.filesDir, "diagnostic_reports").apply { mkdirs() }
        val file = File(dir, "smartvision_diag_${System.currentTimeMillis()}.${format.extension}")
        file.writeText(formatReport(report, format))
        return file
    }

    private fun formatTxt(report: HardwareSelfTestReport): String = buildString {
        appendLine("SMARTVISION DIAGNOSTIC REPORT")
        appendLine("Generated: ${report.generatedAtIso}")
        appendLine("Mode: ${report.testModeLabel}")
        appendLine("Telemetry Rate: ${"%.1f".format(report.packetRateHz)} Hz")
        appendLine("Camera: ${report.cameraResolution} @ ${"%.1f".format(report.cameraFps)} FPS")
        appendLine()
        appendLine("=== COMPONENT RESULTS ===")
        report.results.forEach { res ->
            val lat = res.measuredLatencyMs?.let { " (${it} ms)" } ?: ""
            appendLine("- ${res.componentName}: ${res.status.label}$lat -> ${res.details}")
        }
        report.engineeringDiagnostics?.let { d ->
            appendLine()
            appendLine("=== ENGINEERING DIAGNOSTICS ===")
            appendLine("Clock Domain: ${d.hardwareCaptureTimestampStatus}")
            appendLine("Selected Network: ${d.selectedNetworkInfo}")
            appendLine("Sensor Response Age: ${d.sensorFreshnessMs?.let { "$it ms" } ?: "Unknown"}")
            appendLine("Sensor HTTP Latency: ${d.sensorHttpLatencyMs} ms")
            appendLine("Sensor Errors / Recoveries / Identical Payloads: ${d.consecutiveSensorErrors} / ${d.totalWifiRecoveries} / ${d.identicalSensorPayloadCount}")
            appendLine("Camera Frame Age (SOI): ${d.cameraFrameAgeMs?.let { "$it ms" } ?: "Unknown"}")
            appendLine("Camera Decode Latency: ${d.cameraDecodeLatencyMs} ms | Retries: ${d.cameraRetryCount}")
            appendLine("Inference: ${d.inferenceLatencyMs} ms (${"%.1f".format(d.aiFps)} FPS) | ${d.activeResolution}p | ${d.accelerationBackend} | in=${d.modelInputDataType} out=${d.modelOutputDataType}")
            appendLine("Hazard Decision: ${d.hazardRiskLevel} / ${d.hazardDirection} | obj=${d.hazardObjectLabel ?: "none"} | dist=${d.hazardDistanceMm?.let { "$it mm" } ?: "none"} | reliable=${d.hazardDistanceReliable}")
            appendLine("Hazard Message: ${d.hazardSpokenMessage ?: "none"}")
            appendLine("Hazard-to-TTS Dispatch Latency: ${d.lastHazardToTtsDispatchMs} ms")
            appendLine("Raw ToF Received (elapsedRealtime): ${if (d.rawTofReceivedElapsedMs > 0L) "${d.rawTofReceivedElapsedMs} ms" else "Unknown"}")
            appendLine("Raw ToF Distances (mm): ${d.rawTofDistancesMm?.joinToString(",") ?: "Unavailable"}")
            appendLine("Raw ToF Validity Flags: ${d.rawTofValidity?.joinToString(",") ?: "Unavailable"}")
        }
        appendLine()
        appendLine("=== KNOWN LIMITATIONS ===")
        report.knownLimitations.forEach { appendLine("* $it") }
    }

    private fun formatCsv(report: HardwareSelfTestReport): String = buildString {
        appendLine("generated_at,mode,component,status,latency_ms,details")
        report.results.forEach { res ->
            val escapedDetails = res.details.replace("\"", "\"\"")
            appendLine(
                "\"${report.generatedAtIso}\",\"${report.testModeLabel}\",\"${res.componentName}\",\"${res.status.label}\",${res.measuredLatencyMs ?: ""},\"$escapedDetails\""
            )
        }
        report.engineeringDiagnostics?.let { d ->
            val rawDist = d.rawTofDistancesMm?.joinToString(" ") ?: "Unavailable"
            val rawVal = d.rawTofValidity?.joinToString(" ") ?: "Unavailable"
            val summary = "net=${d.selectedNetworkInfo};sensorAgeMs=${d.sensorFreshnessMs ?: "unknown"};httpMs=${d.sensorHttpLatencyMs};err=${d.consecutiveSensorErrors};rec=${d.totalWifiRecoveries};identical=${d.identicalSensorPayloadCount};camAgeMs=${d.cameraFrameAgeMs ?: "unknown"};decodeMs=${d.cameraDecodeLatencyMs};camRetry=${d.cameraRetryCount};infMs=${d.inferenceLatencyMs};aiFps=${"%.1f".format(d.aiFps)};ttsDispatchMs=${d.lastHazardToTtsDispatchMs};hazard=${d.hazardRiskLevel}/${d.hazardDirection}/${d.hazardDistanceMm ?: "none"}/reliable=${d.hazardDistanceReliable};hwTs=${d.hardwareCaptureTimestampStatus};rawTof=[$rawDist];rawVal=[$rawVal]"
                .replace("\"", "\"\"")
            appendLine(
                "\"${report.generatedAtIso}\",\"${report.testModeLabel}\",\"Engineering Diagnostics\",\"Recorded\",${d.inferenceLatencyMs},\"$summary\""
            )
        }
    }

    private fun formatJson(report: HardwareSelfTestReport): String {
        val root = JSONObject()
        root.put("generated_at", report.generatedAtIso)
        root.put("test_mode", report.testModeLabel)
        root.put("packet_rate_hz", report.packetRateHz)
        root.put("camera_fps", report.cameraFps)
        root.put("camera_resolution", report.cameraResolution)

        val resultsArr = JSONArray()
        report.results.forEach { res ->
            resultsArr.put(
                JSONObject().apply {
                    put("component", res.componentName)
                    put("status", res.status.label)
                    put("latency_ms", res.measuredLatencyMs ?: JSONObject.NULL)
                    put("details", res.details)
                }
            )
        }
        root.put("components", resultsArr)

        report.engineeringDiagnostics?.let { d ->
            root.put(
                "engineering_diagnostics",
                JSONObject().apply {
                    put("captured_at_elapsed_ms", d.capturedAtElapsedMs)
                    put("hw_capture_timestamp_status", d.hardwareCaptureTimestampStatus)
                    put("selected_network", d.selectedNetworkInfo)
                    put("sensor_response_age_ms", d.sensorFreshnessMs ?: JSONObject.NULL)
                    put("sensor_http_latency_ms", d.sensorHttpLatencyMs)
                    put("consecutive_sensor_errors", d.consecutiveSensorErrors)
                    put("total_wifi_recoveries", d.totalWifiRecoveries)
                    put("identical_sensor_payload_count", d.identicalSensorPayloadCount)
                    put("camera_frame_age_ms", d.cameraFrameAgeMs ?: JSONObject.NULL)
                    put("camera_decode_latency_ms", d.cameraDecodeLatencyMs)
                    put("camera_retry_count", d.cameraRetryCount)
                    put("inference_latency_ms", d.inferenceLatencyMs)
                    put("ai_fps", d.aiFps)
                    put("active_resolution", d.activeResolution)
                    put("acceleration_backend", d.accelerationBackend)
                    put("model_input_data_type", d.modelInputDataType)
                    put("model_output_data_type", d.modelOutputDataType)
                    put("hazard_risk_level", d.hazardRiskLevel)
                    put("hazard_direction", d.hazardDirection)
                    put("hazard_object_label", d.hazardObjectLabel ?: JSONObject.NULL)
                    put("hazard_distance_mm", d.hazardDistanceMm ?: JSONObject.NULL)
                    put("hazard_distance_reliable", d.hazardDistanceReliable)
                    put("hazard_spoken_message", d.hazardSpokenMessage ?: JSONObject.NULL)
                    put("hazard_to_tts_dispatch_ms", d.lastHazardToTtsDispatchMs)
                    put("raw_tof_received_elapsed_ms", if (d.rawTofReceivedElapsedMs > 0L) d.rawTofReceivedElapsedMs else JSONObject.NULL)
                    put("raw_tof_distances_mm", d.rawTofDistancesMm?.let { JSONArray(it.toList()) } ?: JSONObject.NULL)
                    put("raw_tof_validity", d.rawTofValidity?.let { JSONArray(it.toList()) } ?: JSONObject.NULL)
                }
            )
        }

        val limArr = JSONArray()
        report.knownLimitations.forEach { limArr.put(it) }
        root.put("known_limitations", limArr)
        return root.toString(2)
    }
}
