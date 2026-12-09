package com.smartvision.app.presentation.components

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.domain.models.DetectionResult
import com.smartvision.app.domain.models.PlotSample
import com.smartvision.app.domain.models.PlotSignal
import com.smartvision.app.domain.models.TofFrame
import com.smartvision.app.presentation.theme.SmartVisionColors

@Composable
fun SectionHeading(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        modifier = modifier.semantics { heading() }
    )
}

@Composable
fun SimulationBanner(label: String, modifier: Modifier = Modifier) {
    Surface(
        color = SmartVisionColors.Warning.copy(alpha = 0.16f),
        border = BorderStroke(1.5.dp, SmartVisionColors.Warning),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = "Simulation notice: $label"
            }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Science,
                contentDescription = null,
                tint = SmartVisionColors.Warning,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
fun ConnectionStatusBadge(state: ConnectionState, modifier: Modifier = Modifier) {
    val (bg, fg, icon) = when (state) {
        ConnectionState.LIVE -> Triple(SmartVisionColors.Success.copy(alpha = 0.15f), SmartVisionColors.Success, Icons.Default.CheckCircle)
        ConnectionState.SIMULATED -> Triple(SmartVisionColors.Warning.copy(alpha = 0.18f), SmartVisionColors.Warning, Icons.Default.Science)
        ConnectionState.CONNECTING -> Triple(SmartVisionColors.Secondary.copy(alpha = 0.15f), SmartVisionColors.Secondary, Icons.Default.Info)
        ConnectionState.STALE, ConnectionState.DEGRADED -> Triple(SmartVisionColors.Warning.copy(alpha = 0.18f), SmartVisionColors.Warning, Icons.Default.Warning)
        ConnectionState.ERROR -> Triple(SmartVisionColors.Critical.copy(alpha = 0.16f), SmartVisionColors.Critical, Icons.Default.Error)
        ConnectionState.DISCONNECTED -> Triple(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant, Icons.Default.Info)
    }

    Surface(
        color = bg,
        shape = RoundedCornerShape(20.dp),
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = "Status: ${state.displayName}"
        }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = state.displayName,
                style = MaterialTheme.typography.labelMedium,
                color = fg,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
fun LargeAccessibleActionCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer
) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(containerColor = containerColor, contentColor = contentColor),
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 76.dp)
            .semantics {
                contentDescription = "$title. $subtitle"
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(28.dp))
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
fun TofHeatmapGrid(
    frame: TofFrame?,
    showCentimetres: Boolean,
    selectedZoneIndex: Int?,
    onZoneSelected: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("LEFT (Cols 0-2)", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                Text("CENTRE (3-4)", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                Text("RIGHT (5-7)", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            }
            Spacer(modifier = Modifier.height(6.dp))

            if (frame == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(160.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text("No VL53L5CX ToF data received", style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                for (r in 0 until frame.rows) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        for (c in 0 until frame.columns) {
                            val idx = r * frame.columns + c
                            val valid = frame.isZoneValid(idx)
                            val distMm = frame.distancesMm[idx]
                            val cellColor = when {
                                !valid -> Color(0xFF475569)
                                distMm < 500 -> SmartVisionColors.Critical
                                distMm < 1000 -> SmartVisionColors.Warning
                                distMm < 2000 -> Color(0xFF0284C7)
                                else -> SmartVisionColors.Success
                            }
                            val label = if (!valid) {
                                "INV"
                            } else if (showCentimetres) {
                                "${distMm / 10}"
                            } else {
                                "$distMm"
                            }
                            val isSelected = selectedZoneIndex == idx
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(1.15f)
                                    .padding(vertical = 1.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(cellColor)
                                    .then(
                                        if (isSelected) Modifier.border(2.dp, Color.White, RoundedCornerShape(4.dp))
                                        else Modifier
                                    )
                                    .clickable(role = Role.Button) { onZoneSelected(idx) }
                                    .semantics {
                                        contentDescription = "Zone row ${r + 1} column ${c + 1}: " +
                                            if (valid) "$distMm millimetres" else "invalid"
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    color = Color.White,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SerialPlotterCanvas(
    samples: List<PlotSample>,
    selectedSignals: Set<PlotSignal>,
    modifier: Modifier = Modifier
) {
    val palette = listOf(
        Color(0xFF2563EB),
        Color(0xFFDC2626),
        Color(0xFF15803D),
        Color(0xFFD97706),
        Color(0xFF0D9488),
        Color(0xFF7C3AED)
    )
    val signalList = selectedSignals.toList()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xFF0B1120), RoundedCornerShape(12.dp))
            .padding(10.dp)
    ) {
        if (samples.size < 2) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(160.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("Waiting for sensor plot samples...", color = Color(0xFF94A3B8))
            }
        } else {
            val allValues = samples.flatMap { s -> signalList.mapNotNull { s.values[it] } }
            val minVal = allValues.minOrNull() ?: 0f
            val maxVal = allValues.maxOrNull() ?: 1f
            val span = (maxVal - minVal).coerceAtLeast(0.5f)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Max: ${"%.1f".format(maxVal)}", color = Color(0xFFCBD5E1), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                Text("Samples: ${samples.size}", color = Color(0xFF94A3B8), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                Text("Min: ${"%.1f".format(minVal)}", color = Color(0xFFCBD5E1), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            }
            Spacer(modifier = Modifier.height(6.dp))

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(160.dp)
            ) {
                val w = size.width
                val h = size.height

                // Grid lines
                for (i in 0..4) {
                    val y = h * (i / 4f)
                    drawLine(
                        color = Color(0xFF1E293B),
                        start = Offset(0f, y),
                        end = Offset(w, y),
                        strokeWidth = 1f
                    )
                }

                signalList.forEachIndexed { idx, signal ->
                    val lineColor = palette[idx % palette.size]
                    val path = Path()
                    var started = false
                    samples.forEachIndexed { i, sample ->
                        val v = sample.values[signal] ?: return@forEachIndexed
                        val x = (i.toFloat() / (samples.size - 1).coerceAtLeast(1)) * w
                        val normY = ((v - minVal) / span).coerceIn(0f, 1f)
                        val y = h - normY * h
                        if (!started) {
                            path.moveTo(x, y)
                            started = true
                        } else {
                            path.lineTo(x, y)
                        }
                    }
                    if (started) {
                        drawPath(path = path, color = lineColor, style = Stroke(width = 3f))
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                signalList.take(4).forEachIndexed { idx, sig ->
                    val c = palette[idx % palette.size]
                    val latest = samples.lastOrNull()?.values?.get(sig)
                    Text(
                        text = "${sig.label}: ${latest?.let { "%.1f".format(it) } ?: "-"} ${sig.unit}",
                        color = c,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
fun CameraDetectionOverlay(
    bitmap: Bitmap?,
    detections: List<DetectionResult>,
    isSimulated: Boolean,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(4f / 3f)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF0F172A)),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = if (isSimulated) "Simulated camera preview" else "Live camera preview",
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize()
            )
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height

                // Region dividers (0-33% LEFT, 33-66% CENTRE, 66-100% RIGHT)
                drawLine(Color.White.copy(alpha = 0.25f), Offset(w / 3f, 0f), Offset(w / 3f, h), 1.5f)
                drawLine(Color.White.copy(alpha = 0.25f), Offset(2f * w / 3f, 0f), Offset(2f * w / 3f, h), 1.5f)

                detections.forEach { det ->
                    val b = det.boundingBoxNormalized
                    val left = b.left * w
                    val top = b.top * h
                    val boxW = (b.right - b.left) * w
                    val boxH = (b.bottom - b.top) * h
                    val color = if (det.distanceCertain && (det.associatedDistanceMm ?: 9999) < 1000) {
                        SmartVisionColors.Critical
                    } else {
                        SmartVisionColors.Accent
                    }
                    drawRect(
                        color = color,
                        topLeft = Offset(left, top),
                        size = Size(boxW, boxH),
                        style = Stroke(width = 4f)
                    )
                }
            }
        } else {
            Text(
                text = "Camera stream inactive.\nTap Start Stream to begin.",
                color = Color(0xFF94A3B8),
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}
