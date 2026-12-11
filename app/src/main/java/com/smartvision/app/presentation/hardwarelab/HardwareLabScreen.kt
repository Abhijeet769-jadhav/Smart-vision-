package com.smartvision.app.presentation.hardwarelab

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartvision.app.domain.models.ComponentTestStatus
import com.smartvision.app.domain.models.DiagnosticCommand
import com.smartvision.app.domain.models.LogSeverity
import com.smartvision.app.domain.models.PlotSignal
import com.smartvision.app.hardwarelab.ReportExportFormat
import com.smartvision.app.presentation.SmartVisionViewModel
import com.smartvision.app.presentation.components.ConnectionStatusBadge
import com.smartvision.app.presentation.components.SectionHeading
import com.smartvision.app.presentation.components.SerialPlotterCanvas
import com.smartvision.app.presentation.components.TofHeatmapGrid
import com.smartvision.app.presentation.theme.SmartVisionColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HardwareLabScreen(viewModel: SmartVisionViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val sensorFrame by viewModel.sensorData.collectAsStateWithLifecycle()
    val camMetrics by viewModel.cameraMetrics.collectAsStateWithLifecycle()
    val isAssistanceActive by viewModel.isAssistanceActive.collectAsStateWithLifecycle()
    val serialLogs by viewModel.serialLogs.collectAsStateWithLifecycle()
    val serialPaused by viewModel.serialPaused.collectAsStateWithLifecycle()
    val serialSearch by viewModel.serialSearchQuery.collectAsStateWithLifecycle()
    val serialSeverities by viewModel.serialSelectedSeverities.collectAsStateWithLifecycle()
    val plotSamples by viewModel.plotSamples.collectAsStateWithLifecycle()
    val plotSignals by viewModel.plotSelectedSignals.collectAsStateWithLifecycle()
    val plotPaused by viewModel.plotPaused.collectAsStateWithLifecycle()
    val plotWindow by viewModel.plotWindowSeconds.collectAsStateWithLifecycle()
    val lastCmdResp by viewModel.lastCommandResponse.collectAsStateWithLifecycle()
    val selfTestRunning by viewModel.selfTestRunning.collectAsStateWithLifecycle()
    val selfTestReport by viewModel.selfTestReport.collectAsStateWithLifecycle()
    val lastSingleTest by viewModel.lastSingleTestResult.collectAsStateWithLifecycle()
    val lastExportPath by viewModel.lastExportPath.collectAsStateWithLifecycle()

    var selectedZone by remember { mutableStateOf<Int?>(null) }
    var showMetres by remember { mutableStateOf(false) }
    var knownDistanceInput by remember { mutableStateOf("100") }
    var commandInput by remember { mutableStateOf("PING") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionHeading("Hardware Testing Lab")

        if (isAssistanceActive) {
            Card(colors = CardDefaults.cardColors(containerColor = SmartVisionColors.Warning.copy(alpha = 0.16f))) {
                Text(
                    "Walking Assistance is currently active. Disruptive hardware commands are blocked to protect guidance.",
                    modifier = Modifier.padding(10.dp),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // Board Connection Summary
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("XIAO ESP32-S3 Sense", fontWeight = FontWeight.Bold)
                Text("Mode: ${settings.hardwareMode.label}", style = MaterialTheme.typography.bodySmall)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Sensors: ")
                        ConnectionStatusBadge(sensorFrame.connectionState)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Cam: ")
                        ConnectionStatusBadge(camMetrics.connectionState)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            if (sensorFrame.connectionState.isOperational) viewModel.disconnectGlasses()
                            else viewModel.connectGlasses()
                        },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(if (sensorFrame.connectionState.isOperational) "Stop Sensors" else "Connect Sensors")
                    }
                    OutlinedButton(
                        onClick = {
                            if (camMetrics.connectionState.isOperational) viewModel.stopCameraStream()
                            else viewModel.startCameraStream()
                        },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(if (camMetrics.connectionState.isOperational) "Stop Cam" else "Start Cam")
                    }
                }
            }
        }

        // 6 Individual Component Test Tiles + Board/Power
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LabTileButton("Camera Test", Modifier.weight(1f)) { viewModel.runSingleComponentTest("camera") }
            LabTileButton("Distance Test", Modifier.weight(1f)) {
                viewModel.runSingleComponentTest("tof", knownDistanceCm = knownDistanceInput.toIntOrNull())
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LabTileButton("IMU Test", Modifier.weight(1f)) { viewModel.runSingleComponentTest("imu") }
            LabTileButton("Wi-Fi Test", Modifier.weight(1f)) { viewModel.runSingleComponentTest("wifi") }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LabTileButton("Audio Test", Modifier.weight(1f)) { viewModel.runSingleComponentTest("audio") }
            LabTileButton("Board PING", Modifier.weight(1f)) { viewModel.runSingleComponentTest("board") }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LabTileButton("Power / Battery", Modifier.weight(1f)) { viewModel.runSingleComponentTest("power") }
            LabTileButton("Zero IMU Ref", Modifier.weight(1f)) { viewModel.zeroImuReference() }
        }

        lastSingleTest?.let { res ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        "${res.componentName}: ${res.status.label}",
                        fontWeight = FontWeight.Bold
                    )
                    Text(res.details, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        // Guided Known-Distance Check for VL53L5CX
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = knownDistanceInput,
                onValueChange = { knownDistanceInput = it.filter { ch -> ch.isDigit() } },
                label = { Text("Known target (cm)") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
                OutlinedButton(
                onClick = { viewModel.runSingleComponentTest("tof", knownDistanceCm = knownDistanceInput.toIntOrNull()) },
                modifier = Modifier.defaultMinSize(minHeight = 52.dp)
            ) {
                Text("Verify ToF")
            }
        }

        // Hardware Calibration (Camera-to-ToF Spatial Alignment & Madgwick Beta)
        Card(modifier = Modifier.fillMaxWidth()) {
            val cal = settings.calibration
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Spatial-Temporal & IMU Calibration", fontWeight = FontWeight.Bold)
                Text("Camera-to-ToF Horizontal Offset: ${"%.2f".format(cal.horizontalOffsetFraction)}", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = cal.horizontalOffsetFraction,
                    onValueChange = { viewModel.setCalibration(cal.copy(horizontalOffsetFraction = it)) },
                    valueRange = -0.25f..0.25f
                )
                Text("Madgwick AHRS Gain (beta): ${"%.2f".format(cal.madgwickBeta)}", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = cal.madgwickBeta,
                    onValueChange = { viewModel.setCalibration(cal.copy(madgwickBeta = it)) },
                    valueRange = 0.02f..0.25f
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Flip ToF Left / Right")
                    Switch(
                        checked = cal.zoneMapping.flipHorizontal,
                        onCheckedChange = {
                            viewModel.setCalibration(cal.copy(zoneMapping = cal.zoneMapping.copy(flipHorizontal = it)))
                        }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Flip ToF Top / Bottom")
                    Switch(
                        checked = cal.zoneMapping.flipVertical,
                        onCheckedChange = {
                            viewModel.setCalibration(cal.copy(zoneMapping = cal.zoneMapping.copy(flipVertical = it)))
                        }
                    )
                }
                OutlinedButton(
                    onClick = { viewModel.calibrateImuStationary() },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Calibrate LSM6DS0 Gyro Bias (Stationary)")
                }
            }
        }

        // LIVE 8x8 DISTANCE HEATMAP
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SectionHeading("LIVE DISTANCE HEATMAP (VL53L5CX)")
            OutlinedButton(onClick = { showMetres = !showMetres }) {
                Text(if (showMetres) "Unit: m" else "Unit: mm")
            }
        }
        TofHeatmapGrid(
            frame = sensorFrame.tof,
            showMetres = showMetres,
            selectedZoneIndex = selectedZone,
            onZoneSelected = { selectedZone = it }
        )
        selectedZone?.let { idx ->
            val tof = sensorFrame.tof
            if (tof != null && idx in 0 until 64) {
                val mm = tof.distancesMm[idx]
                val valid = tof.isZoneValid(idx)
                Text(
                    text = if (valid) {
                        "Zone $idx: $mm mm (${"%.2f".format(mm / 1000f)} m) | Validity=${tof.validityFlags.getOrNull(idx) ?: 0}"
                    } else {
                        "Zone $idx: Invalid reading (validity=${tof.validityFlags.getOrNull(idx) ?: 0})"
                    },
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        // LIVE SENSOR PLOTTER
        SectionHeading("LIVE SENSOR PLOTTER")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            PlotSignal.entries.forEach { sig ->
                FilterChip(
                    selected = sig in plotSignals,
                    onClick = { viewModel.togglePlotSignal(sig) },
                    label = { Text(sig.label) }
                )
            }
        }
        SerialPlotterCanvas(
            samples = plotSamples.takeLast((plotWindow * 10).coerceAtLeast(20)),
            selectedSignals = plotSignals
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { viewModel.togglePlotPaused() }, modifier = Modifier.weight(1f)) {
                Text(if (plotPaused) "Resume Plot" else "Pause Plot")
            }
            OutlinedButton(onClick = { viewModel.clearPlot() }, modifier = Modifier.weight(1f)) {
                Text("Clear Plot")
            }
            OutlinedButton(
                onClick = { viewModel.setPlotWindowSeconds(if (plotWindow == 10) 20 else 10) },
                modifier = Modifier.weight(1f)
            ) {
                Text("${plotWindow}s Window")
            }
            OutlinedButton(
                onClick = { viewModel.exportPlotCsv() },
                modifier = Modifier.weight(1f)
            ) {
                Text("Export CSV")
            }
        }

        // WIRELESS SERIAL MONITOR
        SectionHeading("WIRELESS SERIAL MONITOR")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            LogSeverity.entries.forEach { sev ->
                FilterChip(
                    selected = sev in serialSeverities,
                    onClick = { viewModel.toggleSerialSeverity(sev) },
                    label = { Text(sev.tag) }
                )
            }
        }
        OutlinedTextField(
            value = serialSearch,
            onValueChange = { viewModel.setSerialSearchQuery(it) },
            label = { Text("Filter / search logs") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Surface(
            color = Color(0xFF0B1120),
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier
                .fillMaxWidth()
                .height(170.dp)
        ) {
            val filtered = serialLogs.filter { entry ->
                entry.severity in serialSeverities &&
                    (serialSearch.isBlank() || entry.message.contains(serialSearch, ignoreCase = true))
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                if (filtered.isEmpty()) {
                    Text("No diagnostic serial messages yet.", color = Color(0xFF94A3B8), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                } else {
                    filtered.takeLast(80).forEach { log ->
                        val color = when (log.severity) {
                            LogSeverity.ERROR -> Color(0xFFF87171)
                            LogSeverity.WARN -> Color(0xFFFBBF24)
                            LogSeverity.CMD -> Color(0xFF38BDF8)
                            else -> Color(0xFFE2E8F0)
                        }
                        Text(
                            text = "[${log.timestampText}] ${log.severity.tag}: ${log.message}",
                            color = color,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }

        // Allowlisted command input
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = commandInput,
                onValueChange = { commandInput = it },
                label = { Text("Diagnostic command") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = { viewModel.sendDiagnosticCommand(commandInput) },
                modifier = Modifier.defaultMinSize(minHeight = 52.dp)
            ) {
                Text("Send")
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                DiagnosticCommand.PING,
                DiagnosticCommand.GET_STATUS,
                DiagnosticCommand.GET_VERSION,
                DiagnosticCommand.GET_BATTERY
            ).forEach { cmd ->
                OutlinedButton(onClick = {
                    commandInput = cmd.commandName
                    viewModel.sendDiagnosticCommand(cmd.commandName)
                }) {
                    Text(cmd.commandName, fontSize = 11.sp)
                }
            }
        }
        lastCmdResp?.let { resp ->
            Text(
                "Response [${resp.command}]: ${resp.status} (${resp.latencyMs}ms) -> ${resp.payloadJson}",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { viewModel.toggleSerialPaused() }, modifier = Modifier.weight(1f)) {
                Text(if (serialPaused) "Resume" else "Pause")
            }
            OutlinedButton(onClick = { viewModel.clearSerialLogs() }, modifier = Modifier.weight(1f)) {
                Text("Clear")
            }
            OutlinedButton(onClick = { viewModel.exportSerialLogsTxt() }, modifier = Modifier.weight(1f)) {
                Text("Export Logs")
            }
        }

        // RUN ALL TESTS
        Button(
            onClick = { viewModel.runAllHardwareTests() },
            enabled = !selfTestRunning,
            colors = ButtonDefaults.buttonColors(containerColor = SmartVisionColors.Primary),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 58.dp)
        ) {
            Text(if (selfTestRunning) "RUNNING HARDWARE SELF-TEST..." else "RUN ALL TESTS", fontWeight = FontWeight.Bold)
        }

        selfTestReport?.let { report ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Self-Test Report (${report.testModeLabel})", fontWeight = FontWeight.Bold)
                    report.results.forEach { res ->
                        val color = when (res.status) {
                            ComponentTestStatus.PASS -> SmartVisionColors.Success
                            ComponentTestStatus.FAIL -> SmartVisionColors.Critical
                            else -> SmartVisionColors.Warning
                        }
                        Text(
                            text = "${res.componentName}: ${res.status.label}",
                            color = color,
                            fontWeight = FontWeight.Bold
                        )
                        Text("  ${res.details}", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { viewModel.exportDiagnosticReport(ReportExportFormat.TXT) }, modifier = Modifier.weight(1f)) {
                            Text("TXT")
                        }
                        OutlinedButton(onClick = { viewModel.exportDiagnosticReport(ReportExportFormat.CSV) }, modifier = Modifier.weight(1f)) {
                            Text("CSV")
                        }
                        OutlinedButton(onClick = { viewModel.exportDiagnosticReport(ReportExportFormat.JSON) }, modifier = Modifier.weight(1f)) {
                            Text("JSON")
                        }
                    }
                }
            }
        }

        lastExportPath?.let { path ->
            Text("Saved report: $path", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun LabTileButton(title: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minHeight = 52.dp)
    ) {
        Text(title, maxLines = 1)
    }
}
