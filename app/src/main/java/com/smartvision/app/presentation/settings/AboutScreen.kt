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
            title = "About the Project",
            body = "SmartVision is an AI-powered wearable assistive technology designed to improve environmental awareness and support independent mobility for blind and visually impaired individuals. It combines on-device computer vision, multi-object tracking, multizone distance sensing, Madgwick motion analysis, offline voice assistance, and Google Maps walking navigation."
        )

        InfoCard(
            title = "Our Aim",
            body = "To develop an affordable, accessible and intelligent assistive system that helps visually impaired individuals understand their surroundings through real-time audio feedback."
        )

        InfoCard(
            title = "Our Mission",
            body = "To make assistive technology more accessible by combining artificial intelligence, embedded systems and mobile computing into a practical wearable solution."
        )

        InfoCard(
            title = "Our Vision",
            body = "To create a more inclusive future where technology supports greater independence, accessibility and confidence for visually impaired individuals."
        )

        InfoCard(
            title = "Key Features",
            body = """
                • Real-time AI object detection & tracking (YOLO26n INT8 via Google LiteRT + ByteTrack, adaptive 320/416/640 with GPU/CPU acceleration)
                • Multizone obstacle distance sensing & closing-speed / TTC risk estimation (VL53L5CX 8x8 ToF + Adaptive EMA)
                • Motion & head-rotation stabilization (LSM6DS0 6-axis Madgwick AHRS filter)
                • Hands-free offline voice interaction ("Hey Smart Glasses" KWS + Moonshine ASR via sherpa-onnx + Hybrid NLP + Context Manager)
                • Pedestrian navigation (Fused Location Provider + Google Maps Android Intents, concurrent obstacle monitoring)
                • Adaptive performance profiles (Lite / Balanced / Performance driven by Android Thermal API, RAM, and battery)
                • Wi-Fi hardware connectivity for glasses (:81 MJPEG, :82 HTTP JSON) and Bluetooth earbuds for audio/mic
                • Hardware Testing Lab, calibration controls, Serial Monitor, Serial Plotter, and diagnostics
            """.trimIndent()
        )

        InfoCard(
            title = "How SmartVision Works",
            body = "SmartVision glasses stream MJPEG video and HTTP JSON distance/motion telemetry over Wi-Fi to the Android smartphone. On-device LiteRT YOLO26n + ByteTrack + calibrated spatial-temporal fusion compute dynamic obstacle hazards and speak prioritized P0–P4 warnings through Bluetooth earbuds."
        )

        InfoCard(
            title = "Technologies Used",
            body = "YOLO26n INT8 • Google LiteRT (GPU/CPU) • ByteTrack • Adaptive EMA • Madgwick AHRS • sherpa-onnx KWS & ASR • Hybrid NLP • Android Thermal API • Wi-Fi MJPEG & HTTP JSON • Bluetooth Audio • Fused Location Provider • Google Maps Intents • Kotlin • Jetpack Compose • Hilt • Room • DataStore"
        )

        InfoCard(
            title = "Hardware Components",
            body = """
                • Seeed Studio XIAO ESP32-S3 Sense (Wi-Fi MJPEG & HTTP JSON telemetry)
                • Integrated ESP32 Camera (OV3660)
                • VL53L5CX 8x8 Multizone ToF Distance Sensor
                • LSM6DS0 6-Axis Accelerometer and Gyroscope
                • Dual 480 mAh 3.7 V LiPo Batteries + USB-C Charging Module + ON/OFF Switch
                • Android Smartphone (2021+, Android 10+, >= 4 GB RAM) & Bluetooth Earbuds
            """.trimIndent()
        )

        InfoCard(
            title = "Privacy",
            body = "Object detection (LiteRT) and voice recognition (sherpa-onnx) execute locally on the smartphone—no camera frames or voice recordings are uploaded to external AI APIs. Launching Google Maps hands off only the destination query to the official Google Maps app."
        )

        InfoCard(
            title = "Safety Information",
            body = "SmartVision is an experimental supplemental assistive technology. It does not replace a white cane, guide dog, or professional mobility training, never guarantees safe walking paths, and cannot reliably detect stairs, curbs, potholes, or transparent glass barriers."
        )

        InfoCard(
            title = "Application Information",
            body = """
                • Application Name: SmartVision
                • Version: ${BuildConfig.VERSION_NAME}
                • Build Code: ${BuildConfig.VERSION_CODE}
                • Open-Source Components: Kotlin, Jetpack Compose, AndroidX, Hilt, OkHttp, Retrofit, Google LiteRT, sherpa-onnx (Apache-2.0), Ultralytics YOLO26n (AGPL-3.0 / Ultralytics Enterprise license).
            """.trimIndent()
        )
    }
}

@Composable
private fun InfoCard(title: String, body: String) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SectionHeading(title)
            Text(body, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
