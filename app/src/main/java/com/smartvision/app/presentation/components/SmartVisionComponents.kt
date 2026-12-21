package com.smartvision.app.presentation.components

import android.graphics.Bitmap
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.domain.models.DetectionResult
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
fun ConnectionStatusBadge(state: ConnectionState, modifier: Modifier = Modifier) {
    val (bg, fg, icon) = when (state) {
        ConnectionState.LIVE -> Triple(SmartVisionColors.Success.copy(alpha = 0.15f), SmartVisionColors.Success, Icons.Default.CheckCircle)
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
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false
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
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = containerColor, contentColor = contentColor),
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 68.dp)
            .semantics {
                contentDescription = "$title. $subtitle"
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(26.dp))
            Spacer(modifier = Modifier.width(12.dp))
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
    showMetres: Boolean,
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
                Text("LEFT (0-2)", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                Text("CENTRE (3-4)", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                Text("RIGHT (5-7)", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            }
            Spacer(modifier = Modifier.height(6.dp))

            if (frame == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "VL53L5CX unavailable. Connect glasses to inspect 8x8 readings.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(12.dp)
                    )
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
                            } else if (showMetres) {
                                "%.1f".format(distMm / 1000f)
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
fun CameraDetectionOverlay(
    bitmap: Bitmap?,
    detections: List<DetectionResult>,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(4f / 3f)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF0F172A)),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "Live camera preview",
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize()
            )
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height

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
                text = "Camera disconnected.\nStart stream to preview frames.",
                color = Color(0xFF94A3B8),
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}
