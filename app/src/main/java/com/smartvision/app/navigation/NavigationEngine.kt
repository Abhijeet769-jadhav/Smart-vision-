package com.smartvision.app.navigation

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.smartvision.app.core.permissions.PermissionHelper
import com.smartvision.app.domain.models.AudioPriority
import com.smartvision.app.domain.models.GeoPoint
import com.smartvision.app.domain.models.NavigationState
import com.smartvision.app.domain.models.NavigationStatus
import com.smartvision.app.guidance.AlertManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates on-demand Fused Location Provider checks and official Google Maps
 * walking navigation Intents (`google.navigation:q=...&mode=w`, zero paid APIs).
 */
@Singleton
class NavigationEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val locationManager: LocationManager,
    private val googleMapsLauncher: GoogleMapsNavigationLauncher,
    private val alertManager: AlertManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(NavigationState())
    val state: StateFlow<NavigationState> = _state.asStateFlow()

    init {
        scope.launch {
            locationManager.currentLocation.collect { snapshot ->
                _state.value = _state.value.copy(
                    currentLocation = snapshot,
                    internetAvailable = isInternetAvailable()
                )
            }
        }
    }

    fun refreshConnectivityAndGps() {
        val internet = isInternetAvailable()
        _state.value = _state.value.copy(internetAvailable = internet)
        if (PermissionHelper.checkStatus(context).locationGranted) {
            locationManager.startUpdates()
        }
    }

    fun stopGpsUpdates() {
        locationManager.stopUpdates()
    }

    fun isInternetAvailable(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun startGoogleMapsWalking(
        query: String,
        point: GeoPoint? = null
    ): MapsLaunchResult {
        val trimmed = query.trim()
        if (trimmed.isEmpty() && point == null) {
            val err = "Enter or speak a valid destination."
            _state.value = _state.value.copy(status = NavigationStatus.ERROR, errorMessage = err)
            return MapsLaunchResult(false, false, "", "", err)
        }

        val internetOk = isInternetAvailable()
        val result = googleMapsLauncher.launchWalkingNavigation(trimmed, point)
        if (result.launched) {
            val msg = if (result.usedOfficialApp) {
                if (internetOk) {
                    "Opening Google Maps walking navigation to ${result.destinationLabel}."
                } else {
                    "Opening Google Maps to ${result.destinationLabel}. Note: offline route lookup may fail without internet."
                }
            } else {
                "Google Maps app not found; opened browser walking directions for ${result.destinationLabel}."
            }
            _state.value = _state.value.copy(
                status = NavigationStatus.NAVIGATING,
                activeDestination = result.destinationLabel,
                nextInstruction = msg,
                internetAvailable = internetOk,
                launchedOfficialMapsApp = result.usedOfficialApp,
                errorMessage = if (!internetOk) "Internet unavailable on active network; Google Maps may require cellular/Wi-Fi internet." else null
            )
            alertManager.emitAlert("nav_maps_go", msg, AudioPriority.P2_NAVIGATION)
        } else {
            val err = result.errorMessage ?: "Unable to launch Google Maps."
            _state.value = _state.value.copy(
                status = NavigationStatus.ERROR,
                internetAvailable = internetOk,
                errorMessage = err
            )
            alertManager.emitAlert("nav_maps_err", err, AudioPriority.P3_VOICE_RESPONSE)
        }
        return result
    }

    fun openGoogleMapsApp(): MapsLaunchResult {
        val result = googleMapsLauncher.launchMapsHome()
        if (!result.launched) {
            val err = result.errorMessage ?: "Unable to open Google Maps."
            _state.value = _state.value.copy(status = NavigationStatus.ERROR, errorMessage = err)
        }
        return result
    }

    fun clearNavigationStatus() {
        locationManager.stopUpdates()
        _state.value = _state.value.copy(
            status = NavigationStatus.IDLE,
            activeDestination = null,
            nextInstruction = "",
            launchedOfficialMapsApp = false,
            errorMessage = null
        )
    }
}
