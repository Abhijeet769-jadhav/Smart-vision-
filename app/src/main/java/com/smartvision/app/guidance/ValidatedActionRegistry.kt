package com.smartvision.app.guidance

import com.smartvision.app.domain.models.VoiceIntent
import com.smartvision.app.domain.models.VoiceIntentType
import javax.inject.Inject
import javax.inject.Singleton

data class ActionPreconditionContext(
    val locationPermissionGranted: Boolean,
    val hasGlassesOrPhoneCameraReady: Boolean,
    val hasPendingDestinationConfirmation: Boolean
)

data class ValidatedActionResult(
    val accepted: Boolean,
    val spokenMessage: String,
    val dedupKey: String,
    val blockedReason: String? = null
)

/**
 * Centralized Validated Action Registry guaranteeing every voice intent passes explicit
 * capability/precondition validation before side effects occur.
 */
@Singleton
class ValidatedActionRegistry @Inject constructor() {

    private data class ActionSpec(
        val requiresDestination: Boolean = false,
        val requiresLocationPermission: Boolean = false,
        val requiresSensorOrCamera: Boolean = false
    )

    private val registry: Map<VoiceIntentType, ActionSpec> = mapOf(
        VoiceIntentType.START_WALKING_ASSISTANCE to ActionSpec(requiresSensorOrCamera = true),
        VoiceIntentType.STOP_WALKING_ASSISTANCE to ActionSpec(),
        VoiceIntentType.START_NAVIGATION to ActionSpec(requiresLocationPermission = false),
        VoiceIntentType.OPEN_GOOGLE_MAPS to ActionSpec(),
        VoiceIntentType.WHERE_AM_I to ActionSpec(requiresLocationPermission = true),
        VoiceIntentType.REPEAT_INSTRUCTION to ActionSpec(),
        VoiceIntentType.HOW_FAR_DESTINATION to ActionSpec(),
        VoiceIntentType.WHAT_IS_AHEAD to ActionSpec(),
        VoiceIntentType.STOP_NAVIGATION to ActionSpec(),
        VoiceIntentType.CONFIRM_YES to ActionSpec(),
        VoiceIntentType.CONFIRM_NO to ActionSpec(),
        VoiceIntentType.CANCEL to ActionSpec(),
        VoiceIntentType.CONNECT_GLASSES to ActionSpec(),
        VoiceIntentType.CHECK_DEVICE_STATUS to ActionSpec(),
        VoiceIntentType.CHECK_BATTERY to ActionSpec(),
        VoiceIntentType.SET_PROFILE to ActionSpec(),
        VoiceIntentType.READ_PERFORMANCE to ActionSpec(),
        VoiceIntentType.HELP to ActionSpec(),
        VoiceIntentType.UNKNOWN to ActionSpec()
    )

    fun validate(intent: VoiceIntent, preconditions: ActionPreconditionContext): ValidatedActionResult? {
        val spec = registry[intent.intent] ?: return ValidatedActionResult(
            accepted = false,
            spokenMessage = "Unsupported action.",
            dedupKey = "action_unsupported",
            blockedReason = "Unregistered intent ${intent.intent}"
        )

        if (spec.requiresDestination && intent.destination.isNullOrBlank()) {
            return ValidatedActionResult(
                accepted = false,
                spokenMessage = "Please specify a destination.",
                dedupKey = "action_missing_dest",
                blockedReason = "Missing destination slot"
            )
        }
        if (spec.requiresLocationPermission && !preconditions.locationPermissionGranted) {
            return ValidatedActionResult(
                accepted = false,
                spokenMessage = "Location permission is required for GPS position.",
                dedupKey = "action_no_location_perm",
                blockedReason = "ACCESS_FINE_LOCATION missing"
            )
        }
        if (spec.requiresSensorOrCamera && !preconditions.hasGlassesOrPhoneCameraReady) {
            return ValidatedActionResult(
                accepted = false,
                spokenMessage = "SmartVision Wi-Fi glasses are not connected. Open Devices to connect your Wi-Fi glasses.",
                dedupKey = "assist_not_connected",
                blockedReason = "Wi-Fi glasses disconnected"
            )
        }
        return null // Validation passed -> proceed to registered handler
    }

    fun registeredIntents(): Set<VoiceIntentType> = registry.keys
}
