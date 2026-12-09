package com.smartvision.app.domain.models

data class GeoPoint(
    val latitude: Double,
    val longitude: Double
)

data class LocationSnapshot(
    val point: GeoPoint,
    val accuracyMeters: Float,
    val bearingDeg: Float? = null,
    val speedMps: Float? = null,
    val provider: String,
    val timestampMs: Long
)

data class DestinationCandidate(
    val id: String,
    val name: String,
    val subtitle: String,
    val location: GeoPoint,
    val isDemo: Boolean = false
)

data class RouteStep(
    val index: Int,
    val instruction: String,
    val distanceMeters: Double,
    val durationSeconds: Double,
    val targetPoint: GeoPoint,
    val maneuverType: String = "continue"
)

data class WalkingRoute(
    val destinationName: String,
    val destinationPoint: GeoPoint,
    val polyline: List<GeoPoint>,
    val steps: List<RouteStep>,
    val totalDistanceMeters: Double,
    val estimatedDurationSeconds: Double,
    val isSimulatedDemo: Boolean,
    val providerName: String
)

enum class NavigationStatus(val label: String) {
    IDLE("Idle"),
    SEARCHING("Searching"),
    AWAITING_CONFIRMATION("Confirm Destination"),
    CALCULATING_ROUTE("Calculating Route"),
    NAVIGATING("Navigating"),
    REROUTING("Rerouting"),
    ARRIVED("Arrived"),
    ERROR("Navigation Unavailable")
}

data class NavigationState(
    val status: NavigationStatus = NavigationStatus.IDLE,
    val currentLocation: LocationSnapshot? = null,
    val activeRoute: WalkingRoute? = null,
    val currentStepIndex: Int = 0,
    val remainingDistanceMeters: Double = 0.0,
    val remainingEtaSeconds: Double = 0.0,
    val nextInstruction: String = "",
    val offRouteDistanceMeters: Double = 0.0,
    val isDemoMode: Boolean = false,
    val internetAvailable: Boolean = true,
    val errorMessage: String? = null
)
