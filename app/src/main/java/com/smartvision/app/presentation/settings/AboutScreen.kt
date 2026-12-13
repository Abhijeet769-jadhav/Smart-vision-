package com.smartvision.app.presentation.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.smartvision.app.BuildConfig
import com.smartvision.app.presentation.components.SectionHeading

@Composable
fun AboutSmartVisionScreen() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionHeading("About SmartVision")

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("SmartVision", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text(
                    "Empowering Independent Mobility Through Intelligent Vision.",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        }

        InfoCard(
            title = "How SmartVision Works",
            body = "SmartVision pairs Seeed XIAO ESP32-S3 Sense smart glasses (OV3660 camera over Wi-Fi :81/stream, VL53L5CX 8x8 ToF & 6-axis IMU over Wi-Fi /sensors) with on-device Google LiteRT YOLO26n detection, ByteTrack tracking, sensor fusion, Android speech & TTS via Bluetooth earbuds, and official Google Maps walking navigation intents."
        )

        InfoCard(
            title = "Privacy",
            body = "Object detection runs locally on your smartphone with zero cloud vision APIs. Voice commands use Android speech recognition, and walking navigation launches the official Google Maps app."
        )

        InfoCard(
            title = "Safety Notice",
            body = "SmartVision is an experimental supplemental mobility prototype. It does not replace a white cane, guide dog, or orientation & mobility training, and never guarantees clear or safe walking paths."
        )

        InfoCard(
            title = "Application Information",
            body = "Version: ${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})\nTarget: Android 10+ (API 29+)"
        )
    }
}

@Composable
private fun InfoCard(title: String, body: String) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(body, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
