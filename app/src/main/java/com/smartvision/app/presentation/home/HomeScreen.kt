package com.smartvision.app.presentation.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.presentation.SmartVisionViewModel
import com.smartvision.app.presentation.components.ConnectionStatusBadge
import com.smartvision.app.presentation.components.LargeAccessibleActionCard
import com.smartvision.app.presentation.components.SectionHeading
import com.smartvision.app.presentation.theme.SmartVisionColors

@Composable
fun HomeScreen(
    viewModel: SmartVisionViewModel,
    onOpenAssistance: () -> Unit,
    onOpenNavigate: () -> Unit,
    onOpenVoice: () -> Unit,
    onOpenLiveCamera: () -> Unit,
    onOpenSensorMonitor: () -> Unit,
    onOpenDevices: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val sensorData by viewModel.sensorData.collectAsStateWithLifecycle()
    val cameraMetrics by viewModel.cameraMetrics.collectAsStateWithLifecycle()
    val audioStatus by viewModel.audioStatus.collectAsStateWithLifecycle()
    val isAssistanceActive by viewModel.isAssistanceActive.collectAsStateWithLifecycle()
    val latestHazard by viewModel.latestHazard.collectAsStateWithLifecycle()
    val detectorDiag by viewModel.detectorDiagnostics.collectAsStateWithLifecycle()
    val navState by viewModel.navigationState.collectAsStateWithLifecycle()
    val perf by viewModel.performanceSnapshot.collectAsStateWithLifecycle()
    val wakeState by viewModel.wakeWordState.collectAsStateWithLifecycle()

    val glassesConnected = sensorData.connectionState.isOperational || cameraMetrics.connectionState.isOperational

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "SmartVision",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Empowering Independent Mobility Through Intelligent Vision",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics { contentDescription = "Open Settings" }
            ) {
                Icon(Icons.Default.Settings, contentDescription = null)
            }
        }

        if (!glassesConnected) {
            Card(
                colors = CardDefaults.cardColors(containerColor = SmartVisionColors.Warning.copy(alpha = 0.14f))
            ) {
                Text(
                    text = "SmartVision glasses are not connected. Connect your device to start environmental assistance.",
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        // System Status Summary (real hardware/subsystem state only)
        Card(
            modifier = Modifier.fillMaxWidth(),
            onClick = onOpenDevices,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SectionHeading("SYSTEM STATUS")
                StatusRow("SmartVision Glasses", sensorData.connectionState)
                StatusRow("Camera", cameraMetrics.connectionState)
                StatusTextRow(
                    "Distance Sensor (VL53L5CX)",
                    when {
                        sensorData.tof != null -> "Active (${sensorData.tof?.distancesMm?.size ?: 64} zones)"
                        sensorData.connectionState.isOperational -> "Sensor unavailable"
                        else -> "Not connected"
                    }
                )
                StatusTextRow(
                    "Motion Sensor (LSM6DS0)",
                    when {
                        sensorData.imu != null -> "Active"
                        sensorData.connectionState.isOperational -> "Sensor unavailable"
                        else -> "Not connected"
                    }
                )
                StatusTextRow("Local AI Model", "${detectorDiag.status.label} (${perf.effectiveTier.name} ${perf.targetInputSize}p)")
                StatusTextRow("Wake Word (\"Hey Smart Glasses\")", wakeState.label)
                StatusTextRow(
                    "Bluetooth Earbuds",
                    if (audioStatus.bluetoothConnected) audioStatus.deviceName ?: "Connected" else "Not connected"
                )
                StatusTextRow("Assistance", if (isAssistanceActive) "Active" else "Inactive")
                StatusTextRow("Navigation", navState.status.label)
                sensorData.telemetry?.batteryPercent?.let { pct ->
                    StatusTextRow("Battery", "$pct%")
                }
            }
        }

        if (isAssistanceActive && latestHazard != null) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = SmartVisionColors.Critical.copy(alpha = 0.14f)
                )
            ) {
                Text(
                    text = "Latest Alert: ${latestHazard?.spokenMessage.orEmpty()}",
                    modifier = Modifier.padding(12.dp),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        if (!glassesConnected) {
            LargeAccessibleActionCard(
                title = "CONNECT GLASSES",
                subtitle = "Scan and connect manually in Devices",
                icon = Icons.Default.Bluetooth,
                containerColor = MaterialTheme.colorScheme.secondary,
                contentColor = MaterialTheme.colorScheme.onSecondary,
                onClick = onOpenDevices
            )
        }

        LargeAccessibleActionCard(
            title = if (isAssistanceActive) "STOP ASSISTANCE" else "START ASSISTANCE",
            subtitle = if (isAssistanceActive) "Tap to stop or inspect live status" else "Object, distance, and motion awareness",
            icon = if (isAssistanceActive) Icons.Default.Stop else Icons.AutoMirrored.Filled.DirectionsWalk,
            containerColor = if (isAssistanceActive) SmartVisionColors.Critical else MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            onClick = {
                if (!isAssistanceActive) {
                    viewModel.toggleWalkingAssistance()
                }
                onOpenAssistance()
            }
        )

        LargeAccessibleActionCard(
            title = "START NAVIGATION",
            subtitle = "Pedestrian GPS turn-by-turn guidance",
            icon = Icons.Default.Navigation,
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            onClick = onOpenNavigate
        )

        LargeAccessibleActionCard(
            title = "VOICE COMMAND",
            subtitle = "Speak commands through earbuds or phone mic",
            icon = Icons.Default.Mic,
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onSurface,
            onClick = onOpenVoice
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onOpenLiveCamera,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 56.dp)
            ) {
                Icon(Icons.Default.CameraAlt, contentDescription = null)
                Spacer(modifier = Modifier.width(6.dp))
                Text("Live Camera")
            }
            OutlinedButton(
                onClick = onOpenSensorMonitor,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 56.dp)
            ) {
                Icon(Icons.Default.Sensors, contentDescription = null)
                Spacer(modifier = Modifier.width(6.dp))
                Text("Sensor Monitor")
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
    }
}

@Composable
private fun StatusRow(label: String, state: ConnectionState) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = "$label: ${state.displayName}"
            },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
        ConnectionStatusBadge(state)
    }
}

@Composable
private fun StatusTextRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = "$label: $value"
            },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
