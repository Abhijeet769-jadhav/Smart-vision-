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
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.DirectionsWalk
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
import com.smartvision.app.presentation.components.SimulationBanner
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
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val sensorData by viewModel.sensorData.collectAsStateWithLifecycle()
    val cameraMetrics by viewModel.cameraMetrics.collectAsStateWithLifecycle()
    val audioStatus by viewModel.audioStatus.collectAsStateWithLifecycle()
    val isAssistanceActive by viewModel.isAssistanceActive.collectAsStateWithLifecycle()
    val latestHazard by viewModel.latestHazard.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header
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
                    text = "Your intelligent walking assistant",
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

        if (settings.hardwareMode.isSimulated) {
            SimulationBanner("Mode: ${settings.hardwareMode.label} — Sensor readings are SIMULATED")
        }

        // Device connectivity summary card
        Card(
            modifier = Modifier.fillMaxWidth(),
            onClick = onOpenDevices,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SectionHeading("DEVICE CONNECTIVITY")
                StatusRow("Smart Glasses", sensorData.connectionState)
                StatusRow(
                    "Bluetooth Earbuds",
                    if (audioStatus.bluetoothConnected) ConnectionState.LIVE else ConnectionState.DISCONNECTED,
                    overrideLabel = if (audioStatus.bluetoothConnected) {
                        audioStatus.deviceName ?: "Connected"
                    } else {
                        "Not Connected"
                    }
                )
                StatusRow("Camera", cameraMetrics.connectionState)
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

        // Primary Actions
        LargeAccessibleActionCard(
            title = if (isAssistanceActive) "STOP WALKING ASSISTANCE" else "START WALKING ASSISTANCE",
            subtitle = if (isAssistanceActive) "Tap to stop or open active assistance view" else "Object and obstacle monitoring",
            icon = if (isAssistanceActive) Icons.Default.Stop else Icons.Default.DirectionsWalk,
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
            title = "NAVIGATE TO DESTINATION",
            subtitle = "Speak or enter destination",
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

        // Secondary diagnostic shortcuts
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
private fun StatusRow(
    label: String,
    state: ConnectionState,
    overrideLabel: String? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = "$label: ${overrideLabel ?: state.displayName}"
            },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
        if (overrideLabel != null && state == ConnectionState.DISCONNECTED) {
            Text(overrideLabel, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            ConnectionStatusBadge(state)
        }
    }
}
