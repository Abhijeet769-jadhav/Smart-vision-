package com.smartvision.app.presentation.navigation

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartvision.app.audio.SpeechRecognitionState
import com.smartvision.app.presentation.SmartVisionViewModel
import com.smartvision.app.presentation.components.SectionHeading
import com.smartvision.app.presentation.theme.SmartVisionColors
import kotlin.math.roundToInt

@Composable
fun NavigationScreen(viewModel: SmartVisionViewModel) {
    val navState by viewModel.navigationState.collectAsStateWithLifecycle()
    val isAssistanceActive by viewModel.isAssistanceActive.collectAsStateWithLifecycle()
    val permissions by viewModel.permissions.collectAsStateWithLifecycle()
    val speechState by viewModel.speechState.collectAsStateWithLifecycle()
    val speechError by viewModel.speechError.collectAsStateWithLifecycle()

    var destinationText by remember { mutableStateOf("") }

    val permLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshPermissions()
        viewModel.refreshLocationAndNetwork()
    }

    LaunchedEffect(Unit) {
        viewModel.refreshLocationAndNetwork()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionHeading("Walking Navigation")

        OutlinedTextField(
            value = destinationText,
            onValueChange = { destinationText = it },
            label = { Text("Enter destination") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        val listening = speechState == SpeechRecognitionState.LISTENING || speechState == SpeechRecognitionState.PROCESSING
        OutlinedButton(
            onClick = {
                if (!permissions.microphoneGranted) {
                    permLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                } else if (listening) {
                    viewModel.stopVoiceListening()
                } else {
                    viewModel.startVoiceListening { spokenDest ->
                        destinationText = spokenDest
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 52.dp)
        ) {
            Icon(Icons.Default.Mic, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text(if (listening) "Listening for destination..." else "Speak Destination")
        }

        Button(
            onClick = { viewModel.startWalkingNavigation(destinationText) },
            enabled = destinationText.isNotBlank(),
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 56.dp)
        ) {
            Icon(Icons.Default.Navigation, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Start Walking Navigation")
        }

        OutlinedButton(
            onClick = { viewModel.openGoogleMapsApp() },
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 52.dp)
        ) {
            Icon(Icons.Default.Map, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Open Google Maps")
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "Walking Assistance: ${if (isAssistanceActive) "Active (runs concurrently in background)" else "Inactive"}",
                    fontWeight = FontWeight.Bold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val loc = navState.currentLocation
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (loc != null) {
                                "GPS: ${"%.5f".format(loc.point.latitude)}, ${"%.5f".format(loc.point.longitude)} (±${loc.accuracyMeters.roundToInt()}m)"
                            } else if (!permissions.locationGranted) {
                                "GPS permission required"
                            } else {
                                "GPS: Waiting for fix..."
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            text = "Internet: ${if (navState.internetAvailable) "Online" else "Unavailable"}",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    IconButton(
                        onClick = {
                            if (!permissions.locationGranted) {
                                permLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION))
                            } else {
                                viewModel.refreshLocationAndNetwork()
                            }
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics { contentDescription = "Refresh GPS location" }
                    ) {
                        Icon(Icons.Default.MyLocation, contentDescription = null)
                    }
                }
            }
        }

        val errMsg = navState.errorMessage ?: speechError
        if (!errMsg.isNullOrBlank()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = SmartVisionColors.Critical.copy(alpha = 0.14f))
            ) {
                Text(
                    text = errMsg,
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        if (navState.nextInstruction.isNotBlank()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = navState.nextInstruction,
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }
}
