package com.smartvision.app.presentation.navigation

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartvision.app.BuildConfig
import com.smartvision.app.domain.models.GeoPoint
import com.smartvision.app.domain.models.NavigationStatus
import com.smartvision.app.domain.models.WalkingRoute
import com.smartvision.app.presentation.SmartVisionViewModel
import com.smartvision.app.presentation.components.SectionHeading
import com.smartvision.app.presentation.theme.SmartVisionColors
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapView
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import kotlin.math.roundToInt

@Composable
fun NavigationScreen(
    viewModel: SmartVisionViewModel,
    onOpenVoice: () -> Unit
) {
    val navState by viewModel.navigationState.collectAsStateWithLifecycle()
    val results by viewModel.searchResults.collectAsStateWithLifecycle()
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
        SectionHeading("Pedestrian GPS Navigation")

        if (BuildConfig.ORS_API_KEY.isBlank()) {
            Card(colors = CardDefaults.cardColors(containerColor = SmartVisionColors.Warning.copy(alpha = 0.14f))) {
                Text(
                    "Routing API credentials (ORS_API_KEY) not configured in local.properties. Destination search and live routing are unavailable.",
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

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
                            "GPS: ${"%.5f".format(loc.point.latitude)}, ${"%.5f".format(loc.point.longitude)}"
                        } else {
                            "GPS: Waiting for location fix..."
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
                        .semantics { contentDescription = "Refresh GPS location" }
                ) {
                    Icon(Icons.Default.MyLocation, contentDescription = null)
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = queryText,
                onValueChange = { queryText = it },
                label = { Text("Enter destination") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = { viewModel.searchDestination(queryText) },
                modifier = Modifier.defaultMinSize(minHeight = 52.dp)
            ) {
                Icon(Icons.Default.Search, contentDescription = "Search destination")
            }
            OutlinedButton(
                onClick = onOpenVoice,
                modifier = Modifier.defaultMinSize(minHeight = 52.dp)
            ) {
                Icon(Icons.Default.Mic, contentDescription = "Speak destination")
            }
        }

        pendingConfirm?.let { candidate ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Confirm Destination", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(candidate.name, fontWeight = FontWeight.SemiBold)
                    if (candidate.subtitle.isNotBlank()) {
                        Text(candidate.subtitle, style = MaterialTheme.typography.bodySmall)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { viewModel.confirmNavigation() },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 50.dp)
                        ) {
                            Icon(Icons.Default.Navigation, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Start Route")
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

        if (results.isNotEmpty() && pendingConfirm == null && navState.status != NavigationStatus.NAVIGATING) {
            SectionHeading("Destination Results")
            results.forEach { item ->
                Card(
                    onClick = { viewModel.selectDestination(item) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(item.name, fontWeight = FontWeight.Bold)
                        Text(item.subtitle, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        RouteMapPanel(
            route = navState.activeRoute,
            currentPoint = navState.currentLocation?.point,
            internetAvailable = navState.internetAvailable
        )

        if (navState.status == NavigationStatus.NAVIGATING || navState.status == NavigationStatus.REROUTING || navState.status == NavigationStatus.ARRIVED) {
            val route = navState.activeRoute
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "${navState.status.label}: ${route?.destinationName.orEmpty()}",
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = navState.nextInstruction,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    val mins = (navState.remainingEtaSeconds / 60.0).roundToInt().coerceAtLeast(1)
                    Text(
                        text = "Remaining: ${navState.remainingDistanceMeters.roundToInt()} m | ETA: ~$mins min | Off-route: ${navState.offRouteDistanceMeters.roundToInt()} m",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { viewModel.repeatNavigationInstruction() },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 50.dp)
                        ) {
                            Icon(Icons.Default.Replay, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Repeat")
                        }
                        Button(
                            onClick = { viewModel.stopNavigation() },
                            colors = ButtonDefaults.buttonColors(containerColor = SmartVisionColors.Critical),
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 50.dp)
                        ) {
                            Icon(Icons.Default.Stop, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Stop")
                        }
                    }
                }
            }

            OutlinedButton(
                onClick = { viewModel.toggleWalkingAssistance() },
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
            ) {
                Text(
                    if (isAssistanceActive) "Obstacle Assistance: ACTIVE (Combined Mode)"
                    else "Enable Simultaneous Obstacle Assistance"
                )
            }
        }

        if (recentDestinations.isNotEmpty() && navState.status == NavigationStatus.IDLE) {
            SectionHeading("Recent Destinations")
            recentDestinations.take(4).forEach { rec ->
                Card(
                    onClick = { viewModel.searchDestination(rec.name) },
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

@Composable
private fun RouteMapPanel(
    route: WalkingRoute?,
    currentPoint: GeoPoint?,
    internetAvailable: Boolean
) {
    val styleUrl = BuildConfig.MAPLIBRE_STYLE_URL
    if (styleUrl.isNotBlank() && internetAvailable) {
        MapLibreContainer(styleUrl = styleUrl, route = route, center = currentPoint ?: route?.destinationPoint)
    } else {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(190.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF0F172A))
                .padding(12.dp)
        ) {
            if (route != null && route.polyline.size >= 2) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val pts = route.polyline
                    val minLat = pts.minOf { it.latitude }
                    val maxLat = pts.maxOf { it.latitude }
                    val minLon = pts.minOf { it.longitude }
                    val maxLon = pts.maxOf { it.longitude }
                    val latSpan = (maxLat - minLat).coerceAtLeast(1e-5)
                    val lonSpan = (maxLon - minLon).coerceAtLeast(1e-5)

                    fun toOffset(p: GeoPoint): Offset {
                        val x = (((p.longitude - minLon) / lonSpan) * (size.width * 0.8f) + size.width * 0.1f).toFloat()
                        val y = (size.height - (((p.latitude - minLat) / latSpan) * (size.height * 0.7f) + size.height * 0.15f)).toFloat()
                        return Offset(x, y)
                    }

                    val path = Path()
                    pts.forEachIndexed { idx, pt ->
                        val off = toOffset(pt)
                        if (idx == 0) path.moveTo(off.x, off.y) else path.lineTo(off.x, off.y)
                    }
                    drawPath(path, color = Color(0xFF38BDF8), style = Stroke(width = 7f))
                    drawCircle(Color(0xFF22C55E), radius = 12f, center = toOffset(pts.first()))
                    drawCircle(Color(0xFFEF4444), radius = 12f, center = toOffset(pts.last()))
                    currentPoint?.let {
                        drawCircle(Color.White, radius = 9f, center = toOffset(it))
                    }
                }
            }
            Column(modifier = Modifier.align(Alignment.TopStart)) {
                Text(
                    text = if (route != null) "${route.providerName} (${route.polyline.size} pts)"
                    else "Route Map (MapLibre / OpenStreetMap)",
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (styleUrl.isBlank()) "Configure MAPLIBRE_STYLE_URL in local.properties for map tiles"
                    else "Internet unavailable for map tiles",
                    color = Color(0xFF94A3B8),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
private fun MapLibreContainer(styleUrl: String, route: WalkingRoute?, center: GeoPoint?) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mapView = remember {
        MapLibre.getInstance(context)
        MapView(context)
    }

    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                Lifecycle.Event.ON_DESTROY -> mapView.onDestroy()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapView.onDestroy()
        }
    }

    AndroidView(
        factory = { mapView },
        update = { mv ->
            mv.getMapAsync { map ->
                map.setStyle(styleUrl) { style ->
                    if (route != null && route.polyline.size >= 2) {
                        val coordsJson = route.polyline.joinToString(",") { "[${it.longitude},${it.latitude}]" }
                        val geoJson = """{"type":"Feature","geometry":{"type":"LineString","coordinates":[$coordsJson]}}"""
                        val srcId = "smartvision-route-source"
                        val layerId = "smartvision-route-layer"
                        val existing = style.getSourceAs<GeoJsonSource>(srcId)
                        if (existing != null) {
                            existing.setGeoJson(geoJson)
                        } else {
                            style.addSource(GeoJsonSource(srcId, geoJson))
                            style.addLayer(
                                LineLayer(layerId, srcId).withProperties(
                                    PropertyFactory.lineColor("#2563EB"),
                                    PropertyFactory.lineWidth(5f),
                                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
                                )
                            )
                        }
                    }
                }
                center?.let {
                    map.cameraPosition = CameraPosition.Builder()
                        .target(LatLng(it.latitude, it.longitude))
                        .zoom(16.0)
                        .build()
                }
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .height(210.dp)
            .clip(RoundedCornerShape(14.dp))
    )
}
