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
import com.smartvision.app.domain.models.WalkingRoute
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
 * Coordinates real destination search, explicit confirmation, pedestrian route
 * calculation via OpenRouteService, live GPS progress tracking, and rerouting.
 * Never generates fake routes or sample destinations when API keys, GPS, or internet are unavailable.
 */
@Singleton
class NavigationEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val locationManager: LocationManager,
    private val orsClient: OpenRouteServiceClient,
    private val recentDestinationDao: RecentDestinationDao,
    private val alertManager: AlertManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(NavigationState())
    val state: StateFlow<NavigationState> = _state.asStateFlow()

    private val _searchResults = MutableStateFlow<List<DestinationCandidate>>(emptyList())
    val searchResults: StateFlow<List<DestinationCandidate>> = _searchResults.asStateFlow()

    private val _pendingConfirmation = MutableStateFlow<DestinationCandidate?>(null)
    val pendingConfirmation: StateFlow<DestinationCandidate?> = _pendingConfirmation.asStateFlow()

    val recentDestinations: Flow<List<RecentDestinationEntity>> = recentDestinationDao.observeRecent()

    private var offRouteStrikes = 0
    private var lastRerouteMs = 0L

    init {
        scope.launch {
            locationManager.currentLocation.collect { snapshot ->
                val internetOk = isInternetAvailable()
                _state.value = _state.value.copy(
                    currentLocation = snapshot,
                    internetAvailable = internetOk
                )
                val route = _state.value.activeRoute
                if (_state.value.status == NavigationStatus.NAVIGATING && route != null && snapshot != null) {
                    handleLocationUpdate(snapshot.point, route)
                }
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

    fun hasRoutingConfiguration(): Boolean = orsClient.hasApiKey()

    suspend fun searchDestinations(query: String): List<DestinationCandidate> {
        if (query.isBlank()) return emptyList()
        if (!orsClient.hasApiKey()) {
            val msg = "Routing API credentials (ORS_API_KEY) not configured in local.properties."
            _state.value = _state.value.copy(status = NavigationStatus.ERROR, errorMessage = msg)
            alertManager.emitAlert("nav_no_key", msg, AudioPriority.P4_STATUS)
            return emptyList()
        }
        if (!isInternetAvailable()) {
            val msg = "Internet unavailable for destination search."
            _state.value = _state.value.copy(status = NavigationStatus.ERROR, errorMessage = msg, internetAvailable = false)
            alertManager.emitAlert("nav_offline", msg, AudioPriority.P4_STATUS)
            return emptyList()
        }

        _state.value = _state.value.copy(status = NavigationStatus.SEARCHING, errorMessage = null)
        val near = _state.value.currentLocation?.point

        return orsClient.searchDestinations(query, near).fold(
            onSuccess = { list ->
                _searchResults.value = list
                val top = list.firstOrNull()
                if (top != null) {
                    _pendingConfirmation.value = top
                    _state.value = _state.value.copy(status = NavigationStatus.AWAITING_CONFIRMATION)
                } else {
                    _state.value = _state.value.copy(
                        status = NavigationStatus.IDLE,
                        errorMessage = "No matching destinations found."
                    )
                }
                list
            },
            onFailure = { err ->
                _state.value = _state.value.copy(
                    status = NavigationStatus.ERROR,
                    errorMessage = err.message ?: "Destination search failed."
                )
                emptyList()
            }
        )
    }

    fun selectCandidateForConfirmation(candidate: DestinationCandidate) {
        _pendingConfirmation.value = candidate
        _state.value = _state.value.copy(status = NavigationStatus.AWAITING_CONFIRMATION)
    }

    fun cancelPendingConfirmation() {
        _pendingConfirmation.value = null
        if (_state.value.status == NavigationStatus.AWAITING_CONFIRMATION) {
            _state.value = _state.value.copy(status = NavigationStatus.IDLE)
        }
    }

    suspend fun confirmAndStartRoute(candidate: DestinationCandidate? = _pendingConfirmation.value): Boolean {
        val target = candidate ?: return false
        _pendingConfirmation.value = null

        if (!PermissionHelper.checkStatus(context).locationGranted) {
            val msg = "Location permission required for GPS navigation."
            _state.value = _state.value.copy(status = NavigationStatus.ERROR, errorMessage = msg)
            alertManager.emitAlert("nav_perm", msg, AudioPriority.P4_STATUS)
            return false
        }
        if (!orsClient.hasApiKey()) {
            val msg = "Routing API credentials (ORS_API_KEY) not configured."
            _state.value = _state.value.copy(status = NavigationStatus.ERROR, errorMessage = msg)
            return false
        }
        if (!isInternetAvailable()) {
            val msg = "Internet unavailable to calculate pedestrian walking route."
            _state.value = _state.value.copy(status = NavigationStatus.ERROR, errorMessage = msg, internetAvailable = false)
            alertManager.emitAlert("nav_offline", msg, AudioPriority.P4_STATUS)
            return false
        }

        locationManager.startUpdates()
        val origin = _state.value.currentLocation?.point ?: run {
            val msg = "GPS location unavailable. Waiting for satellite fix."
            _state.value = _state.value.copy(status = NavigationStatus.ERROR, errorMessage = msg)
            alertManager.emitAlert("nav_no_gps", msg, AudioPriority.P4_STATUS)
            return false
        }

        _state.value = _state.value.copy(
            status = NavigationStatus.CALCULATING_ROUTE,
            errorMessage = null
        )

        return orsClient.buildWalkingRoute(origin, target.location, target.name).fold(
            onSuccess = { route ->
                offRouteStrikes = 0
                recentDestinationDao.upsert(
                    RecentDestinationEntity(
                        name = target.name,
                        subtitle = target.subtitle,
                        latitude = target.location.latitude,
                        longitude = target.location.longitude,
                        lastUsedMs = System.currentTimeMillis()
                    )
                )
                val firstInstr = route.steps.firstOrNull()?.instruction
                    ?: "Walking route started towards ${route.destinationName}."
                _state.value = _state.value.copy(
                    status = NavigationStatus.NAVIGATING,
                    activeRoute = route,
                    currentStepIndex = 0,
                    remainingDistanceMeters = route.totalDistanceMeters,
                    remainingEtaSeconds = route.estimatedDurationSeconds,
                    nextInstruction = firstInstr,
                    offRouteDistanceMeters = 0.0,
                    errorMessage = null
                )
                alertManager.emitAlert(
                    dedupKey = "nav_start",
                    message = "Walking route started. $firstInstr",
                    priority = AudioPriority.P2_NAVIGATION
                )
                true
            },
            onFailure = { err ->
                _state.value = _state.value.copy(
                    status = NavigationStatus.ERROR,
                    errorMessage = err.message ?: "Unable to calculate walking route."
                )
                alertManager.emitAlert(
                    dedupKey = "nav_route_err",
                    message = "Unable to generate walking route.",
                    priority = AudioPriority.P4_STATUS
                )
                false
            }
        )
    }

    fun stopNavigation() {
        offRouteStrikes = 0
        _pendingConfirmation.value = null
        _state.value = _state.value.copy(
            status = NavigationStatus.IDLE,
            activeRoute = null,
            currentStepIndex = 0,
            remainingDistanceMeters = 0.0,
            remainingEtaSeconds = 0.0,
            nextInstruction = "",
            offRouteDistanceMeters = 0.0,
            errorMessage = null
        )
        alertManager.emitAlert(
            dedupKey = "nav_stop",
            message = "Navigation stopped.",
            priority = AudioPriority.P4_STATUS
        )
    }

    fun repeatInstruction() {
        val current = _state.value
        val msg = if (current.status == NavigationStatus.NAVIGATING && current.nextInstruction.isNotBlank()) {
            current.nextInstruction
        } else {
            "No active navigation instruction."
        }
        alertManager.emitAlert(
            dedupKey = "nav_repeat_${System.currentTimeMillis() / 1000}",
            message = msg,
            priority = AudioPriority.P2_NAVIGATION
        )
    }

    private suspend fun handleLocationUpdate(point: GeoPoint, route: WalkingRoute) {
        val update = RouteProgressTracker.evaluateProgress(point, route, _state.value.currentStepIndex)
        if (update.arrived) {
            _state.value = _state.value.copy(
                status = NavigationStatus.ARRIVED,
                remainingDistanceMeters = 0.0,
                remainingEtaSeconds = 0.0,
                nextInstruction = update.currentInstruction,
                offRouteDistanceMeters = 0.0
            )
            alertManager.emitAlert(
                dedupKey = "nav_arrived",
                message = update.currentInstruction,
                priority = AudioPriority.P2_NAVIGATION
            )
            return
        }

        _state.value = _state.value.copy(
            currentStepIndex = update.nextStepIndex,
            remainingDistanceMeters = update.remainingDistanceMeters,
            remainingEtaSeconds = update.remainingEtaSeconds,
            nextInstruction = update.currentInstruction,
            offRouteDistanceMeters = update.offRouteDistanceMeters
        )

        if (update.stepChanged) {
            alertManager.emitAlert(
                dedupKey = "nav_step_${update.nextStepIndex}",
                message = update.currentInstruction,
                priority = AudioPriority.P2_NAVIGATION
            )
        }

        if (update.isOffRoute) {
            offRouteStrikes++
            val now = System.currentTimeMillis()
            if (offRouteStrikes >= 2 && (now - lastRerouteMs) > 15_000L) {
                lastRerouteMs = now
                offRouteStrikes = 0
                rerouteFrom(point, route)
            }
        } else {
            offRouteStrikes = 0
        }
    }

    private suspend fun rerouteFrom(origin: GeoPoint, oldRoute: WalkingRoute) {
        if (!isInternetAvailable() || !orsClient.hasApiKey()) {
            _state.value = _state.value.copy(
                errorMessage = "Off route, but internet/routing unavailable to recalculate."
            )
            return
        }
        _state.value = _state.value.copy(status = NavigationStatus.REROUTING)
        alertManager.emitAlert(
            dedupKey = "nav_reroute",
            message = "Off route. Recalculating walking route.",
            priority = AudioPriority.P2_NAVIGATION
        )
        orsClient.buildWalkingRoute(origin, oldRoute.destinationPoint, oldRoute.destinationName).fold(
            onSuccess = { newRoute ->
                val instr = newRoute.steps.firstOrNull()?.instruction ?: "Continue on updated route."
                _state.value = _state.value.copy(
                    status = NavigationStatus.NAVIGATING,
                    activeRoute = newRoute,
                    currentStepIndex = 0,
                    remainingDistanceMeters = newRoute.totalDistanceMeters,
                    remainingEtaSeconds = newRoute.estimatedDurationSeconds,
                    nextInstruction = instr,
                    offRouteDistanceMeters = 0.0
                )
                alertManager.emitAlert(
                    dedupKey = "nav_rerouted_instr",
                    message = instr,
                    priority = AudioPriority.P2_NAVIGATION
                )
            },
            onFailure = {
                _state.value = _state.value.copy(
                    status = NavigationStatus.NAVIGATING,
                    errorMessage = "Rerouting failed; retaining last route."
                )
            }
        )
    }
}
