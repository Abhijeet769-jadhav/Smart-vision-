package com.smartvision.app.navigation

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager as AndroidLocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import com.smartvision.app.core.permissions.PermissionHelper
import com.smartvision.app.domain.models.GeoPoint
import com.smartvision.app.domain.models.LocationSnapshot
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Native Android LocationManager wrapper (GPS / Fused / Network) with explicit accuracy
 * reporting and no mandatory Google Play Services dependency.
 */
@Singleton
class LocationManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val androidLocationManager =
        context.getSystemService(Context.LOCATION_SERVICE) as? AndroidLocationManager

    private val _currentLocation = MutableStateFlow<LocationSnapshot?>(null)
    val currentLocation: StateFlow<LocationSnapshot?> = _currentLocation.asStateFlow()

    private val _isTracking = MutableStateFlow(false)
    val isTracking: StateFlow<Boolean> = _isTracking.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            _currentLocation.value = location.toSnapshot()
            _errorMessage.value = null
        }

        @Deprecated("Deprecated in API 29")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

        override fun onProviderEnabled(provider: String) {
            _errorMessage.value = null
        }

        override fun onProviderDisabled(provider: String) {
            _errorMessage.value = "Location provider ($provider) disabled."
        }
    }

    @SuppressLint("MissingPermission")
    fun startUpdates() {
        if (!PermissionHelper.hasPermissions(context, PermissionHelper.requiredLocationPermissions())) {
            _errorMessage.value = "Location permission not granted."
            return
        }
        val lm = androidLocationManager ?: run {
            _errorMessage.value = "Android LocationManager unavailable."
            return
        }

        // Seed with last known location if available
        val providersToTry = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                lm.allProviders.contains(AndroidLocationManager.FUSED_PROVIDER)
            ) {
                add(AndroidLocationManager.FUSED_PROVIDER)
            }
            if (lm.isProviderEnabled(AndroidLocationManager.GPS_PROVIDER)) {
                add(AndroidLocationManager.GPS_PROVIDER)
            }
            if (lm.isProviderEnabled(AndroidLocationManager.NETWORK_PROVIDER)) {
                add(AndroidLocationManager.NETWORK_PROVIDER)
            }
        }

        if (providersToTry.isEmpty()) {
            _errorMessage.value = "GPS is disabled on this device."
            return
        }

        var seeded: Location? = null
        for (p in providersToTry) {
            runCatching { lm.getLastKnownLocation(p) }.getOrNull()?.let { loc ->
                if (seeded == null || loc.time > (seeded?.time ?: 0L)) {
                    seeded = loc
                }
            }
            runCatching {
                lm.requestLocationUpdates(p, 1_500L, 1.5f, listener, Looper.getMainLooper())
            }
        }
        seeded?.let { _currentLocation.value = it.toSnapshot() }
        _isTracking.value = true
        _errorMessage.value = null
    }

    fun stopUpdates() {
        runCatching { androidLocationManager?.removeUpdates(listener) }
        _isTracking.value = false
    }

    /**
     * Allows explicit demo/test origin injection ONLY in simulated/navigation-test workflows.
     */
    fun setSimulatedTestLocation(point: GeoPoint) {
        _currentLocation.value = LocationSnapshot(
            point = point,
            accuracyMeters = 5.0f,
            bearingDeg = 0f,
            speedMps = 1.2f,
            provider = "SIMULATED_TEST_GPS",
            timestampMs = System.currentTimeMillis()
        )
    }

    private fun Location.toSnapshot(): LocationSnapshot = LocationSnapshot(
        point = GeoPoint(latitude, longitude),
        accuracyMeters = accuracy,
        bearingDeg = if (hasBearing()) bearing else null,
        speedMps = if (hasSpeed()) speed else null,
        provider = provider ?: "gps",
        timestampMs = time
    )
}
