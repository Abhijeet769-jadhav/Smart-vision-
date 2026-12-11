package com.smartvision.app.presentation.assistance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartvision.app.domain.models.ObstacleRiskLevel
import com.smartvision.app.presentation.SmartVisionViewModel
import com.smartvision.app.presentation.components.LargeAccessibleActionCard
import com.smartvision.app.presentation.components.SectionHeading
import com.smartvision.app.presentation.theme.SmartVisionColors

@Composable
fun WalkingAssistanceScreen(viewModel: SmartVisionViewModel) {
    val isActive by viewModel.isAssistanceActive.collectAsStateWithLifecycle()
    val snapshot by viewModel.fusionSnapshot.collectAsStateWithLifecycle()
    val sensorData by viewModel.sensorData.collectAsStateWithLifecycle()
    val cameraMetrics by viewModel.cameraMetrics.collectAsStateWithLifecycle()
    val audioStatus by viewModel.audioStatus.collectAsStateWithLifecycle()
    val navState by viewModel.navigationState.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionHeading("Walking Assistance")

        if (!sensorData.connectionState.isOperational && !cameraMetrics.connectionState.isOperational) {
            Card(
                colors = CardDefaults.cardColors(containerColor = SmartVisionColors.Warning.copy(alpha = 0.14f))
            ) {
                Text(
                    "SmartVision glasses are not connected. Connect your device in Devices to start environmental assistance.",
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        LargeAccessibleActionCard(
            title = if (isActive) "STOP ASSISTANCE" else "START ASSISTANCE",
            subtitle = if (isActive) "Local AI & ToF hazard monitoring active" else "Start real-time obstacle monitoring",
            icon = if (isActive) Icons.Default.Stop else Icons.AutoMirrored.Filled.DirectionsWalk,
            containerColor = if (isActive) SmartVisionColors.Critical else MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            onClick = { viewModel.toggleWalkingAssistance() }
        )

        val hazard = snapshot.activeHazard
        val hazardColor = when (hazard?.riskLevel) {
            ObstacleRiskLevel.CRITICAL -> SmartVisionColors.Critical
            ObstacleRiskLevel.WARNING -> SmartVisionColors.Warning
            ObstacleRiskLevel.AWARENESS -> MaterialTheme.colorScheme.secondary
            else -> MaterialTheme.colorScheme.surfaceVariant
        }
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = hazardColor.copy(alpha = 0.16f))
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Latest Obstacle Status: ${hazard?.riskLevel?.label ?: "Monitoring"}",
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = hazard?.spokenMessage ?: "No active obstacle alert. Continue using your white cane or guide dog.",
                    style = MaterialTheme.typography.bodyLarge
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHeading("Directional Distance (VL53L5CX)")
                val tof = snapshot.tofSummary
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    RegionCard("LEFT", tof?.leftMinMm, Modifier.weight(1f))
                    RegionCard("CENTRE", tof?.centreMinMm, Modifier.weight(1f))
                    RegionCard("RIGHT", tof?.rightMinMm, Modifier.weight(1f))
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHeading("Subsystem Health")
                StatusLine("AI Engine", snapshot.aiModelStatus.label)
                StatusLine(
                    "Distance Sensor",
                    if (snapshot.tofSummary != null) "${sensorData.connectionState.displayName} (${snapshot.tofSummary?.validZoneCount}/64 zones)"
                    else "Sensor unavailable"
                )
                StatusLine(
                    "Motion Sensor",
                    if (snapshot.imuSample != null) "Active" else "Sensor unavailable"
                )
                StatusLine(
                    "Camera Stream",
                    if (cameraMetrics.connectionState.isOperational) "${cameraMetrics.connectionState.displayName} (${"%.1f".format(cameraMetrics.fps)} FPS)"
                    else "Camera disconnected"
                )
                StatusLine("Audio Output", audioStatus.activeRouteLabel)
                StatusLine("Navigation", navState.status.label)
            }
        }

        if (snapshot.degradedReasons.isNotEmpty()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = SmartVisionColors.Warning.copy(alpha = 0.14f))
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Operational Notices", fontWeight = FontWeight.Bold)
                    snapshot.degradedReasons.forEach { reason ->
                        Text("• $reason", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun RegionCard(title: String, mm: Int?, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.defaultMinSize(minHeight = 68.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(title, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            Text(
                text = mm?.let { "${"%.2f".format(it / 1000f)} m" } ?: "--",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = mm?.let { "$it mm" } ?: "Unavailable",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun StatusLine(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, fontWeight = FontWeight.Medium)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
