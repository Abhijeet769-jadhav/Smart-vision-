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
            body = "SmartVision is an AI-powered wearable assistive technology designed to improve environmental awareness and support independent mobility for blind and visually impaired individuals. It combines computer vision, multizone distance sensing, motion sensing, voice assistance and GPS navigation into a smartphone-connected wearable system."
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
                • Real-time AI object detection (On-device LiteRT YOLOv8n)
                • Multizone obstacle distance sensing (VL53L5CX 8x8 ToF — awaiting physical calibration)
                • Motion and orientation analysis (LSM6DS0 6-axis IMU — awaiting physical calibration)
                • Intelligent audio warnings (P0–P4 priority scheduler + haptic alerts)
                • Hands-free voice interaction (Android SpeechRecognizer + deterministic intent parser)
                • Pedestrian GPS navigation (Android LocationManager + OpenRouteService + MapLibre — requires ORS_API_KEY)
                • Wireless hardware connectivity (BLE GATT & Wi-Fi HTTP/MJPEG — awaiting physical ESP32-S3 testing)
                • Hardware diagnostics (Hardware Testing Lab, Serial Monitor, Serial Plotter)
                • Accessible application interface (TalkBack, High Contrast, Large Text, >=48dp touch targets)
            """.trimIndent()
        )

        InfoCard(
            title = "How SmartVision Works",
            body = "SmartVision glasses capture environmental images and sensor measurements. The data is transmitted wirelessly to the Android smartphone, where local AI and sensor fusion process the information. The application provides audio feedback through connected earbuds to help users understand their surroundings."
        )

        InfoCard(
            title = "Technologies Used",
            body = "Artificial Intelligence • Computer Vision • Internet of Things • Embedded Systems • YOLOv8n • Google LiteRT • Bluetooth Low Energy • Wi-Fi • GPS • OpenRouteService • MapLibre • Android • Kotlin • Jetpack Compose"
        )

        InfoCard(
            title = "Hardware Components",
            body = """
                • Seeed Studio XIAO ESP32-S3 Sense
                • Integrated ESP32 Camera
                • VL53L5CX Multizone ToF Distance Sensor
                • LSM6DS0 Accelerometer and Gyroscope
                • Two 480 mAh, 3.7 V LiPo Batteries + USB-C Charging Module + Physical ON/OFF Switch
                • Android Smartphone & Bluetooth Earbuds
            """.trimIndent()
        )

        InfoCard(
            title = "Privacy",
            body = "Camera object detection executes locally on the smartphone using Google LiteRT—no camera images are sent to external cloud AI APIs. Camera, microphone, location, and Bluetooth permissions are used strictly for live perception, voice commands, pedestrian navigation, and hardware communication. Note that pedestrian GPS routing (OpenRouteService), map tile fetching (when configured), and system speech services may use internet connectivity when online."
        )

        InfoCard(
            title = "Safety Information",
            body = "SmartVision is a supplemental assistive technology. It does not replace a white cane, guide dog or professional mobility training. It never asserts that a path is safe or clear, and does not detect stairs, curbs, potholes, or drop-offs."
        )

        InfoCard(
            title = "Application Information",
            body = """
                • Application Name: SmartVision
                • Version: ${BuildConfig.VERSION_NAME}
                • Build Code: ${BuildConfig.VERSION_CODE}
                • Development Status: Functional Prototype (Hardware integration in progress)
                • Open-Source Components: Kotlin, Jetpack Compose, AndroidX, Hilt, OkHttp, Retrofit, MapLibre Android SDK, Google LiteRT, Ultralytics YOLOv8n (AGPL-3.0 / Ultralytics license).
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
