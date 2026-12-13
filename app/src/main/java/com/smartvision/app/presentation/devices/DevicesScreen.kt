package com.smartvision.app.presentation.devices

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import com.smartvision.app.core.config.AppSettings
import com.smartvision.app.presentation.SmartVisionViewModel
import com.smartvision.app.presentation.components.ConnectionStatusBadge
import com.smartvision.app.presentation.components.SectionHeading

@Composable
fun DevicesScreen(viewModel: SmartVisionViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val sensorData by viewModel.sensorData.collectAsStateWithLifecycle()
    val camMetrics by viewModel.cameraMetrics.collectAsStateWithLifecycle()
    val discovered by viewModel.discoveredDevices.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
    val audioStatus by viewModel.audioStatus.collectAsStateWithLifecycle()
    val sensorError by viewModel.sensorLastError.collectAsStateWithLifecycle()

    var ipInput by remember(settings.esp32Host) { mutableStateOf(settings.esp32Host) }
    var selectedHost by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionHeading("SmartVision Glasses (Wi-Fi)")

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Wifi, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("ESP32-S3 Connection", fontWeight = FontWeight.Bold)
                    }
                    ConnectionStatusBadge(sensorData.connectionState)
                }

                OutlinedTextField(
                    value = ipInput,
                    onValueChange = { ipInput = it },
                    label = { Text("Glasses IP Address (Default: ${AppSettings.DEFAULT_ESP32_IP})") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    text = "Sensors: http://${AppSettings.extractHost(ipInput)}/sensors | Stream: :81/stream",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val cleanHost = AppSettings.extractHost(ipInput)
                            viewModel.saveEsp32Ip(cleanHost)
                            viewModel.connectGlasses(selectedHost ?: cleanHost)
                        },
                        enabled = !sensorData.connectionState.isOperational,
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Connect")
                    }
                    OutlinedButton(
                        onClick = { viewModel.disconnectGlasses() },
                        enabled = sensorData.connectionState.isOperational,
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Disconnect")
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val cleanHost = AppSettings.extractHost(ipInput)
                            viewModel.saveEsp32Ip(cleanHost)
                        },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Save IP")
                    }
                    OutlinedButton(
                        onClick = { if (isScanning) viewModel.stopGlassesScan() else viewModel.startGlassesScan() },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(if (isScanning) "Stop Scan" else "Probe Glasses")
                    }
                }

                if (!sensorError.isNullOrBlank()) {
                    Text(
                        text = sensorError.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        if (discovered.isNotEmpty()) {
            SectionHeading("Reachable Glasses Endpoints")
            discovered.forEach { dev ->
                val isSelected = selectedHost == dev.address
                Card(
                    onClick = {
                        selectedHost = dev.address
                        ipInput = dev.address
                    },
                    border = if (isSelected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(dev.name, fontWeight = FontWeight.Bold)
                        Text("Host: ${dev.address}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        SectionHeading("Bluetooth Earbuds")

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Headset, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Earbuds Audio & Mic", fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = { viewModel.refreshAudioDevices() },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh audio status")
                    }
                }

                Text("Status: ${if (audioStatus.bluetoothConnected) "Connected" else "Disconnected"}")
                Text("Active Route: ${audioStatus.activeRouteLabel}", style = MaterialTheme.typography.bodySmall)
                Text(
                    "Microphone: ${if (audioStatus.hasUsableMicrophone) "Available" else "Unavailable"}",
                    style = MaterialTheme.typography.bodySmall
                )

                Button(
                    onClick = { viewModel.openBluetoothSettings() },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Open Android Bluetooth Settings")
                }
            }
        }

        SectionHeading("Hardware Sensor Availability")

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AvailabilityRow(
                    label = "Camera (OV3660)",
                    value = if (camMetrics.connectionState.isOperational) "Working (${camMetrics.width}x${camMetrics.height})" else camMetrics.connectionState.displayName
                )
                AvailabilityRow(
                    label = "Distance Sensor (VL53L5CX)",
                    value = when {
                        sensorData.tof != null -> "Working (64 zones)"
                        sensorData.connectionState.isOperational -> "Unavailable / Invalid"
                        else -> "Disconnected"
                    }
                )
                AvailabilityRow(
                    label = "IMU Sensor",
                    value = when {
                        sensorData.imu != null -> "Working"
                        sensorData.connectionState.isOperational -> "Unavailable / Zero-filled"
                        else -> "Disconnected"
                    }
                )
            }
        }
    }
}

@Composable
private fun AvailabilityRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, fontWeight = FontWeight.Medium)
        Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
