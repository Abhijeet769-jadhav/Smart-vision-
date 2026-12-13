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

        val limArr = JSONArray()
        report.knownLimitations.forEach { limArr.put(it) }
        root.put("known_limitations", limArr)
        return root.toString(2)
    }
}
