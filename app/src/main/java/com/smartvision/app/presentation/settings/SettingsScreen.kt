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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import com.smartvision.app.core.config.AppThemeMode
import com.smartvision.app.core.config.DistanceThresholdsCm
import com.smartvision.app.presentation.SmartVisionViewModel
import com.smartvision.app.presentation.components.SectionHeading

@Composable
fun SettingsScreen(
    viewModel: SmartVisionViewModel,
    onOpenHardwareLab: () -> Unit,
    onOpenDiagnostics: () -> Unit
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionHeading("Settings & Accessibility")

        // Speech & Alert Tuning
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Voice & Alert Sensitivity", fontWeight = FontWeight.Bold)
                Text("Language: English (Architecture prepared for Hindi & Marathi)")
                Text("Speech Rate: ${"%.1f".format(settings.ttsSpeechRate)}x")
                Slider(
                    value = settings.ttsSpeechRate,
                    onValueChange = { viewModel.setTtsRate(it) },
                    valueRange = 0.6f..1.6f
                )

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
                    "Experimental Distance Thresholds: Critical < ${settings.distanceThresholdsCm.criticalCm} cm, Warning < ${settings.distanceThresholdsCm.warningCm} cm, Awareness < ${settings.distanceThresholdsCm.awarenessCm} cm",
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

        // Accessibility & Theme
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
                SwitchSetting("Large Typography", settings.largeTypographyMode) { viewModel.setLargeTypography(it) }
                SwitchSetting("Reduced Motion", settings.reducedMotion) { viewModel.setReducedMotion(it) }
            }
        }

        // Privacy
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Privacy & Local Processing", fontWeight = FontWeight.Bold)
                Text(
                    "Camera frames are processed strictly on-device. No video recording, mic audio storage, or cloud AI inference is performed.",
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

        // Developer Mode Gate -> Hardware Testing Lab + Developer Diagnostics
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
                        Text("Developer Diagnostics & Modes")
                    }
                } else {
                    Text(
                        "Enable Developer Mode to access the Hardware Testing Lab (Serial Monitor, Serial Plotter, Self-Tests) and Simulation/Hardware mode switching.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        // About
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("About SmartVision", fontWeight = FontWeight.Bold)
                Text("Version: V1.0 Functional Prototype")
                Text("Target Hardware: Seeed Studio XIAO ESP32-S3 Sense + VL53L5CX + LSM6DS0")
                Text(
                    "Safety Disclaimer: Experimental assistive prototype. Must supplement, never replace, a white cane or guide dog.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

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
