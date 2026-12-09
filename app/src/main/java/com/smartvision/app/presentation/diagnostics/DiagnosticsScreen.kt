package com.smartvision.app.presentation.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartvision.app.core.config.OperatingHardwareMode
import com.smartvision.app.hardwarelab.ReportExportFormat
import com.smartvision.app.presentation.SmartVisionViewModel
import com.smartvision.app.presentation.components.SectionHeading
import com.smartvision.app.presentation.components.SimulationBanner

@Composable
fun DiagnosticsScreen(viewModel: SmartVisionViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val detectorDiag by viewModel.detectorDiagnostics.collectAsStateWithLifecycle()
    val sensorData by viewModel.sensorData.collectAsStateWithLifecycle()
    val cameraMetrics by viewModel.cameraMetrics.collectAsStateWithLifecycle()
    val audioStatus by viewModel.audioStatus.collectAsStateWithLifecycle()
    val serialLogs by viewModel.serialLogs.collectAsStateWithLifecycle()
    val lastExportPath by viewModel.lastExportPath.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionHeading("Developer Diagnostics")

        if (settings.hardwareMode.isSimulated) {
            SimulationBanner("Current Mode: ${settings.hardwareMode.label}. Simulated readings are explicitly tagged.")
        }

        // Operating Mode Selector
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Hardware / Simulation Provider Mode", fontWeight = FontWeight.Bold)
                OperatingHardwareMode.entries.forEach { mode ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = settings.hardwareMode == mode,
                            onClick = { viewModel.setHardwareMode(mode) }
                        )
                        Text(mode.label, modifier = Modifier.weight(1f))
                    }
                }
            }
        }

        // AI Model Diagnostics
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Local AI Model Status (Google LiteRT)", fontWeight = FontWeight.Bold)
                Text("Status: ${detectorDiag.status.label}")
                Text("Asset Path: ${detectorDiag.modelPath}")
                Text("Input Shape: ${detectorDiag.inputShape} | Output Shape: ${detectorDiag.outputShape}")
                Text("Acceleration: ${detectorDiag.accelerationMode}")
                Text("Latency: ${detectorDiag.lastInferenceMs} ms | AI FPS: ${"%.1f".format(detectorDiag.aiFps)}")
                detectorDiag.errorDetail?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        // Packet, Camera, Audio Diagnostics
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Telemetry & Pipeline Metrics", fontWeight = FontWeight.Bold)
                Text("BLE State: ${sensorData.connectionState.displayName} | Rate: ${"%.1f".format(sensorData.packetRateHz)} Hz | Loss: ${"%.1f".format(sensorData.estimatedPacketLossPercent)}%")
                Text("RSSI: ${sensorData.rssiDbm ?: "--"} dBm | MTU: ${sensorData.negotiatedMtu ?: "--"}")
                Text("Camera: ${cameraMetrics.connectionState.displayName} | ${cameraMetrics.width}x${cameraMetrics.height} @ ${"%.1f".format(cameraMetrics.fps)} FPS | Dropped: ${cameraMetrics.droppedFrames}")
                Text("Audio Route: ${audioStatus.activeRouteLabel} | TTS Ready: ${audioStatus.ttsReady}")
                Text("Buffered Logs: ${serialLogs.size}")
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { viewModel.exportDiagnosticReport(ReportExportFormat.JSON) },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 50.dp)
            ) {
                Text("Export JSON Report")
            }
            OutlinedButton(
                onClick = { viewModel.clearSerialLogs() },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 50.dp)
            ) {
                Text("Clear Logs")
            }
        }

        lastExportPath?.let { path ->
            Text("Exported: $path", style = MaterialTheme.typography.bodySmall)
        }
    }
}
