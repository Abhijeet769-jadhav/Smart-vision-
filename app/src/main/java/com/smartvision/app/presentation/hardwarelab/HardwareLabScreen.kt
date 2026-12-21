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
    val engDiag by viewModel.engineeringDiagnostics.collectAsStateWithLifecycle()
    val traceEntries by viewModel.decisionTraceEntries.collectAsStateWithLifecycle()
    val shadowFusion by viewModel.shadowFusionEnabled.collectAsStateWithLifecycle()
    val contextReview by viewModel.contextReviewSnapshot.collectAsStateWithLifecycle()
    val calAssistant by viewModel.calibrationAssistantState.collectAsStateWithLifecycle()
    val recordingPath by viewModel.recordingSessionPath.collectAsStateWithLifecycle()
    val calMsg by viewModel.lastCalibrationMessage.collectAsStateWithLifecycle()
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
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Sensors:", style = MaterialTheme.typography.bodyMedium)
                        ConnectionStatusBadge(sensorFrame.connectionState)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Camera:", style = MaterialTheme.typography.bodyMedium)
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
                    val streamActive = camMetrics.connectionState == com.smartvision.app.domain.models.ConnectionState.LIVE ||
                        camMetrics.connectionState == com.smartvision.app.domain.models.ConnectionState.CONNECTING ||
                        camMetrics.connectionState == com.smartvision.app.domain.models.ConnectionState.STALE ||
                        camMetrics.connectionState == com.smartvision.app.domain.models.ConnectionState.DEGRADED
                    Button(
                        onClick = {
                            if (streamActive) {
                                viewModel.stopCameraStream()
                            } else if (settings.hardwareMode == OperatingHardwareMode.PHONE_CAMERA_ONLY && !permissions.cameraGranted) {
                                camPermLauncher.launch(Manifest.permission.CAMERA)
                            } else {
                                viewModel.startCameraStream()
                            }
                        },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(if (streamActive) "Stop Stream" else "Start Stream")
                    }
                }
            }
        }

        // Live Camera Preview + Real Object Detection Test
        val overlayDetections = if (lastTestDetections.isNotEmpty()) lastTestDetections else fusionSnapshot.detections
        CameraDetectionOverlay(bitmap = latestFrame?.bitmap, detections = overlayDetections)

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val frameStatus = when {
                    camMetrics.connectionState == com.smartvision.app.domain.models.ConnectionState.LIVE && camMetrics.width > 0 ->
                        "${camMetrics.width}x${camMetrics.height} @ ${"%.1f".format(camMetrics.fps)} FPS"
                    camMetrics.connectionState == com.smartvision.app.domain.models.ConnectionState.STALE ->
                        camMetrics.errorMessage ?: "Stream stalled — reconnecting"
                    camMetrics.connectionState == com.smartvision.app.domain.models.ConnectionState.CONNECTING ->
                        camMetrics.errorMessage ?: "Connecting / waiting for frame..."
                    camMetrics.connectionState == com.smartvision.app.domain.models.ConnectionState.ERROR ->
                        camMetrics.errorMessage ?: "Connection lost — retrying..."
                    else -> "No frame"
                }
                Text(
                    "Camera: ${camMetrics.connectionState.displayName} | $frameStatus",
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

        // Engineering Diagnostics (Test tab only; recording/replay deferred)
        SectionHeading("Engineering Diagnostics")
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(
                    onClick = { viewModel.refreshEngineeringDiagnostics() },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                ) { Text("Refresh Diagnostics") }
                Text(
                    "Recording: ${if (recordingPath != null) "Session saved ($recordingPath)" else "Off (opt-in JSONL, no mic/media by default)"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { viewModel.startOptInRecording() },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) { Text("Record") }
                    OutlinedButton(
                        onClick = { viewModel.stopOptInRecording() },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) { Text("Stop Rec") }
                    OutlinedButton(
                        onClick = { viewModel.deleteLastRecordedSession() },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) { Text("Delete") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = shadowFusion,
                        onClick = { viewModel.setShadowFusionEnabled(!shadowFusion) },
                        label = { Text("Shadow 2D Fusion") }
                    )
                    FilterChip(
                        selected = settings.calibration.zoneMapping.flipHorizontal,
                        onClick = { viewModel.toggleTofFlipHorizontal() },
                        label = { Text("Flip H") }
                    )
                    FilterChip(
                        selected = settings.calibration.zoneMapping.flipVertical,
                        onClick = { viewModel.toggleTofFlipVertical() },
                        label = { Text("Flip V") }
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { viewModel.captureImuBias() },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) { Text("IMU Bias") }
                    OutlinedButton(
                        onClick = { viewModel.zeroImuReference() },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) { Text("Zero Ref") }
                    OutlinedButton(
                        onClick = { viewModel.rollbackCalibration() },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) { Text("Reset Cal") }
                }
                calMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold) }
                fusionSnapshot.shadowComparisonNote?.let {
                    Text("Shadow: $it", style = MaterialTheme.typography.bodySmall)
                }
                if (traceEntries.isNotEmpty()) {
                    Text(
                        "Recent Trace (${traceEntries.size}): " + traceEntries.takeLast(3).joinToString(" | ") { e ->
                            "${e.hazardId ?: "-"}:${e.riskBefore}->${e.riskAfter}${e.suppressionReason?.let { "($it)" } ?: ""}"
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                engDiag?.let { d ->
                    Text(
                        "Clock: ${d.hardwareCaptureTimestampStatus}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "Timestamp Src: ${d.timestampSource} | Android Seq: ${d.androidResponseSequence}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "Health: ${d.sensorHealthSummary}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text("Network: ${d.selectedNetworkInfo}", style = MaterialTheme.typography.bodySmall)
                    Text(
                        "Sensor Age: ${d.sensorFreshnessMs?.let { "$it ms" } ?: "Unknown"} | HTTP: ${d.sensorHttpLatencyMs} ms",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "Wi-Fi Err/Rec/Identical: ${d.consecutiveSensorErrors} / ${d.totalWifiRecoveries} / ${d.identicalSensorPayloadCount}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "Camera Age (SOI): ${d.cameraFrameAgeMs?.let { "$it ms" } ?: "Unknown"} | Decode: ${d.cameraDecodeLatencyMs} ms | Retries: ${d.cameraRetryCount}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "Inference: ${d.inferenceLatencyMs} ms (${"%.1f".format(d.aiFps)} FPS) | ${d.activeResolution}p ${d.accelerationBackend} | in=${d.modelInputDataType} out=${d.modelOutputDataType}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "Hazard: ${d.hazardRiskLevel} / ${d.hazardDirection} | obj=${d.hazardObjectLabel ?: "none"} | dist=${d.hazardDistanceMm?.let { "$it mm" } ?: "none"} | reliable=${d.hazardDistanceReliable}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "Hazard->TTS Dispatch: ${d.lastHazardToTtsDispatchMs} ms",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "Raw ToF (mm): ${d.rawTofDistancesMm?.joinToString(",") ?: "Unavailable"}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "Raw ToF Validity: ${d.rawTofValidity?.joinToString(",") ?: "Unavailable"}",
                        style = MaterialTheme.typography.bodySmall
                    )
                } ?: Text(
                    "Tap Refresh Diagnostics or Export TXT/JSON to snapshot live telemetry.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        // Calibration Assistant (Legacy Fixed Firmware — Android-side only)
        SectionHeading("Calibration Assistant (Legacy Firmware)")
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "Status: ${if (settings.calibration.calibrationVerified) "VERIFIED" else "UNVERIFIED"} | IMU Units: ${calAssistant.detectedUnitLabel} | Gravity Axis: ${calAssistant.gravityAxisLabel}",
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.bodySmall
                )
                Text(calAssistant.gravityCheckMessage, style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { viewModel.verifyGravityAndUnits() },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) { Text("Verify Gravity") }
                    OutlinedButton(
                        onClick = { viewModel.cycleCalibrationReferenceMm() },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) { Text("Ref: ${calAssistant.referenceDistanceMm} mm") }
                }
                Text("Record physical target at ${calAssistant.referenceDistanceMm} mm:", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { viewModel.recordCalibrationTarget("LEFT") },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) { Text("Rec L") }
                    OutlinedButton(
                        onClick = { viewModel.recordCalibrationTarget("CENTRE") },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) { Text("Rec C") }
                    OutlinedButton(
                        onClick = { viewModel.recordCalibrationTarget("RIGHT") },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) { Text("Rec R") }
                }
                if (calAssistant.measurements.isNotEmpty()) {
                    val mText = listOf("LEFT", "CENTRE", "RIGHT").mapNotNull { side ->
                        calAssistant.measurements[side]?.let { "$side=${it.measuredMm}mm(err=${it.errorMm})" }
                    }.joinToString(" | ")
                    Text(
                        "$mText | Mean|err|=${calAssistant.meanAbsResidualMm?.let { "%.0f mm".format(it) } ?: "N/A"}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = { viewModel.adjustCameraTofHorizontalOffset(-0.02f) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("Offset -") }
                    Text(
                        "Cam→ToF Offset: ${"%.2f".format(calAssistant.horizontalOffsetFraction)}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = { viewModel.adjustCameraTofHorizontalOffset(0.02f) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("Offset +") }
                }
                Text(calAssistant.statusMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { viewModel.saveVerifiedCalibration() },
                        enabled = calAssistant.canMarkVerified,
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) { Text("Save Verified") }
                    OutlinedButton(
                        onClick = { viewModel.rollbackCalibration() },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) { Text("Reset Cal") }
                }
            }
        }

        // Context Review (Silent Comparison Mode — zero audio, no steering)
        SectionHeading("Context Review (Silent Comparison)")
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Mode: ${contextReview.mode} | Status: ${contextReview.status}",
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Confidence: ${contextReview.confidenceLevel} | Timestamp Src: ${contextReview.timestampSource} | Android Seq: ${contextReview.androidResponseSequence}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Proposal: ${contextReview.proposal} (${contextReview.reason}) | Live Risk: ${contextReview.liveBaselineRisk} | Audio ID: ${contextReview.liveAudioEventId ?: "none"}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Track: ${contextReview.trackId ?: "-"} | Zone: ${contextReview.zone ?: "-"} | Samples: ${contextReview.samples ?: "-"} | Trend: ${contextReview.trend ?: "UNKNOWN"} | Path: ${contextReview.path ?: "UNKNOWN"}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Closing Speed: ${contextReview.closingSpeedDisplay()} | Freshness: ${contextReview.sourceFreshness}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Queue Drops: ${contextReview.queueDrops} | Queue Age: ${contextReview.queueAgeMs} ms | Processing: ${contextReview.processingMs} ms | Episodes: ${contextReview.episodeCount}",
                    style = MaterialTheme.typography.bodySmall
                )
                if (!contextReview.calibrationVerified && contextReview.missingFields.isNotEmpty()) {
                    Text(
                        "Missing Physical Calibration: ${contextReview.missingFields.joinToString(", ")}",
                        style = MaterialTheme.typography.bodySmall,
                        color = SmartVisionColors.Warning
                    )
                }
                contextReview.lastError?.let { err ->
                    Text(
                        "Last Error (contained): $err",
                        style = MaterialTheme.typography.bodySmall,
                        color = SmartVisionColors.Critical
                    )
                }
                OutlinedButton(
                    onClick = { viewModel.runSyntheticContextCheck() },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Run Synthetic Context Check (Test Only)")
                }
                contextReview.syntheticCheckSummary?.let { summary ->
                    Text(
                        summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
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
