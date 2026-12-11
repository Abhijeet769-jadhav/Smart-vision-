package com.smartvision.app.presentation.camera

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
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartvision.app.domain.models.AiModelStatus
import com.smartvision.app.presentation.SmartVisionViewModel
import com.smartvision.app.presentation.components.CameraDetectionOverlay
import com.smartvision.app.presentation.components.ConnectionStatusBadge
import com.smartvision.app.presentation.components.SectionHeading
import com.smartvision.app.presentation.theme.SmartVisionColors

@Composable
fun LiveCameraAiScreen(viewModel: SmartVisionViewModel) {
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        viewModel.bindPhoneCameraLifecycle(lifecycleOwner)
    }

    val frame by viewModel.latestCameraFrame.collectAsStateWithLifecycle()
    val metrics by viewModel.cameraMetrics.collectAsStateWithLifecycle()
    val snapshot by viewModel.fusionSnapshot.collectAsStateWithLifecycle()
    val diag by viewModel.detectorDiagnostics.collectAsStateWithLifecycle()
    val isAssistanceActive by viewModel.isAssistanceActive.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            SectionHeading("Live Camera & Local AI")
            ConnectionStatusBadge(metrics.connectionState)
        }

        if (diag.status == AiModelStatus.MODEL_MISSING) {
            Card(colors = CardDefaults.cardColors(containerColor = SmartVisionColors.Warning.copy(alpha = 0.16f))) {
                Text(
                    text = "Local AI Model Missing: ${diag.errorDetail ?: "yolov8n.tflite not bundled in assets/models/"}",
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        CameraDetectionOverlay(
            bitmap = frame?.bitmap,
            detections = if (metrics.connectionState.isOperational) snapshot.detections else emptyList()
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    if (metrics.connectionState.isOperational) viewModel.stopCameraStream()
                    else viewModel.startCameraStream()
                },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            ) {
                Text(if (metrics.connectionState.isOperational) "Stop Camera" else "Start Camera")
            }
            OutlinedButton(
                onClick = { viewModel.toggleWalkingAssistance() },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            ) {
                Text(if (isAssistanceActive) "Stop AI Fusion" else "Start AI Fusion")
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Source: ${frame?.sourceLabel ?: "Camera disconnected"}", fontWeight = FontWeight.Bold)
                Text(
                    if (metrics.width > 0) "Resolution: ${metrics.width}x${metrics.height} | FPS: ${"%.1f".format(metrics.fps)} | Dropped: ${metrics.droppedFrames}"
                    else "Resolution: Unavailable | FPS: -- | Dropped: ${metrics.droppedFrames}"
                )
                Text("AI Status: ${diag.status.label} | YOLO26n ${diag.activeInputSize}p ${diag.quantization} | ${diag.accelerationMode}")
                Text("Tracks: ${snapshot.activeTrackCount} | Latency: ${if (diag.lastInferenceMs > 0) "${diag.lastInferenceMs} ms" else "N/A"} | AI FPS: ${"%.1f".format(diag.aiFps)}")
            }
        }

        SectionHeading("Detected Objects (${if (metrics.connectionState.isOperational) snapshot.detections.size else 0})")
        if (!metrics.connectionState.isOperational) {
            Text(
                text = "Camera disconnected. Connect ESP32 camera or switch to Phone CameraX in Settings.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else if (snapshot.detections.isEmpty()) {
            Text(
                text = "No objects currently above confidence threshold.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            snapshot.detections.forEach { det ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(12.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text(
                                "${det.label.replaceFirstChar { it.uppercase() }} (${(det.confidence * 100).toInt()}%)" +
                                    (det.trackId?.let { " #$it" } ?: ""),
                                fontWeight = FontWeight.Bold
                            )
                            Text("Direction: ${det.direction.name}", style = MaterialTheme.typography.bodySmall)
                        }
                        Text(
                            text = if (det.distanceCertain && det.associatedDistanceMm != null) {
                                val ttc = det.timeToCollisionSec?.let { " | TTC ${"%.1f".format(it)}s" } ?: ""
                                "${"%.2f".format(det.associatedDistanceMm / 1000f)} m$ttc"
                            } else {
                                "Dist uncertain"
                            },
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}
