package com.smartvision.app.navigation

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager as AndroidLocationManager
import android.os.Bundle
import android.os.Looper
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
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
 * Location provider backed primarily by Google Play Services FusedLocationProviderClient,
 * with automatic fallback to native Android LocationManager (GPS/Network) on AOSP devices
 * lacking Google Play Services.
 */
@Singleton
class LocationManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val fusedClient: FusedLocationProviderClient? = runCatching {
        LocationServices.getFusedLocationProviderClient(context)
    }.getOrNull()

    private val androidLocationManager =
        context.getSystemService(Context.LOCATION_SERVICE) as? AndroidLocationManager

    private val _currentLocation = MutableStateFlow<LocationSnapshot?>(null)
    val currentLocation: StateFlow<LocationSnapshot?> = _currentLocation.asStateFlow()

    private val _isTracking = MutableStateFlow(false)
    val isTracking: StateFlow<Boolean> = _isTracking.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private var usingFusedCallback = false
    private var usingLegacyListener = false

    private val fusedCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.let { loc ->
                _currentLocation.value = loc.toSnapshot("fused")
                _errorMessage.value = null
            }
        }
    }

    private val legacyListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            _currentLocation.value = location.toSnapshot(location.provider ?: "gps")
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

        // Primary: Google Fused Location Provider
        val client = fusedClient
        if (client != null) {
            val startedFused = runCatching {
                client.lastLocation.addOnSuccessListener { loc ->
                    if (loc != null) {
                        _currentLocation.value = loc.toSnapshot("fused")
                        _errorMessage.value = null
                    }
                }
                val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1_500L)
                    .setMinUpdateIntervalMillis(800L)
                    .setMinUpdateDistanceMeters(1.0f)
                    .build()
                client.requestLocationUpdates(req, fusedCallback, Looper.getMainLooper())
                true
            }.getOrDefault(false)

            if (startedFused) {
                usingFusedCallback = true
                _isTracking.value = true
                _errorMessage.value = null
                return
            }
        }

        // Compatibility fallback: native Android LocationManager
        val lm = androidLocationManager ?: run {
            _errorMessage.value = "Location services unavailable on this device."
            return
        }

        val providers = buildList {
            if (lm.isProviderEnabled(AndroidLocationManager.GPS_PROVIDER)) add(AndroidLocationManager.GPS_PROVIDER)
            if (lm.isProviderEnabled(AndroidLocationManager.NETWORK_PROVIDER)) add(AndroidLocationManager.NETWORK_PROVIDER)
        }
        if (providers.isEmpty()) {
            _errorMessage.value = "GPS is disabled on this device."
            return
        }

        var seeded: Location? = null
        for (p in providers) {
            runCatching { lm.getLastKnownLocation(p) }.getOrNull()?.let { loc ->
                if (seeded == null || loc.time > (seeded?.time ?: 0L)) seeded = loc
            }
            runCatching {
                lm.requestLocationUpdates(p, 1_500L, 1.5f, legacyListener, Looper.getMainLooper())
                usingLegacyListener = true
            }
        }
        seeded?.let { _currentLocation.value = it.toSnapshot(it.provider ?: "gps") }
        _isTracking.value = usingLegacyListener
        _errorMessage.value = null
    }

    fun stopUpdates() {
        if (usingFusedCallback) {
            runCatching { fusedClient?.removeLocationUpdates(fusedCallback) }
            usingFusedCallback = false
        }
        if (usingLegacyListener) {
            runCatching { androidLocationManager?.removeUpdates(legacyListener) }
            usingLegacyListener = false
        }
        _isTracking.value = false
    }

    private fun Location.toSnapshot(sourceLabel: String): LocationSnapshot = LocationSnapshot(
        point = GeoPoint(latitude, longitude),
        accuracyMeters = accuracy,
        bearingDeg = if (hasBearing()) bearing else null,
        speedMps = if (hasSpeed()) speed else null,
        provider = provider ?: sourceLabel,
        timestampMs = time
    )
}
