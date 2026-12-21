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
            appendLine("Timestamp Source: ${d.timestampSource} | Android Response Seq: ${d.androidResponseSequence}")
            appendLine("Sensor Health: ${d.sensorHealthSummary}")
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
            d.contextReview?.let { cr ->
                appendLine()
                appendLine("=== CONTEXT REVIEW (SILENT COMPARISON) ===")
                appendLine("Mode: ${cr.mode} | Status: ${cr.status} | Confidence: ${cr.confidenceLevel} | TimestampSource: ${cr.timestampSource} | AndroidSeq: ${cr.androidResponseSequence} | SyntheticReplay: ${cr.isSyntheticReplay}")
                appendLine("Calibration Verified: ${cr.calibrationVerified}")
                if (cr.missingFields.isNotEmpty()) {
                    appendLine("Missing Calibration Fields: ${cr.missingFields.joinToString(", ")}")
                }
                appendLine("Proposal: ${cr.proposal} | Reason: ${cr.reason}")
                appendLine("Track: ${cr.trackId ?: "none"} | Zone: ${cr.zone ?: "none"} | Samples: ${cr.samples ?: "none"}")
                appendLine("Trend: ${cr.trend ?: "UNKNOWN"} | Path: ${cr.path ?: "UNKNOWN"} | Closing Speed: ${cr.closingSpeedDisplay()}")
                appendLine("Source Freshness: ${cr.sourceFreshness} | Live Baseline Risk: ${cr.liveBaselineRisk} | Live Audio ID: ${cr.liveAudioEventId ?: "none"}")
                appendLine("Queue Drops: ${cr.queueDrops} | Queue Age: ${cr.queueAgeMs} ms | Processing: ${cr.processingMs} ms | Episodes: ${cr.episodeCount}")
                cr.syntheticCheckSummary?.let { appendLine("Synthetic Fixture Check: $it") }
            }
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
            val cr = d.contextReview
            val ctxPart = cr?.let {
                ";ctx=${it.status}/${it.proposal}/${it.reason}/trend=${it.trend ?: "UNKNOWN"}/path=${it.path ?: "UNKNOWN"}/close=${it.closingMmPerSecond?.takeIf { v -> v.isFinite() } ?: "UNKNOWN"}/drops=${it.queueDrops}/syn=${it.isSyntheticReplay}"
            } ?: ""
            val summary = "net=${d.selectedNetworkInfo};sensorAgeMs=${d.sensorFreshnessMs ?: "unknown"};httpMs=${d.sensorHttpLatencyMs};err=${d.consecutiveSensorErrors};rec=${d.totalWifiRecoveries};identical=${d.identicalSensorPayloadCount};camAgeMs=${d.cameraFrameAgeMs ?: "unknown"};decodeMs=${d.cameraDecodeLatencyMs};camRetry=${d.cameraRetryCount};infMs=${d.inferenceLatencyMs};aiFps=${"%.1f".format(d.aiFps)};ttsDispatchMs=${d.lastHazardToTtsDispatchMs};hazard=${d.hazardRiskLevel}/${d.hazardDirection}/${d.hazardDistanceMm ?: "none"}/reliable=${d.hazardDistanceReliable};hwTs=${d.hardwareCaptureTimestampStatus};rawTof=[$rawDist];rawVal=[$rawVal]$ctxPart"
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
                    put("timestamp_source", d.timestampSource)
                    put("android_response_sequence", d.androidResponseSequence)
                    put("sensor_health_summary", d.sensorHealthSummary)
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
                    d.contextReview?.let { cr ->
                        put(
                            "context_review",
                            JSONObject().apply {
                                put("mode", cr.mode)
                                put("status", cr.status)
                                put("confidence_level", cr.confidenceLevel)
                                put("timestamp_source", cr.timestampSource)
                                put("android_response_sequence", cr.androidResponseSequence)
                                put("calibration_verified", cr.calibrationVerified)
                                put("missing_fields", JSONArray(cr.missingFields))
                                put("proposal", cr.proposal)
                                put("reason", cr.reason)
                                put("track_id", cr.trackId ?: JSONObject.NULL)
                                put("zone", cr.zone ?: JSONObject.NULL)
                                put("samples", cr.samples ?: JSONObject.NULL)
                                put("trend", cr.trend ?: JSONObject.NULL)
                                put("path", cr.path ?: JSONObject.NULL)
                                // Strictly serialize NaN / Infinity as JSON null
                                val speed = cr.closingMmPerSecond
                                put("closing_mm_per_second", if (speed != null && speed.isFinite()) speed else JSONObject.NULL)
                                put("source_freshness", cr.sourceFreshness)
                                put("live_baseline_risk", cr.liveBaselineRisk)
                                put("live_audio_event_id", cr.liveAudioEventId ?: JSONObject.NULL)
                                put("queue_drops", cr.queueDrops)
                                put("queue_age_ms", cr.queueAgeMs)
                                put("processing_ms", cr.processingMs)
                                put("episode_count", cr.episodeCount)
                                put("is_synthetic_replay", cr.isSyntheticReplay)
                                put("last_error", cr.lastError ?: JSONObject.NULL)
                                put("synthetic_check_summary", cr.syntheticCheckSummary ?: JSONObject.NULL)
                                val findingsArr = JSONArray()
                                cr.findings.forEach { f ->
                                    findingsArr.put(
                                        JSONObject().apply {
                                            put("track_id", f.trackId)
                                            put("zone", f.zone)
                                            put("samples", f.samples)
                                            put("trend", f.trend)
                                            put("path", f.path)
                                            put("action", f.action)
                                            put("reason", f.reason)
                                            val fs = f.closingMmPerSecond
                                            put("closing_mm_per_second", if (fs != null && fs.isFinite()) fs else JSONObject.NULL)
                                        }
                                    )
                                }
                                put("findings", findingsArr)
                            }
                        )
                    } ?: put("context_review", JSONObject.NULL)
                }
            )
        }

        val limArr = JSONArray()
        report.knownLimitations.forEach { limArr.put(it) }
        root.put("known_limitations", limArr)
        return root.toString(2)
    }
}
