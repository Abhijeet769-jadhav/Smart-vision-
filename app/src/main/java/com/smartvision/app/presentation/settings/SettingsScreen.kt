package com.smartvision.app.presentation.settings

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
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartvision.app.BuildConfig
import com.smartvision.app.core.config.AppThemeMode
import com.smartvision.app.core.config.DistanceThresholdsCm
import com.smartvision.app.core.config.OperatingHardwareMode
import com.smartvision.app.core.config.WarningVerbosity
import com.smartvision.app.presentation.SmartVisionViewModel
import com.smartvision.app.presentation.components.SectionHeading

@Composable
fun SettingsScreen(
    viewModel: SmartVisionViewModel,
    onOpenHardwareLab: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenAbout: () -> Unit
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val permissions by viewModel.permissions.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionHeading("Settings")

        // 1. Accessibility & Display
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Accessibility & Display", fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AppThemeMode.entries.forEach { mode ->
                        OutlinedButton(
                            onClick = { viewModel.setThemeMode(mode) },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(mode.name.lowercase().replaceFirstChar { it.uppercase() })
                        }
                    }
                }
                SwitchSetting("High Contrast Mode", settings.highContrastMode) { viewModel.setHighContrast(it) }
                SwitchSetting("Large Text Support", settings.largeTypographyMode) { viewModel.setLargeTypography(it) }
                SwitchSetting("Reduced Motion", settings.reducedMotion) { viewModel.setReducedMotion(it) }
                SwitchSetting("Haptic Hazard Feedback", settings.hapticFeedbackEnabled) { viewModel.setHapticFeedback(it) }
            }
        }

        // 2. Voice & Audio
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Voice & Audio", fontWeight = FontWeight.Bold)
                Text("Speech Rate: ${"%.1f".format(settings.ttsSpeechRate)}x")
                Slider(
                    value = settings.ttsSpeechRate,
                    onValueChange = { viewModel.setTtsRate(it) },
                    valueRange = 0.6f..1.6f
                )
                Text("Speech Pitch: ${"%.1f".format(settings.ttsSpeechPitch)}x")
                Slider(
                    value = settings.ttsSpeechPitch,
                    onValueChange = { viewModel.setTtsPitch(it) },
                    valueRange = 0.7f..1.5f
                )
                Text("Warning Verbosity: ${settings.warningVerbosity.label}", fontWeight = FontWeight.Medium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WarningVerbosity.entries.forEach { verb ->
                        OutlinedButton(
                            onClick = { viewModel.setWarningVerbosity(verb) },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(verb.label)
                        }
                    }
                }
                OutlinedButton(
                    onClick = { viewModel.speakAudioTest() },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Test Voice Output")
                }
            }
        }

        // 3. Assistance Preferences
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Assistance Preferences", fontWeight = FontWeight.Bold)
                Text("AI Detection Confidence: ${(settings.detectionConfidenceThreshold * 100).toInt()}%")
                Slider(
                    value = settings.detectionConfidenceThreshold,
                    onValueChange = { viewModel.setDetectionConfidence(it) },
                    valueRange = 0.25f..0.85f
                )
                Text("Alert Cooldown: ${settings.alertCooldownMs} ms")
                Slider(
                    value = settings.alertCooldownMs.toFloat(),
                    onValueChange = { viewModel.setAlertCooldown(it.toLong()) },
                    valueRange = 1000f..5000f
                )
                Text(
                    "Distance Thresholds: Critical < ${settings.distanceThresholdsCm.criticalCm} cm, Warning < ${settings.distanceThresholdsCm.warningCm} cm, Awareness < ${settings.distanceThresholdsCm.awarenessCm} cm",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = { viewModel.setDistanceThresholds(DistanceThresholdsCm(40, 80, 160)) },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) { Text("Indoor") }
                    OutlinedButton(
                        onClick = { viewModel.setDistanceThresholds(DistanceThresholdsCm(50, 100, 200)) },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) { Text("Default") }
                    OutlinedButton(
                        onClick = { viewModel.setDistanceThresholds(DistanceThresholdsCm(70, 140, 250)) },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) { Text("Outdoor") }
                }
            }
        }

        // 4. Device Settings
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Device Settings", fontWeight = FontWeight.Bold)
                OperatingHardwareMode.entries.forEach { mode ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = settings.hardwareMode == mode,
                            onClick = { viewModel.setHardwareMode(mode) }
                        )
                        Text(mode.label, modifier = Modifier.weight(1f))
                    }
                }
                Text("Camera URL: ${settings.esp32CameraUrl}", style = MaterialTheme.typography.bodySmall)
                Text("Wi-Fi Topology: ${settings.wifiTopology.label}", style = MaterialTheme.typography.bodySmall)
            }
        }

        // 5. Navigation Settings
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Navigation Settings", fontWeight = FontWeight.Bold)
                Text(
                    text = if (BuildConfig.ORS_API_KEY.isNotBlank()) "OpenRouteService API: Configured"
                    else "OpenRouteService API: Not configured (set ORS_API_KEY in local.properties)",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = if (BuildConfig.MAPLIBRE_STYLE_URL.isNotBlank()) "MapLibre Tiles: Configured"
                    else "MapLibre Tiles: Not configured (set MAPLIBRE_STYLE_URL in local.properties)",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        // 6. Privacy & Permissions
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Privacy & Permissions", fontWeight = FontWeight.Bold)
                Text(
                    "Permissions — BLE: ${yesNo(permissions.bluetoothGranted)}, Location: ${yesNo(permissions.locationGranted)}, Mic: ${yesNo(permissions.microphoneGranted)}, Camera: ${yesNo(permissions.cameraGranted)}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Camera frames are processed locally on-device with Google LiteRT. No images or mic recordings are uploaded to cloud AI.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(
                    onClick = { viewModel.clearSerialLogs() },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Clear Local Diagnostic Logs")
                }
            }
        }

        // 7. Hardware Testing Lab
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SwitchSetting("Developer Mode", settings.developerModeEnabled) {
                    viewModel.setDeveloperMode(it)
                }
                if (settings.developerModeEnabled) {
                    Button(
                        onClick = onOpenHardwareLab,
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 54.dp)
                    ) {
                        Icon(Icons.Default.Build, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Hardware Testing Lab")
                    }
                    OutlinedButton(
                        onClick = onOpenDiagnostics,
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 50.dp)
                    ) {
                        Icon(Icons.Default.BugReport, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Developer Diagnostics")
                    }
                } else {
                    Text(
                        "Enable Developer Mode to access the Hardware Testing Lab and Diagnostics.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        // 8. About SmartVision
        Button(
            onClick = onOpenAbout,
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 54.dp)
        ) {
            Icon(Icons.Default.Info, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("About SmartVision")
        }
    }
}

private fun yesNo(granted: Boolean): String = if (granted) "Granted" else "Needed"

@Composable
private fun SwitchSetting(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
