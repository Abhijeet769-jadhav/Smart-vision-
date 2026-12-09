package com.smartvision.app.presentation.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartvision.app.audio.SpeechRecognitionState
import com.smartvision.app.guidance.VoiceIntentParser
import com.smartvision.app.presentation.SmartVisionViewModel
import com.smartvision.app.presentation.components.SectionHeading
import com.smartvision.app.presentation.theme.SmartVisionColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceAssistantScreen(viewModel: SmartVisionViewModel) {
    val speechState by viewModel.speechState.collectAsStateWithLifecycle()
    val transcript by viewModel.speechTranscript.collectAsStateWithLifecycle()
    val speechError by viewModel.speechError.collectAsStateWithLifecycle()
    val audioStatus by viewModel.audioStatus.collectAsStateWithLifecycle()
    val interpretedIntent by viewModel.lastInterpretedIntent.collectAsStateWithLifecycle()
    val spokenResponse by viewModel.lastSpokenResponse.collectAsStateWithLifecycle()

    var manualCommand by remember { mutableStateOf("") }
    val isListening = speechState == SpeechRecognitionState.LISTENING

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        SectionHeading("Voice Command Assistant", modifier = Modifier.fillMaxWidth())

        Text(
            text = "Microphone Route: ${audioStatus.activeRouteLabel}",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(6.dp))

        Button(
            onClick = {
                if (isListening) viewModel.stopVoiceListening()
                else viewModel.startVoiceListening()
            },
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isListening) SmartVisionColors.Critical else MaterialTheme.colorScheme.primary
            ),
            modifier = Modifier
                .size(124.dp)
                .semantics {
                    contentDescription = if (isListening) "Stop listening" else "Tap to speak voice command"
                }
        ) {
            Icon(
                imageVector = if (isListening) Icons.Default.Stop else Icons.Default.Mic,
                contentDescription = null,
                modifier = Modifier.size(48.dp)
            )
        }

        Text(
            text = when (speechState) {
                SpeechRecognitionState.LISTENING -> "Listening via ${audioStatus.activeRouteLabel}..."
                SpeechRecognitionState.PROCESSING -> "Processing spoken command..."
                SpeechRecognitionState.UNAVAILABLE -> "On-device STT unavailable (use typed command below)"
                SpeechRecognitionState.ERROR -> speechError ?: "Recognition error"
                SpeechRecognitionState.IDLE -> "Tap microphone to speak"
            },
            fontWeight = FontWeight.SemiBold
        )

        if (isListening) {
            OutlinedButton(
                onClick = { viewModel.stopVoiceListening() },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Cancel Command")
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Recognized Speech: ${transcript.ifBlank { "--" }}", fontWeight = FontWeight.Medium)
                Text(
                    "Interpreted Intent: ${interpretedIntent?.intent?.name ?: "--"}" +
                        (interpretedIntent?.destination?.let { " -> $it" } ?: ""),
                    fontWeight = FontWeight.Bold
                )
                Text("Spoken Response: ${spokenResponse.ifBlank { "--" }}")
            }
        }

        // Manual/accessibility fallback & deterministic command tester
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = manualCommand,
                onValueChange = { manualCommand = it },
                label = { Text("Type voice command") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = {
                    if (manualCommand.isNotBlank()) {
                        viewModel.submitVoiceTextCommand(manualCommand)
                    }
                },
                modifier = Modifier.defaultMinSize(minHeight = 52.dp)
            ) {
                Text("Run")
            }
        }

        SectionHeading("Supported Offline Commands (Tap to Test)", modifier = Modifier.fillMaxWidth())
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            VoiceIntentParser.SUPPORTED_EXAMPLES.forEach { ex ->
                AssistChip(
                    onClick = { viewModel.submitVoiceTextCommand(ex) },
                    label = { Text(ex) }
                )
            }
        }
    }
}
