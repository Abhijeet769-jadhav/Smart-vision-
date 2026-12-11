package com.smartvision.app.navigation

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.smartvision.app.core.permissions.PermissionHelper
import com.smartvision.app.data.database.RecentDestinationDao
import com.smartvision.app.data.database.RecentDestinationEntity
import com.smartvision.app.domain.models.AudioPriority
import com.smartvision.app.domain.models.DestinationCandidate
import com.smartvision.app.domain.models.GeoPoint
import com.smartvision.app.domain.models.NavigationState
import com.smartvision.app.domain.models.NavigationStatus
import com.smartvision.app.guidance.AlertManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates Fused Location Provider GPS tracking and zero-API-key Google Maps Android Intents
 * (`google.navigation:q=...&mode=w`), while preserving concurrent background obstacle monitoring.
 */
@Singleton
class NavigationEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val locationManager: LocationManager,
    private val googleMapsLauncher: GoogleMapsNavigationLauncher,
    private val recentDestinationDao: RecentDestinationDao,
    private val alertManager: AlertManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(NavigationState())
    val state: StateFlow<NavigationState> = _state.asStateFlow()

    private val _pendingDestinationQuery = MutableStateFlow<String?>(null)
    val pendingDestinationQuery: StateFlow<String?> = _pendingDestinationQuery.asStateFlow()

    private val _pendingConfirmation = MutableStateFlow<DestinationCandidate?>(null)
    val pendingConfirmation: StateFlow<DestinationCandidate?> = _pendingConfirmation.asStateFlow()

    val recentDestinations: Flow<List<RecentDestinationEntity>> = recentDestinationDao.observeRecent()

    init {
        scope.launch {
            locationManager.currentLocation.collect { snapshot ->
                val internetOk = isInternetAvailable()
                _state.value = _state.value.copy(
                    currentLocation = snapshot,
                    internetAvailable = internetOk
                )
            }
        }
    }

    fun startLocationTracking() {
        locationManager.startUpdates()
    }

    fun isInternetAvailable(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun prepareDestination(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        _pendingDestinationQuery.value = trimmed
        _pendingConfirmation.value = DestinationCandidate(
            id = trimmed.lowercase(),
            name = trimmed,
            subtitle = "Google Maps Walking Intent"
        )
        _state.value = _state.value.copy(
            status = NavigationStatus.AWAITING_CONFIRMATION,
            activeDestination = trimmed,
            errorMessage = null
        )
    }

    fun selectCandidateForConfirmation(candidate: DestinationCandidate) {
        _pendingDestinationQuery.value = candidate.name
        _pendingConfirmation.value = candidate
        _state.value = _state.value.copy(
            status = NavigationStatus.AWAITING_CONFIRMATION,
            activeDestination = candidate.name,
            errorMessage = null
        )
    }

    fun cancelPendingConfirmation() {
        _pendingDestinationQuery.value = null
        _pendingConfirmation.value = null
        if (_state.value.status == NavigationStatus.AWAITING_CONFIRMATION) {
            _state.value = _state.value.copy(status = NavigationStatus.IDLE)
        }
    }

    suspend fun startGoogleMapsWalking(
        query: String = _pendingDestinationQuery.value.orEmpty(),
        point: GeoPoint? = _pendingConfirmation.value?.location
    ): MapsLaunchResult {
        val trimmed = query.trim()
        if (trimmed.isEmpty() && point == null) {
            return MapsLaunchResult(false, false, "", "", "Enter a destination first.")
        }

        if (PermissionHelper.checkStatus(context).locationGranted) {
            locationManager.startUpdates()
        }

        val result = googleMapsLauncher.launchWalkingNavigation(trimmed, point)
        if (result.launched) {
            _pendingDestinationQuery.value = null
            _pendingConfirmation.value = null
            val savePoint = point ?: _state.value.currentLocation?.point ?: GeoPoint(0.0, 0.0)
            recentDestinationDao.upsert(
                RecentDestinationEntity(
                    name = trimmed.ifBlank { result.destinationLabel },
                    subtitle = if (result.usedOfficialApp) "Google Maps App (Walking)" else "Google Maps Web Walking",
                    latitude = savePoint.latitude,
                    longitude = savePoint.longitude,
                    lastUsedMs = System.currentTimeMillis()
                )
            )
            val msg = if (result.usedOfficialApp) {
                "Google Maps walking navigation launched for ${result.destinationLabel}."
            } else {
                "Opened walking directions in browser for ${result.destinationLabel}."
            }
            _state.value = _state.value.copy(
                status = NavigationStatus.NAVIGATING,
                activeDestination = result.destinationLabel,
                nextInstruction = msg,
                launchedOfficialMapsApp = result.usedOfficialApp,
                errorMessage = null
            )
            alertManager.emitAlert("nav_maps_go", msg, AudioPriority.P2_NAVIGATION)
        } else {
            _state.value = _state.value.copy(
                status = NavigationStatus.ERROR,
                errorMessage = result.errorMessage ?: "Unable to launch Google Maps."
            )
        }
        return result
    }

    fun stopNavigation() {
        _pendingDestinationQuery.value = null
        _pendingConfirmation.value = null
        _state.value = _state.value.copy(
            status = NavigationStatus.IDLE,
            activeDestination = null,
            nextInstruction = "",
            launchedOfficialMapsApp = false,
            errorMessage = null
        )
        alertManager.emitAlert("nav_stop", "SmartVision navigation status cleared.", AudioPriority.P4_STATUS)
    }

    fun repeatInstruction() {
        val current = _state.value
        val msg = if (current.status == NavigationStatus.NAVIGATING && !current.activeDestination.isNullOrBlank()) {
            "Navigating to ${current.activeDestination} in Google Maps."
        } else {
            "No active navigation session."
        }
        alertManager.emitAlert("nav_repeat_${System.currentTimeMillis() / 1000}", msg, AudioPriority.P2_NAVIGATION)
    }
}
