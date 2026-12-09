package com.smartvision.app.simulation

import com.smartvision.app.domain.models.DestinationCandidate
import com.smartvision.app.domain.models.GeoPoint
import com.smartvision.app.domain.models.RouteStep
import com.smartvision.app.domain.models.WalkingRoute
import com.smartvision.app.domain.repositories.NavigationRouteProvider
import com.smartvision.app.navigation.RouteProgressTracker
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Explicitly labeled demonstration pedestrian route provider used only when ORS_API_KEY
 * is unconfigured or internet connectivity is unavailable.
 * Never presents simulated routes as live real-world navigation.
 */
@Singleton
class MockNavigationProvider @Inject constructor() : NavigationRouteProvider {

    override val providerName: String = "DEMO / SIMULATED ROUTE"
    override val isSimulatedDemo: Boolean = true

    override suspend fun searchDestinations(
        query: String,
        near: GeoPoint?
    ): Result<List<DestinationCandidate>> {
        val anchor = near ?: DEFAULT_DEMO_ORIGIN
        val q = query.trim().ifBlank { "College Library" }
        val presets = listOf(
            Triple("College Library", 0.0022, 0.0018),
            Triple("Main Gate", -0.0016, 0.0024),
            Triple("Campus Bus Stop", 0.0014, -0.0021),
            Triple("Student Medical Center", -0.0025, -0.0011)
        )

        val matched = presets.filter { it.first.contains(q, ignoreCase = true) }
        val candidates = if (matched.isNotEmpty()) {
            matched.mapIndexed { idx, (name, dLat, dLon) ->
                DestinationCandidate(
                    id = "demo_$idx",
                    name = "$name (DEMO)",
                    subtitle = "Simulated walking target near current origin",
                    location = GeoPoint(anchor.latitude + dLat, anchor.longitude + dLon),
                    isDemo = true
                )
            }
        } else {
            val title = q.replaceFirstChar { it.uppercase() }
            listOf(
                DestinationCandidate(
                    id = "demo_custom",
                    name = "$title (DEMO)",
                    subtitle = "Simulated pedestrian route (~320 m) — no ORS API key / offline",
                    location = GeoPoint(anchor.latitude + 0.0021, anchor.longitude + 0.0015),
                    isDemo = true
                )
            )
        }
        return Result.success(candidates)
    }

    override suspend fun buildWalkingRoute(
        origin: GeoPoint,
        destination: GeoPoint,
        destinationName: String
    ): Result<WalkingRoute> {
        val mid1 = GeoPoint(
            latitude = origin.latitude + (destination.latitude - origin.latitude) * 0.45,
            longitude = origin.longitude
        )
        val mid2 = GeoPoint(
            latitude = origin.latitude + (destination.latitude - origin.latitude) * 0.45,
            longitude = destination.longitude
        )
        val polyline = listOf(origin, mid1, mid2, destination)

        val d1 = RouteProgressTracker.distanceMeters(origin, mid1).coerceAtLeast(30.0)
        val d2 = RouteProgressTracker.distanceMeters(mid1, mid2).coerceAtLeast(30.0)
        val d3 = RouteProgressTracker.distanceMeters(mid2, destination).coerceAtLeast(30.0)
        val total = d1 + d2 + d3
        val walkingSpeedMps = 1.25

        val steps = listOf(
            RouteStep(
                index = 0,
                instruction = "Demo route: walk straight for ${d1.toInt()} metres.",
                distanceMeters = d1,
                durationSeconds = d1 / walkingSpeedMps,
                targetPoint = mid1,
                maneuverType = "depart"
            ),
            RouteStep(
                index = 1,
                instruction = "Turn right and continue for ${d2.toInt()} metres.",
                distanceMeters = d2,
                durationSeconds = d2 / walkingSpeedMps,
                targetPoint = mid2,
                maneuverType = "turn-right"
            ),
            RouteStep(
                index = 2,
                instruction = "Turn left towards $destinationName for ${d3.toInt()} metres.",
                distanceMeters = d3,
                durationSeconds = d3 / walkingSpeedMps,
                targetPoint = destination,
                maneuverType = "arrive"
            )
        )

        return Result.success(
            WalkingRoute(
                destinationName = destinationName,
                destinationPoint = destination,
                polyline = polyline,
                steps = steps,
                totalDistanceMeters = total,
                estimatedDurationSeconds = total / walkingSpeedMps,
                isSimulatedDemo = true,
                providerName = providerName
            )
        )
    }

    companion object {
        // Default demo origin (Pune COEP / academic campus coordinates) when GPS has no fix yet
        val DEFAULT_DEMO_ORIGIN = GeoPoint(18.5293, 73.8565)
    }
}
