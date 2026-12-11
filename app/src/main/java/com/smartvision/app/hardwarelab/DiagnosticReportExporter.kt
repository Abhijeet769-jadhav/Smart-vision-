package com.smartvision.app.hardwarelab

import android.content.Context
import com.smartvision.app.domain.models.HardwareSelfTestReport
import com.smartvision.app.domain.models.SerialLogEntry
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
    fun formatReport(
        report: HardwareSelfTestReport,
        format: ReportExportFormat,
        recentLogs: List<SerialLogEntry> = emptyList()
    ): String = when (format) {
        ReportExportFormat.TXT -> formatTxt(report, recentLogs)
        ReportExportFormat.CSV -> formatCsv(report)
        ReportExportFormat.JSON -> formatJson(report, recentLogs)
    }

    fun writeReportFile(
        report: HardwareSelfTestReport,
        format: ReportExportFormat,
        recentLogs: List<SerialLogEntry> = emptyList()
    ): File {
        val dir = File(context.filesDir, "diagnostic_reports").apply { mkdirs() }
        val fileName = "smartvision_diag_${System.currentTimeMillis()}.${format.extension}"
        val file = File(dir, fileName)
        file.writeText(formatReport(report, format, recentLogs))
        return file
    }

    fun writeTextFile(prefix: String, extension: String, content: String): File {
        val dir = File(context.filesDir, "diagnostic_reports").apply { mkdirs() }
        val file = File(dir, "${prefix}_${System.currentTimeMillis()}.$extension")
        file.writeText(content)
        return file
    }

    private fun formatTxt(report: HardwareSelfTestReport, logs: List<SerialLogEntry>): String = buildString {
        appendLine("SMARTVISION V1.0 DIAGNOSTIC REPORT")
        appendLine("Generated: ${report.generatedAtIso}")
        appendLine("Mode: ${report.testModeLabel}")
        appendLine("Firmware: ${report.firmwareVersion ?: "Unsupported by firmware"}")
        appendLine("Packet Rate: ${"%.1f".format(report.packetRateHz)} Hz | Loss: ${"%.1f".format(report.packetLossPercent)}%")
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
        if (logs.isNotEmpty()) {
            appendLine()
            appendLine("=== RECENT SERIAL LOGS (${logs.size}) ===")
            logs.takeLast(40).forEach { log ->
                appendLine("[${log.timestampText}] ${log.severity.tag}: ${log.message}")
            }
        }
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

    private fun formatJson(report: HardwareSelfTestReport, logs: List<SerialLogEntry>): String {
        val root = JSONObject()
        root.put("generated_at", report.generatedAtIso)
        root.put("test_mode", report.testModeLabel)
        root.put("firmware_version", report.firmwareVersion ?: JSONObject.NULL)
        root.put("packet_rate_hz", report.packetRateHz)
        root.put("packet_loss_percent", report.packetLossPercent)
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

        val logArr = JSONArray()
        logs.takeLast(40).forEach { log ->
            logArr.put(
                JSONObject().apply {
                    put("time", log.timestampText)
                    put("severity", log.severity.tag)
                    put("message", log.message)
                }
            )
        }
        root.put("recent_logs", logArr)
        return root.toString(2)
    }
}
