package com.smartvision.app.presentation.sensors

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartvision.app.connectivity.TofProcessor
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.presentation.SmartVisionViewModel
import com.smartvision.app.presentation.components.ConnectionStatusBadge
import com.smartvision.app.presentation.components.SectionHeading
import com.smartvision.app.presentation.components.SimulationBanner
import com.smartvision.app.presentation.components.TofHeatmapGrid

@Composable
fun SensorMonitorScreen(viewModel: SmartVisionViewModel) {
    val sensorFrame by viewModel.sensorData.collectAsStateWithLifecycle()
    var showCm by remember { mutableStateOf(false) }
    var selectedZone by remember { mutableStateOf<Int?>(null) }
    val tofProcessor = remember { TofProcessor() }

    val tof = sensorFrame.tof
    val summary = tof?.let { tofProcessor.summarize(it) }
    val imu = sensorFrame.imu

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            SectionHeading("Sensor Monitor")
            ConnectionStatusBadge(sensorFrame.connectionState)
        }

        if (sensorFrame.connectionState == ConnectionState.SIMULATED) {
            SimulationBanner("Live ToF & IMU readings below are SIMULATED.")
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    if (sensorFrame.connectionState.isOperational) viewModel.disconnectGlasses()
                    else viewModel.connectGlasses()
                },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            ) {
                Text(if (sensorFrame.connectionState.isOperational) "Disconnect" else "Connect Sensor Stream")
            }
            OutlinedButton(
                onClick = { showCm = !showCm },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            ) {
                Text(if (showCm) "Units: cm" else "Units: mm")
            }
        }

        SectionHeading("VL53L5CX 8x8 ToF Heatmap")
        TofHeatmapGrid(
            frame = tof,
            showCentimetres = showCm,
            selectedZoneIndex = selectedZone,
            onZoneSelected = { selectedZone = it }
        )

        selectedZone?.let { idx ->
            if (tof != null && idx in 0 until 64) {
                val r = idx / 8 + 1
                val c = idx % 8 + 1
                val mm = tof.distancesMm[idx]
                val valid = tof.isZoneValid(idx)
                Text(
                    text = "Selected Zone [R$r, C$c]: ${if (valid) "$mm mm (${mm / 10} cm)" else "INVALID (flag=${tof.validityFlags[idx]})"}",
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Left: ${summary?.leftMinMm ?: "--"} mm | Centre: ${summary?.centreMinMm ?: "--"} mm | Right: ${summary?.rightMinMm ?: "--"} mm",
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "Valid Zones: ${summary?.validZoneCount ?: 0}/64 | Fresh: ${summary?.isFresh ?: false} | Rate: ${"%.1f".format(sensorFrame.packetRateHz)} Hz",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Seq: ${tof?.sequence ?: "--"} | Device TS: ${tof?.deviceTimestampMs ?: "--"} ms",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        SectionHeading("LSM6DS0 6-Axis IMU")
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (imu == null) {
                    Text("No LSM6DS0 samples received.")
                } else {
                    Text("Accel (m/s²): X=${"%.2f".format(imu.accelX)}, Y=${"%.2f".format(imu.accelY)}, Z=${"%.2f".format(imu.accelZ)}")
                    Text("Gyro (°/s): X=${"%.2f".format(imu.gyroX)}, Y=${"%.2f".format(imu.gyroY)}, Z=${"%.2f".format(imu.gyroZ)}")
                    Text(
                        "Roll: ${"%.1f".format(imu.rollDeg)}° | Pitch: ${"%.1f".format(imu.pitchDeg)}° | Rel Yaw: ${"%.1f".format(imu.relativeYawDeg)}° (drifts without magnetometer)",
                        fontWeight = FontWeight.SemiBold
                    )
                    OutlinedButton(
                        onClick = { viewModel.zeroImuReference() },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Zero Roll / Pitch Reference")
                    }
                }
            }
        }
    }
}
