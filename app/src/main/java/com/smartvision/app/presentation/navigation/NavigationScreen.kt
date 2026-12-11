package com.smartvision.app.presentation.navigation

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
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import com.smartvision.app.domain.models.NavigationStatus
import com.smartvision.app.presentation.SmartVisionViewModel
import com.smartvision.app.presentation.components.SectionHeading
import com.smartvision.app.presentation.theme.SmartVisionColors
import kotlin.math.roundToInt

@Composable
fun NavigationScreen(
    viewModel: SmartVisionViewModel,
    onOpenVoice: () -> Unit
) {
    val navState by viewModel.navigationState.collectAsStateWithLifecycle()
    val pendingConfirm by viewModel.pendingConfirmation.collectAsStateWithLifecycle()
    val recentDestinations by viewModel.recentDestinations.collectAsStateWithLifecycle()
    val isAssistanceActive by viewModel.isAssistanceActive.collectAsStateWithLifecycle()

    var queryText by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        viewModel.refreshLocation()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionHeading("Google Maps Pedestrian Navigation")

        // Fused Location Provider GPS Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    val loc = navState.currentLocation
                    Text(
                        text = if (loc != null) {
                            "GPS (${loc.provider}): ${"%.5f".format(loc.point.latitude)}, ${"%.5f".format(loc.point.longitude)}"
                        } else {
                            "Fused GPS: Waiting for location fix..."
                        },
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Accuracy: ${loc?.accuracyMeters?.roundToInt()?.let { "$it m" } ?: "Unavailable"} | Internet: ${if (navState.internetAvailable) "Online" else "Unavailable"}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                IconButton(
                    onClick = { viewModel.refreshLocation() },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics { contentDescription = "Refresh Fused GPS location" }
                ) {
                    Icon(Icons.Default.MyLocation, contentDescription = null)
                }
            }
        }

        // Destination Input + Voice Trigger
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = queryText,
                onValueChange = { queryText = it },
                label = { Text("Enter destination for Google Maps") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = onOpenVoice,
                modifier = Modifier.defaultMinSize(minHeight = 52.dp)
            ) {
                Icon(Icons.Default.Mic, contentDescription = "Speak destination")
            }
        }

        Button(
            onClick = {
                if (queryText.isNotBlank()) {
                    viewModel.launchGoogleMapsDirect(queryText)
                }
            },
            enabled = queryText.isNotBlank(),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 54.dp)
        ) {
            Icon(Icons.Default.Navigation, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Launch Google Maps Walking")
        }

        pendingConfirm?.let { candidate ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Confirm Google Maps Navigation", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(candidate.name, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { viewModel.confirmAndLaunchGoogleMaps() },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 50.dp)
                        ) {
                            Icon(Icons.Default.Navigation, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Launch Maps")
                        }
                        OutlinedButton(
                            onClick = { viewModel.cancelConfirmation() },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 50.dp)
                        ) {
                            Text("Cancel")
                        }
                    }
                }
            }
        }

        // Active / Concurrent Guidance Summary Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Navigation Mode: Official Google Maps Walking Intent (Zero Paid APIs)",
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (navState.status == NavigationStatus.NAVIGATING) {
                        "Active destination: ${navState.activeDestination.orEmpty()}"
                    } else {
                        "Enter or speak a destination to launch turn-by-turn walking guidance in Google Maps while SmartVision obstacle assistance stays active in the background."
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
                if (navState.status == NavigationStatus.NAVIGATING) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { viewModel.repeatNavigationInstruction() },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(Icons.Default.Replay, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Repeat")
                        }
                        Button(
                            onClick = { viewModel.stopNavigation() },
                            colors = ButtonDefaults.buttonColors(containerColor = SmartVisionColors.Critical),
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(Icons.Default.Stop, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Clear")
                        }
                    }
                }
            }
        }

        OutlinedButton(
            onClick = { viewModel.toggleWalkingAssistance() },
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 50.dp)
        ) {
            Text(
                if (isAssistanceActive) "Obstacle Assistance: ACTIVE (Concurrent)"
                else "Enable Concurrent Obstacle Assistance"
            )
        }

        if (recentDestinations.isNotEmpty()) {
            SectionHeading("Recent Destinations")
            recentDestinations.take(4).forEach { rec ->
                Card(
                    onClick = {
                        queryText = rec.name
                        viewModel.launchGoogleMapsDirect(rec.name)
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text(rec.name, fontWeight = FontWeight.SemiBold)
                        Text(rec.subtitle, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        navState.errorMessage?.let { err ->
            Text(err, color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
        }
    }
}
