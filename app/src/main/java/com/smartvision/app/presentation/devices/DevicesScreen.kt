package com.smartvision.app.presentation.devices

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
import androidx.compose.material.icons.filled.Bluetooth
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
import com.smartvision.app.core.config.WifiTopologyMode
import com.smartvision.app.presentation.SmartVisionViewModel
import com.smartvision.app.presentation.components.ConnectionStatusBadge
import com.smartvision.app.presentation.components.SectionHeading
import com.smartvision.app.presentation.components.SimulationBanner

@Composable
fun DevicesScreen(viewModel: SmartVisionViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val sensorData by viewModel.sensorData.collectAsStateWithLifecycle()
    val discovered by viewModel.discoveredDevices.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
    val audioStatus by viewModel.audioStatus.collectAsStateWithLifecycle()
    val camMetrics by viewModel.cameraMetrics.collectAsStateWithLifecycle()

    var cameraUrlInput by remember(settings.esp32CameraUrl) { mutableStateOf(settings.esp32CameraUrl) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionHeading("Devices & Connectivity")

        if (settings.hardwareMode.isSimulated) {
            SimulationBanner("Current hardware mode: ${settings.hardwareMode.label}. Switch to Real Hardware in Settings > Developer Mode to connect physical ESP32-S3.")
        }

        // BLE Smart Glasses Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Bluetooth, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Smart Glasses (XIAO ESP32-S3)", fontWeight = FontWeight.Bold)
                    }
                    ConnectionStatusBadge(sensorData.connectionState)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { if (isScanning) viewModel.stopBleScan() else viewModel.startBleScan() },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(if (isScanning) "Stop Scan" else "Scan for Glasses")
                    }
                    OutlinedButton(
                        onClick = {
                            if (sensorData.connectionState.isOperational) viewModel.disconnectGlasses()
                            else viewModel.connectGlasses()
                        },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(if (sensorData.connectionState.isOperational) "Disconnect" else "Connect")
                    }
                }

                OutlinedButton(
                    onClick = { viewModel.reconnectGlasses() },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Reconnect Glasses")
                }

                if (discovered.isNotEmpty()) {
                    Text("Discovered Devices", style = MaterialTheme.typography.labelLarge)
                    discovered.forEach { dev ->
                        Card(
                            onClick = { viewModel.connectGlasses(dev.address) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp).fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column {
                                    Text(dev.name, fontWeight = FontWeight.SemiBold)
                                    Text(dev.address, style = MaterialTheme.typography.bodySmall)
                                }
                                Text("${dev.rssi} dBm", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }

                // Telemetry & battery honesty
                val tel = sensorData.telemetry
                Text(
                    "Firmware: ${tel?.firmwareVersion ?: "N/A"} | ToF: ${if (tel?.tofReady == true) "Ready" else "Inactive"} | IMU: ${if (tel?.imuReady == true) "Ready" else "Inactive"}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = if (tel?.batteryPercent != null) {
                        "Battery: ${tel.batteryPercent}% (${tel.batteryVoltageMv ?: "?"} mV)"
                    } else {
                        "Battery telemetry unavailable."
                    },
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        // Wi-Fi Camera Configuration Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Wifi, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Wi-Fi Camera Stream", fontWeight = FontWeight.Bold)
                    }
                    ConnectionStatusBadge(camMetrics.connectionState)
                }

                OutlinedTextField(
                    value = cameraUrlInput,
                    onValueChange = { cameraUrlInput = it },
                    label = { Text("ESP32 Stream URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { viewModel.setEsp32Url(cameraUrlInput) },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Save URL")
                    }
                    Button(
                        onClick = {
                            if (camMetrics.connectionState.isOperational) viewModel.stopCameraStream()
                            else viewModel.startCameraStream()
                        },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(if (camMetrics.connectionState.isOperational) "Stop Stream" else "Start Stream")
                    }
                }
                Text("Topology: ${settings.wifiTopology.label}", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    WifiTopologyMode.entries.forEach { mode ->
                        OutlinedButton(
                            onClick = { viewModel.setWifiTopology(mode) },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(
                                text = when (mode) {
                                    WifiTopologyMode.ESP32_SOFT_AP -> "SoftAP"
                                    WifiTopologyMode.SMARTPHONE_HOTSPOT -> "Hotspot"
                                    WifiTopologyMode.SHARED_WIFI -> "Shared"
                                },
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }

        // Bluetooth Earbuds Card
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
                        Text("Bluetooth Earbuds & Audio", fontWeight = FontWeight.Bold)
                    }
                    Text(
                        if (audioStatus.bluetoothConnected) "Connected" else "Not Connected",
                        fontWeight = FontWeight.Bold
                    )
                }
                Text("Active Route: ${audioStatus.activeRouteLabel}", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Usable Mic: ${if (audioStatus.hasUsableMicrophone) "Yes" else "No"} | TTS: ${if (audioStatus.ttsReady) "Ready" else "Unavailable"}",
                    style = MaterialTheme.typography.bodySmall
                )
                audioStatus.errorMessage?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { viewModel.refreshAudioDevices() },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Refresh Audio")
                    }
                    Button(
                        onClick = { viewModel.speakAudioTest() },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Test Audio")
                    }
                }
            }
        }
    }
}
