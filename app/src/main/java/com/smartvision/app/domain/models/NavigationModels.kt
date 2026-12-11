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
    val location: GeoPoint? = null
)

enum class NavigationStatus(val label: String) {
    IDLE("Idle"),
    AWAITING_CONFIRMATION("Confirm Destination"),
    NAVIGATING("Active in Google Maps"),
    ERROR("Navigation Unavailable")
}

data class NavigationState(
    val status: NavigationStatus = NavigationStatus.IDLE,
    val currentLocation: LocationSnapshot? = null,
    val activeDestination: String? = null,
    val nextInstruction: String = "",
    val internetAvailable: Boolean = true,
    val launchedOfficialMapsApp: Boolean = false,
    val errorMessage: String? = null
)
