package com.smartvision.app.presentation.home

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartvision.app.audio.SpeechRecognitionState
import com.smartvision.app.core.config.OperatingHardwareMode
import com.smartvision.app.core.permissions.PermissionHelper
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.presentation.SmartVisionViewModel
import com.smartvision.app.presentation.components.ConnectionStatusBadge
import com.smartvision.app.presentation.components.LargeAccessibleActionCard
import com.smartvision.app.presentation.theme.SmartVisionColors

@Composable
fun HomeScreen(
    viewModel: SmartVisionViewModel,
    onOpenNavigate: () -> Unit,
    onOpenDevices: () -> Unit
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val permissions by viewModel.permissions.collectAsStateWithLifecycle()
    val sensorData by viewModel.sensorData.collectAsStateWithLifecycle()
    val cameraMetrics by viewModel.cameraMetrics.collectAsStateWithLifecycle()
    val audioStatus by viewModel.audioStatus.collectAsStateWithLifecycle()
    val isAssistanceActive by viewModel.isAssistanceActive.collectAsStateWithLifecycle()
    val latestHazard by viewModel.latestHazard.collectAsStateWithLifecycle()
    val lastGuidanceError by viewModel.lastGuidanceError.collectAsStateWithLifecycle()
    val sensorLastError by viewModel.sensorLastError.collectAsStateWithLifecycle()
    val speechState by viewModel.speechState.collectAsStateWithLifecycle()
    val speechTranscript by viewModel.speechTranscript.collectAsStateWithLifecycle()
    val speechError by viewModel.speechError.collectAsStateWithLifecycle()

    val permLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshPermissions()
    }

    val glassesOperational = sensorData.connectionState.isOperational || cameraMetrics.connectionState.isOperational
    val activeError = lastGuidanceError ?: speechError ?: sensorLastError

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "SmartVision",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold
        )

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {},
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Glasses", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    ConnectionStatusBadge(sensorData.connectionState)
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {},
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Earbuds Audio", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    Text(
                        text = if (audioStatus.bluetoothConnected) {
                            audioStatus.deviceName ?: "Connected"
                        } else {
                            "Not connected"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (audioStatus.bluetoothConnected) SmartVisionColors.Success else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {},
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Walking Assistance", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    Text(
                        text = if (isAssistanceActive) "Active" else "Inactive",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (isAssistanceActive) SmartVisionColors.Success else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (!glassesOperational && settings.hardwareMode == OperatingHardwareMode.REAL_HARDWARE_WIFI) {
            Card(
                modifier = Modifier.fillMaxWidth(),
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

        if (!activeError.isNullOrBlank()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = SmartVisionColors.Critical.copy(alpha = 0.14f))
            ) {
                Text(
                    text = activeError,
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        if (isAssistanceActive && latestHazard != null) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = SmartVisionColors.Critical.copy(alpha = 0.16f))
            ) {
                Text(
                    text = latestHazard?.spokenMessage.orEmpty(),
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        if (!permissions.allCoreGranted) {
            Button(
                onClick = { permLauncher.launch(PermissionHelper.allOnboardingPermissions()) },
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 52.dp)
            ) {
                Icon(Icons.Default.Security, contentDescription = null)
                Spacer(modifier = Modifier.padding(horizontal = 4.dp))
                Text("Grant Required Permissions")
            }
        }

        LargeAccessibleActionCard(
            title = if (isAssistanceActive) "Stop Assistance" else "Start Assistance",
            subtitle = if (isAssistanceActive) {
                "Tap to stop obstacle monitoring"
            } else {
                "Real-time object, distance, and motion warnings"
            },
            icon = if (isAssistanceActive) Icons.Default.Stop else Icons.AutoMirrored.Filled.DirectionsWalk,
            containerColor = if (isAssistanceActive) SmartVisionColors.Critical else MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            onClick = { viewModel.toggleWalkingAssistance() }
        )

        LargeAccessibleActionCard(
            title = "Navigate",
            subtitle = "Pedestrian walking directions in Google Maps",
            icon = Icons.Default.Navigation,
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            onClick = onOpenNavigate
        )

        val listeningNow = speechState == SpeechRecognitionState.LISTENING || speechState == SpeechRecognitionState.PROCESSING
        LargeAccessibleActionCard(
            title = if (listeningNow) "Stop Voice Input" else "Voice Command",
            subtitle = when {
                listeningNow -> "Listening for command..."
                speechTranscript.isNotBlank() -> "Heard: \"$speechTranscript\""
                else -> "Tap to speak a command"
            },
            icon = Icons.Default.Mic,
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onSurface,
            onClick = {
                if (!permissions.microphoneGranted) {
                    permLauncher.launch(arrayOf(android.Manifest.permission.RECORD_AUDIO))
                } else if (listeningNow) {
                    viewModel.stopVoiceListening()
                } else {
                    viewModel.startVoiceListening()
                }
            }
        )

        if (!glassesOperational) {
            LargeAccessibleActionCard(
                title = "Connect Glasses",
                subtitle = "Open Devices to configure IP (${settings.esp32Host}) and connect",
                icon = Icons.Default.Devices,
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurface,
                onClick = onOpenDevices
            )
        }

        Spacer(modifier = Modifier.height(4.dp))
    }
}
