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
import com.smartvision.app.core.config.OperatingHardwareMode
import com.smartvision.app.core.config.WifiTopologyMode
import com.smartvision.app.presentation.SmartVisionViewModel
import com.smartvision.app.presentation.components.ConnectionStatusBadge
import com.smartvision.app.presentation.components.SectionHeading
import java.net.URI

@Composable
fun DevicesScreen(viewModel: SmartVisionViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val sensorData by viewModel.sensorData.collectAsStateWithLifecycle()
    val discovered by viewModel.discoveredDevices.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
    val audioStatus by viewModel.audioStatus.collectAsStateWithLifecycle()
    val camMetrics by viewModel.cameraMetrics.collectAsStateWithLifecycle()

    var cameraUrlInput by remember(settings.esp32CameraUrl) { mutableStateOf(settings.esp32CameraUrl) }
    var selectedAddress by remember { mutableStateOf<String?>(null) }

    val derivedHost = runCatching { URI(cameraUrlInput.trim()).host }.getOrNull() ?: "192.168.4.1"
    val isWifiSensorMode = settings.hardwareMode == OperatingHardwareMode.REAL_HARDWARE_WIFI
    val isBleMode = settings.hardwareMode == OperatingHardwareMode.REAL_HARDWARE

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionHeading("Devices & Connectivity")

        Text(
            text = "Active Mode: ${settings.hardwareMode.label}. Manual connection only.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // Manual Glasses Connection Card (BLE or Wi-Fi All-in-One)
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

                if (isWifiSensorMode) {
                    Text(
                        "Wi-Fi Sensor API: http://$derivedHost:82/api/sensors",
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { if (isScanning) viewModel.stopBleScan() else viewModel.startBleScan() },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(if (isScanning) "Stop Scanning" else "Scan for Devices")
                    }
                    OutlinedButton(
                        onClick = {
                            if (sensorData.connectionState.isOperational) {
                                viewModel.disconnectGlasses()
                            } else {
                                viewModel.connectGlasses(selectedAddress)
                            }
                        },
                        enabled = sensorData.connectionState.isOperational || !isBleMode || selectedAddress != null,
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
                    Text("Reconnect Manually")
                }

                if (discovered.isEmpty()) {
                    Text(
                        text = if (isScanning) "Scanning for actual hardware devices..." else "No devices discovered. Tap Scan for Devices.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text("Discovered Devices (Tap to select)", style = MaterialTheme.typography.labelLarge)
                    discovered.forEach { dev ->
                        val isSelected = selectedAddress == dev.address
                        Card(
                            onClick = { selectedAddress = dev.address },
                            border = if (isSelected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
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
                                Text(
                                    if (dev.rssi != 0) "${dev.rssi} dBm" else "Wi-Fi",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }

                val tel = sensorData.telemetry
                val rssiText = sensorData.rssiDbm?.let { "$it dBm" } ?: "Measurement unavailable"
                Text(
                    "Firmware: ${tel?.firmwareVersion ?: "Unsupported by firmware"} | RSSI: $rssiText",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "VL53L5CX: ${if (tel?.tofReady == true) "Active" else "Sensor unavailable"} | LSM6DS0: ${if (tel?.imuReady == true) "Active" else "Sensor unavailable"}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = if (tel?.batteryPercent != null) {
                        "Battery: ${tel.batteryPercent}% (${tel.batteryVoltageMv ?: "?"} mV)"
                    } else {
                        "Battery telemetry unsupported by firmware."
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

        // Bluetooth Earbuds Card (no automatic pairing)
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
                        if (audioStatus.bluetoothConnected) "Connected" else "Not connected",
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
