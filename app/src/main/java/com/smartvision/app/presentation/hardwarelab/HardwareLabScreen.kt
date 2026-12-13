package com.smartvision.app.presentation.hardwarelab

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartvision.app.core.config.OperatingHardwareMode
import com.smartvision.app.domain.models.ComponentTestStatus
import com.smartvision.app.hardwarelab.ReportExportFormat
import com.smartvision.app.presentation.SmartVisionViewModel
import com.smartvision.app.presentation.components.CameraDetectionOverlay
import com.smartvision.app.presentation.components.ConnectionStatusBadge
import com.smartvision.app.presentation.components.SectionHeading
import com.smartvision.app.presentation.components.TofHeatmapGrid
import com.smartvision.app.presentation.theme.SmartVisionColors

@Composable
fun HardwareLabScreen(viewModel: SmartVisionViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val permissions by viewModel.permissions.collectAsStateWithLifecycle()
    val sensorFrame by viewModel.sensorData.collectAsStateWithLifecycle()
    val camMetrics by viewModel.cameraMetrics.collectAsStateWithLifecycle()
    val latestFrame by viewModel.latestCameraFrame.collectAsStateWithLifecycle()
    val fusionSnapshot by viewModel.fusionSnapshot.collectAsStateWithLifecycle()
    val navState by viewModel.navigationState.collectAsStateWithLifecycle()
    val selfTestRunning by viewModel.selfTestRunning.collectAsStateWithLifecycle()
    val selfTestReport by viewModel.selfTestReport.collectAsStateWithLifecycle()
    val lastSingleTest by viewModel.lastSingleTestResult.collectAsStateWithLifecycle()
    val lastTestDetections by viewModel.lastTestDetections.collectAsStateWithLifecycle()
    val lastExportPath by viewModel.lastExportPath.collectAsStateWithLifecycle()

    var selectedZone by remember { mutableStateOf<Int?>(null) }

    val camPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshPermissions()
        if (granted) {
            viewModel.startCameraStream()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionHeading("Hardware Test")

        // ESP32 & Camera Stream Controls
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("ESP32 Wi-Fi (${settings.esp32Host})", fontWeight = FontWeight.Bold)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Sensors: ")
                        ConnectionStatusBadge(sensorFrame.connectionState)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Camera: ")
                        ConnectionStatusBadge(camMetrics.connectionState)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = settings.hardwareMode == OperatingHardwareMode.REAL_HARDWARE_WIFI,
                        onClick = { viewModel.setHardwareMode(OperatingHardwareMode.REAL_HARDWARE_WIFI) },
                        label = { Text("ESP32 Stream") }
                    )
                    FilterChip(
                        selected = settings.hardwareMode == OperatingHardwareMode.PHONE_CAMERA_ONLY,
                        onClick = { viewModel.setHardwareMode(OperatingHardwareMode.PHONE_CAMERA_ONLY) },
                        label = { Text("Phone Camera") }
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { viewModel.runEsp32ConnectionTest(settings.esp32Host) },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Test ESP32")
                    }
                    Button(
                        onClick = {
                            if (camMetrics.connectionState.isOperational) {
                                viewModel.stopCameraStream()
                            } else if (settings.hardwareMode == OperatingHardwareMode.PHONE_CAMERA_ONLY && !permissions.cameraGranted) {
                                camPermLauncher.launch(Manifest.permission.CAMERA)
                            } else {
                                viewModel.startCameraStream()
                            }
                        },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(if (camMetrics.connectionState.isOperational) "Stop Stream" else "Start Stream")
                    }
                }
            }
        }

        // Live Camera Preview + Real Object Detection Test
        val overlayDetections = if (lastTestDetections.isNotEmpty()) lastTestDetections else fusionSnapshot.detections
        CameraDetectionOverlay(bitmap = latestFrame?.bitmap, detections = overlayDetections)

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "Camera: ${camMetrics.connectionState.displayName} | ${if (camMetrics.width > 0) "${camMetrics.width}x${camMetrics.height}" else "No frame"} @ ${"%.1f".format(camMetrics.fps)} FPS",
                    style = MaterialTheme.typography.bodySmall
                )
                Button(
                    onClick = { viewModel.runObjectDetectionTest() },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Run Object Detection Test")
                }
                if (overlayDetections.isNotEmpty()) {
                    Text(
                        "Detections: " + overlayDetections.take(4).joinToString {
                            "${it.label} ${(it.confidence * 100).toInt()}% (${it.direction.name})"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // VL53L5CX ToF Readings & Nearest Valid Distance
        SectionHeading("VL53L5CX Distance Sensor")
        val tofSummary = fusionSnapshot.tofSummary
        val nearestText = tofSummary?.minDistanceMm?.let { "$it mm (${"%.2f".format(it / 1000f)} m)" }
            ?: sensorFrame.tof?.let { frame ->
                val validMin = (0 until 64).filter { frame.isZoneValid(it) }.minOfOrNull { frame.distancesMm[it] }
                validMin?.let { "$it mm (${"%.2f".format(it / 1000f)} m)" }
            } ?: "Unavailable"

        Text("Nearest Valid Obstacle: $nearestText", fontWeight = FontWeight.SemiBold)
        TofHeatmapGrid(
            frame = sensorFrame.tof,
            showMetres = false,
            selectedZoneIndex = selectedZone,
            onZoneSelected = { selectedZone = it }
        )

        // IMU Readings
        SectionHeading("IMU Sensor")
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val imu = sensorFrame.imu
                if (imu == null) {
                    Text("IMU telemetry unavailable. Connect glasses to read X, Y, Z.", style = MaterialTheme.typography.bodySmall)
                } else {
                    Text("Accel (m/s²): X=${"%.2f".format(imu.accelX)}  Y=${"%.2f".format(imu.accelY)}  Z=${"%.2f".format(imu.accelZ)}")
                    Text("Gyro (°/s): X=${"%.2f".format(imu.gyroX)}  Y=${"%.2f".format(imu.gyroY)}  Z=${"%.2f".format(imu.gyroZ)}")
                    Text("Orientation: Roll=${"%.1f".format(imu.rollDeg)}° | Pitch=${"%.1f".format(imu.pitchDeg)}°", style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        // Audio, Mic & GPS quick tests
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { viewModel.runAudioTest() },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            ) { Text("Test Audio") }
            OutlinedButton(
                onClick = { viewModel.runMicrophoneCheck() },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            ) { Text("Test Mic") }
            OutlinedButton(
                onClick = { viewModel.refreshLocationAndNetwork() },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            ) { Text("Check GPS") }
        }
        Text(
            text = navState.currentLocation?.let {
                "GPS Working (${it.provider}, ±${it.accuracyMeters.toInt()}m)"
            } ?: "GPS: Not verified / waiting for fix",
            style = MaterialTheme.typography.bodySmall
        )

        lastSingleTest?.let { res ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text("${res.componentName}: ${res.status.label}", fontWeight = FontWeight.Bold)
                    Text(res.details, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        // Run All Tests & Export
        Button(
            onClick = { viewModel.runAllHardwareTests() },
            enabled = !selfTestRunning,
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 52.dp)
        ) {
            Text(if (selfTestRunning) "Running Hardware Tests..." else "Run All Tests")
        }

        selfTestReport?.let { report ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Diagnostic Summary (${report.generatedAtIso})", fontWeight = FontWeight.Bold)
                    report.results.forEach { r ->
                        val color = when (r.status) {
                            ComponentTestStatus.WORKING, ComponentTestStatus.CONNECTED -> SmartVisionColors.Success
                            ComponentTestStatus.ERROR -> SmartVisionColors.Critical
                            else -> SmartVisionColors.Warning
                        }
                        Text("${r.componentName}: ${r.status.label}", fontWeight = FontWeight.SemiBold, color = color)
                        Text("  ${r.details}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { viewModel.exportDiagnosticReport(ReportExportFormat.TXT) },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            ) { Text("Export TXT") }
            OutlinedButton(
                onClick = { viewModel.exportDiagnosticReport(ReportExportFormat.JSON) },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            ) { Text("Export JSON") }
        }

        lastExportPath?.let { path ->
            Text("Saved report: $path", style = MaterialTheme.typography.bodySmall)
        }

        Spacer(modifier = Modifier.height(6.dp))
    }
}
