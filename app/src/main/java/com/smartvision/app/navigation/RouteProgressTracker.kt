package com.smartvision.app.navigation

import com.smartvision.app.domain.models.GeoPoint
import com.smartvision.app.domain.models.WalkingRoute
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

data class RouteProgressUpdate(
    val nextStepIndex: Int,
    val stepChanged: Boolean,
    val remainingDistanceMeters: Double,
    val remainingEtaSeconds: Double,
    val offRouteDistanceMeters: Double,
    val isOffRoute: Boolean,
    val arrived: Boolean,
    val currentInstruction: String
)

/**
 * Pure Kotlin pedestrian route tracker computing Haversine distances, polyline deviation,
 * step advancement, remaining distance/ETA, and arrival detection.
 */
object RouteProgressTracker {

    private const val EARTH_RADIUS_METERS = 6_371_000.0
    const val STEP_ADVANCE_RADIUS_M = 15.0
    const val ARRIVAL_RADIUS_M = 15.0
    const val OFF_ROUTE_THRESHOLD_M = 28.0
    private const val AVERAGE_WALKING_MPS = 1.25

    fun evaluateProgress(
        currentLocation: GeoPoint,
        route: WalkingRoute,
        currentStepIndex: Int
    ): RouteProgressUpdate {
        val distToDest = distanceMeters(currentLocation, route.destinationPoint)
        if (distToDest <= ARRIVAL_RADIUS_M) {
            return RouteProgressUpdate(
                nextStepIndex = (route.steps.size - 1).coerceAtLeast(0),
                stepChanged = false,
                remainingDistanceMeters = 0.0,
                remainingEtaSeconds = 0.0,
                offRouteDistanceMeters = 0.0,
                isOffRoute = false,
                arrived = true,
                currentInstruction = "You have arrived at ${route.destinationName}."
            )
        }

        val steps = route.steps
        var stepIdx = currentStepIndex.coerceIn(0, (steps.size - 1).coerceAtLeast(0))
        var stepChanged = false

        if (steps.isNotEmpty()) {
            val currentStep = steps[stepIdx]
            val distToTarget = distanceMeters(currentLocation, currentStep.targetPoint)
            if (distToTarget <= STEP_ADVANCE_RADIUS_M && stepIdx < steps.lastIndex) {
                stepIdx++
                stepChanged = true
            }
        }

        val remainingFromSteps = if (steps.isNotEmpty()) {
            val activeStep = steps[stepIdx]
            val distToStepEnd = distanceMeters(currentLocation, activeStep.targetPoint)
            val tailDistance = steps.drop(stepIdx + 1).sumOf { it.distanceMeters }
            distToStepEnd + tailDistance
        } else {
            distToDest
        }

        val polyDeviation = distanceToPolylineMeters(currentLocation, route.polyline)
        val instruction = steps.getOrNull(stepIdx)?.instruction
            ?: "Continue towards ${route.destinationName}."

        return RouteProgressUpdate(
            nextStepIndex = stepIdx,
            stepChanged = stepChanged,
            remainingDistanceMeters = remainingFromSteps,
            remainingEtaSeconds = remainingFromSteps / AVERAGE_WALKING_MPS,
            offRouteDistanceMeters = polyDeviation,
            isOffRoute = polyDeviation > OFF_ROUTE_THRESHOLD_M,
            arrived = false,
            currentInstruction = instruction
        )
    }

    fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
        val dLat = Math.toRadians(b.latitude - a.latitude)
        val dLon = Math.toRadians(b.longitude - a.longitude)
        val lat1 = Math.toRadians(a.latitude)
        val lat2 = Math.toRadians(b.latitude)
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(lat1) * cos(lat2) * sin(dLon / 2) * sin(dLon / 2)
        val c = 2 * atan2(sqrt(h), sqrt(1 - h))
        return EARTH_RADIUS_METERS * c
    }

    fun distanceToPolylineMeters(point: GeoPoint, polyline: List<GeoPoint>): Double {
        if (polyline.isEmpty()) return 0.0
        if (polyline.size == 1) return distanceMeters(point, polyline[0])
        var minDist = Double.MAX_VALUE
        for (i in 0 until polyline.lastIndex) {
            val d = distancePointToSegmentMeters(point, polyline[i], polyline[i + 1])
            minDist = min(minDist, d)
        }
        return minDist
    }

    private fun distancePointToSegmentMeters(p: GeoPoint, a: GeoPoint, b: GeoPoint): Double {
        val refLatRad = Math.toRadians(p.latitude)
        val mPerDegLat = 111_132.92
        val mPerDegLon = 111_412.84 * cos(refLatRad).coerceAtLeast(0.01)

        val ax = (a.longitude - p.longitude) * mPerDegLon
        val ay = (a.latitude - p.latitude) * mPerDegLat
        val bx = (b.longitude - p.longitude) * mPerDegLon
        val by = (b.latitude - p.latitude) * mPerDegLat

        val dx = bx - ax
        val dy = by - ay
        val lenSq = dx * dx + dy * dy
        if (lenSq < 1e-6) return sqrt(ax * ax + ay * ay)

        val t = (-(ax * dx + ay * dy) / lenSq).coerceIn(0.0, 1.0)
        val projX = ax + t * dx
        val projY = ay + t * dy
        return sqrt(projX * projX + projY * projY)
    }
}
