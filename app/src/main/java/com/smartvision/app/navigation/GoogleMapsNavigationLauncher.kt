package com.smartvision.app.navigation

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.smartvision.app.domain.models.GeoPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

data class MapsLaunchResult(
    val launched: Boolean,
    val usedOfficialApp: Boolean,
    val destinationLabel: String,
    val uriString: String,
    val errorMessage: String? = null
)

/**
 * Launches the official Google Maps Android application for pedestrian walking navigation
 * using standard Android Intents (`google.navigation:q=...&mode=w`), requiring zero paid APIs.
 * Concurrent walking obstacle assistance remains active via SmartVision's ForegroundService.
 */
@Singleton
class GoogleMapsNavigationLauncher @Inject constructor(
    @ApplicationContext private val context: Context
) {
    fun buildOfficialWalkingUri(destination: String?, point: GeoPoint?): Uri {
        val target = when {
            point != null -> "${point.latitude},${point.longitude}"
            !destination.isNullOrBlank() -> destination.trim()
            else -> ""
        }
        return Uri.parse("google.navigation:q=${Uri.encode(target)}&mode=w")
    }

    fun buildBrowserFallbackUri(destination: String?, point: GeoPoint?): Uri {
        val target = when {
            point != null -> "${point.latitude},${point.longitude}"
            !destination.isNullOrBlank() -> destination.trim()
            else -> ""
        }
        return Uri.parse("https://www.google.com/maps/dir/?api=1&destination=${Uri.encode(target)}&travelmode=walking")
    }

    fun buildWalkingIntent(destination: String?, point: GeoPoint?): Pair<Intent, Boolean> {
        val navUri = buildOfficialWalkingUri(destination, point)
        val appIntent = Intent(Intent.ACTION_VIEW, navUri).apply {
            setPackage(GOOGLE_MAPS_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pm = context.packageManager
        if (appIntent.resolveActivity(pm) != null) {
            return appIntent to true
        }
        val fallbackUri = buildBrowserFallbackUri(destination, point)
        val fallbackIntent = Intent(Intent.ACTION_VIEW, fallbackUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return fallbackIntent to false
    }

    fun launchWalkingNavigation(destination: String?, point: GeoPoint? = null): MapsLaunchResult {
        val label = destination?.trim()?.takeIf { it.isNotEmpty() }
            ?: point?.let { "${it.latitude}, ${it.longitude}" }
            ?: ""
        if (label.isEmpty()) {
            return MapsLaunchResult(
                launched = false,
                usedOfficialApp = false,
                destinationLabel = "",
                uriString = "",
                errorMessage = "Specify a destination before launching Google Maps."
            )
        }

        val (intent, official) = buildWalkingIntent(destination, point)
        return runCatching {
            context.startActivity(intent)
            MapsLaunchResult(
                launched = true,
                usedOfficialApp = official,
                destinationLabel = label,
                uriString = intent.dataString.orEmpty()
            )
        }.getOrElse { err ->
            MapsLaunchResult(
                launched = false,
                usedOfficialApp = false,
                destinationLabel = label,
                uriString = intent.dataString.orEmpty(),
                errorMessage = err.message ?: "Unable to launch Google Maps on this device."
            )
        }
    }

    fun launchMapsHome(): MapsLaunchResult {
        val pm = context.packageManager
        val launchIntent = pm.getLaunchIntentForPackage(GOOGLE_MAPS_PACKAGE)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val fallbackUri = Uri.parse("https://maps.google.com/")
        val targetIntent = launchIntent ?: Intent(Intent.ACTION_VIEW, fallbackUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(targetIntent)
            MapsLaunchResult(
                launched = true,
                usedOfficialApp = launchIntent != null,
                destinationLabel = "Google Maps",
                uriString = targetIntent.dataString.orEmpty()
            )
        }.getOrElse { err ->
            MapsLaunchResult(
                launched = false,
                usedOfficialApp = false,
                destinationLabel = "Google Maps",
                uriString = "",
                errorMessage = err.message ?: "Google Maps is not available on this device."
            )
        }
    }

    companion object {
        const val GOOGLE_MAPS_PACKAGE = "com.google.android.apps.maps"
    }
}
