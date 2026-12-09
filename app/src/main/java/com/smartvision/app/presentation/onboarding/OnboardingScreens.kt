package com.smartvision.app.presentation.onboarding

import android.os.Build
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartvision.app.core.permissions.PermissionHelper
import com.smartvision.app.presentation.SmartVisionViewModel
import com.smartvision.app.presentation.components.SectionHeading
import com.smartvision.app.presentation.theme.SmartVisionColors
import kotlinx.coroutines.delay

@Composable
fun SplashScreen(
    viewModel: SmartVisionViewModel,
    onReady: (onboardingDone: Boolean) -> Unit
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val ttsReady by viewModel.ttsReady.collectAsStateWithLifecycle()

    LaunchedEffect(settings.onboardingCompleted) {
        delay(650L)
        onReady(settings.onboardingCompleted)
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = SmartVisionColors.Primary
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Default.Visibility,
                contentDescription = "SmartVision smart glasses icon",
                tint = SmartVisionColors.AccentContainer,
                modifier = Modifier.size(84.dp)
            )
            Spacer(modifier = Modifier.height(20.dp))
            Text(
                text = "SmartVision",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onPrimary,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "V1.0 Assistive Walking & Navigation Prototype",
                style = MaterialTheme.typography.bodyLarge,
                color = SmartVisionColors.PrimaryContainer
            )
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = if (ttsReady) "Voice guidance ready..." else "Initializing local perception & audio...",
                style = MaterialTheme.typography.bodyMedium,
                color = SmartVisionColors.AccentContainer
            )
        }
    }
}

@Composable
fun FirstTimeSetupScreen(
    viewModel: SmartVisionViewModel,
    onFinish: () -> Unit
) {
    val permissions by viewModel.permissions.collectAsStateWithLifecycle()
    val ttsReady by viewModel.ttsReady.collectAsStateWithLifecycle()

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshPermissions()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SectionHeading("Welcome to SmartVision V1.0")
        Text(
            text = "SmartVision pairs IoT smart glasses (camera, ToF distance, IMU) with on-device AI and Bluetooth earbuds to provide real-time obstacle awareness and pedestrian GPS guidance.",
            style = MaterialTheme.typography.bodyLarge
        )

        Card(
            colors = CardDefaults.cardColors(containerColor = SmartVisionColors.Warning.copy(alpha = 0.12f))
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.Top
            ) {
                Icon(Icons.Default.Warning, contentDescription = null, tint = SmartVisionColors.Warning)
                Spacer(modifier = Modifier.size(10.dp))
                Column {
                    Text("Prototype Safety Notice", fontWeight = FontWeight.Bold)
                    Text(
                        "Experimental assistive aid only. Always use your white cane, guide dog, and standard mobility skills. Do not rely on SmartVision for stairs, potholes, drop-offs, or street crossings.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }

        SectionHeading("Required Permissions")
        PermissionRow("Bluetooth (Smart Glasses BLE & Earbuds)", permissions.bluetoothGranted)
        PermissionRow("Location (Pedestrian GPS Navigation)", permissions.locationGranted)
        PermissionRow("Microphone (Voice Commands)", permissions.microphoneGranted)
        PermissionRow("Camera (Phone Testing Mode)", permissions.cameraGranted)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PermissionRow("Notifications (Background Assistance)", permissions.notificationsGranted)
        }

        Button(
            onClick = { launcher.launch(PermissionHelper.allOnboardingPermissions()) },
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 56.dp)
        ) {
            Icon(Icons.Default.Security, contentDescription = null)
            Spacer(modifier = Modifier.size(8.dp))
            Text("Grant Permissions")
        }

        Card {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.AccessibilityNew, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                Spacer(modifier = Modifier.size(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Text-to-Speech & TalkBack", fontWeight = FontWeight.Bold)
                    Text(
                        if (ttsReady) "Android TTS is active and ready." else "Initializing speech engine...",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                OutlinedButton(
                    onClick = { viewModel.speakAudioTest() },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Test Voice")
                }
            }
        }

        Button(
            onClick = {
                viewModel.completeOnboarding()
                onFinish()
            },
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 60.dp)
        ) {
            Text("Continue to SmartVision", style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun PermissionRow(label: String, granted: Boolean) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = "$label: ${if (granted) "Granted" else "Not granted"}"
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.Warning,
                    contentDescription = null,
                    tint = if (granted) SmartVisionColors.Success else SmartVisionColors.Warning,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.size(4.dp))
                Text(
                    text = if (granted) "Granted" else "Needed",
                    color = if (granted) SmartVisionColors.Success else SmartVisionColors.Warning,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }
    }
}
