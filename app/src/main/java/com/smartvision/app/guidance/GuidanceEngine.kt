package com.smartvision.app.guidance

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.smartvision.app.ai.SensorFusionEngine
import com.smartvision.app.audio.AudioPriorityManager
import com.smartvision.app.audio.BluetoothAudioManager
import com.smartvision.app.audio.SherpaVoiceEngine
import com.smartvision.app.audio.SpeechRecognitionManager
import com.smartvision.app.audio.TextToSpeechManager
import com.smartvision.app.connectivity.HardwareConnectionManager
import com.smartvision.app.core.config.AppSettings
import com.smartvision.app.core.config.OperatingHardwareMode
import com.smartvision.app.core.config.PerformanceProfileMode
import com.smartvision.app.core.performance.PerformanceProfileManager
import com.smartvision.app.core.permissions.PermissionHelper
import com.smartvision.app.domain.models.AudioPriority
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.domain.models.NavigationStatus
import com.smartvision.app.domain.models.ObstacleHazard
import com.smartvision.app.domain.models.VoiceIntent
import com.smartvision.app.domain.models.VoiceIntentType
import com.smartvision.app.domain.repositories.SettingsRepository
import com.smartvision.app.navigation.GoogleMapsNavigationLauncher
import com.smartvision.app.navigation.NavigationEngine
import com.smartvision.app.services.NavigationForegroundService
import com.smartvision.app.services.WalkingAssistanceService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

@Singleton
class GuidanceEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val hardwareConnectionManager: HardwareConnectionManager,
    private val sensorFusionEngine: SensorFusionEngine,
    private val navigationEngine: NavigationEngine,
    private val googleMapsLauncher: GoogleMapsNavigationLauncher,
    private val voiceIntentParser: VoiceIntentParser,
    private val conversationContext: ConversationContextManager,
    private val actionRegistry: ValidatedActionRegistry,
    private val alertManager: AlertManager,
    private val audioPriorityManager: AudioPriorityManager,
    private val bluetoothAudioManager: BluetoothAudioManager,
    private val textToSpeechManager: TextToSpeechManager,
    private val speechRecognitionManager: SpeechRecognitionManager,
    private val sherpaVoiceEngine: SherpaVoiceEngine,
    private val performanceProfileManager: PerformanceProfileManager,
    private val settingsRepository: SettingsRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _isWalkingAssistanceActive = MutableStateFlow(false)
    val isWalkingAssistanceActive: StateFlow<Boolean> = _isWalkingAssistanceActive.asStateFlow()

    private val _lastInterpretedIntent = MutableStateFlow<VoiceIntent?>(null)
    val lastInterpretedIntent: StateFlow<VoiceIntent?> = _lastInterpretedIntent.asStateFlow()

    private val _lastSpokenResponse = MutableStateFlow("")
    val lastSpokenResponse: StateFlow<String> = _lastSpokenResponse.asStateFlow()

    private val _latestHazard = MutableStateFlow<ObstacleHazard?>(null)
    val latestHazard: StateFlow<ObstacleHazard?> = _latestHazard.asStateFlow()

    private var latestSettings = AppSettings()
    private var fusionObserverJob: Job? = null
    private var previousSensorState: ConnectionState = ConnectionState.DISCONNECTED
    private var previousBtConnected: Boolean = false

    init {
        sherpaVoiceEngine.setListeners(
            onWakeWord = {
                speakStatus("wake_ack", "Listening.")
            },
            onCommand = { transcript ->
                scope.launch {
                    processVoiceTranscript(transcript)
                }
            },
            onFallbackError = { msg, _ ->
                speakStatus("voice_retry", msg)
            }
        )

        scope.launch {
            settingsRepository.settings.collect { s ->
                latestSettings = s
                textToSpeechManager.setSpeechRate(s.ttsSpeechRate)
                textToSpeechManager.setSpeechPitch(s.ttsSpeechPitch)
                audioPriorityManager.defaultCooldownMs = s.alertCooldownMs
                audioPriorityManager.criticalCooldownMs = s.criticalCooldownMs
                syncWakeWordLoop(s.handsFreeWakeWordEnabled)
            }
        }
        scope.launch {
            textToSpeechManager.lastSpokenText.collect { text ->
                if (text.isNotBlank()) {
                    _lastSpokenResponse.value = text
                    conversationContext.recordAssistantResponse(text)
                }
            }
        }
        scope.launch {
            bluetoothAudioManager.status.collect { audio ->
                if (previousBtConnected && !audio.bluetoothConnected) {
                    val msg = if (audio.hasOutputRoute) {
                        "Bluetooth earbuds disconnected. Using phone speaker."
                    } else {
                        "Audio output unavailable."
                    }
                    alertManager.emitAlert("bt_audio_lost", msg, AudioPriority.P0_CRITICAL)
                }
                previousBtConnected = audio.bluetoothConnected
            }
        }
        scope.launch {
            navigationEngine.state.collect { navState ->
                if (navState.status == NavigationStatus.NAVIGATING) {
                    startServiceCompat(NavigationForegroundService::class.java)
                } else if (navState.status == NavigationStatus.IDLE || navState.status == NavigationStatus.ERROR) {
                    stopServiceCompat(NavigationForegroundService::class.java)
                }
            }
        }
    }

    fun syncWakeWordLoop(enabled: Boolean = latestSettings.handsFreeWakeWordEnabled) {
        if (enabled &&
            latestSettings.onboardingCompleted &&
            PermissionHelper.checkStatus(context).microphoneGranted
        ) {
            sherpaVoiceEngine.startHandsFreeLoop()
        } else {
            sherpaVoiceEngine.stopHandsFreeLoop()
        }
    }

    fun startWalkingAssistance() {
        if (_isWalkingAssistanceActive.value) return
        bluetoothAudioManager.refreshAudioDevices()

        val mode = hardwareConnectionManager.currentMode.value
        val sensorConnected = hardwareConnectionManager.sensorData.value.connectionState.isOperational
        val camConnected = hardwareConnectionManager.cameraMetrics.value.connectionState.isOperational

        if (mode == OperatingHardwareMode.PHONE_CAMERA_ONLY) {
            scope.launch {
                if (!camConnected) {
                    hardwareConnectionManager.startCameraStream()
                }
            }
        } else if (!sensorConnected && !camConnected) {
            alertManager.emitAlert(
                "assist_not_connected",
                "SmartVision Wi-Fi glasses are not connected. Connect your device to start environmental assistance.",
                AudioPriority.P4_STATUS
            )
            return
        }

        _isWalkingAssistanceActive.value = true
        startServiceCompat(WalkingAssistanceService::class.java)
        sensorFusionEngine.start()
        observeFusionAndConnectivity()
        alertManager.emitAlert("assist_start", "Walking assistance started.", AudioPriority.P4_STATUS)
    }

    fun stopWalkingAssistance() {
        if (!_isWalkingAssistanceActive.value) return
        _isWalkingAssistanceActive.value = false
        fusionObserverJob?.cancel()
        fusionObserverJob = null
        sensorFusionEngine.stop()
        _latestHazard.value = null
        stopServiceCompat(WalkingAssistanceService::class.java)
        alertManager.emitAlert("assist_stop", "Walking assistance stopped.", AudioPriority.P4_STATUS)
    }

    fun toggleWalkingAssistance() {
        if (_isWalkingAssistanceActive.value) stopWalkingAssistance() else startWalkingAssistance()
    }

    fun startVoiceCommandListening() {
        val localeTag = when (latestSettings.languageCode) {
            "hi" -> "hi-IN"
            "mr" -> "mr-IN"
            else -> "en-US"
        }
        speechRecognitionManager.startListening(languageCode = localeTag) { transcript ->
            scope.launch {
                processVoiceTranscript(transcript)
            }
        }
    }

    fun stopVoiceCommandListening() {
        speechRecognitionManager.stopListening()
    }

    suspend fun processVoiceTranscript(transcript: String): VoiceIntent {
        val parsed = voiceIntentParser.parse(transcript, latestSettings.languageCode)
        val resolved = conversationContext.resolveWithContext(parsed)
        _lastInterpretedIntent.value = resolved

        val preconditions = ActionPreconditionContext(
            locationPermissionGranted = PermissionHelper.checkStatus(context).locationGranted,
            hasGlassesOrPhoneCameraReady = hardwareConnectionManager.currentMode.value == OperatingHardwareMode.PHONE_CAMERA_ONLY ||
                hardwareConnectionManager.sensorData.value.connectionState.isOperational ||
                hardwareConnectionManager.cameraMetrics.value.connectionState.isOperational,
            hasPendingDestinationConfirmation = navigationEngine.pendingConfirmation.value != null
        )
        val blocked = actionRegistry.validate(resolved, preconditions)
        if (blocked != null && !blocked.accepted) {
            speakStatus(blocked.dedupKey, blocked.spokenMessage)
            return resolved
        }

        executeVoiceIntent(resolved)
        return resolved
    }

    private suspend fun executeVoiceIntent(intent: VoiceIntent) {
        when (intent.intent) {
            VoiceIntentType.START_WALKING_ASSISTANCE -> startWalkingAssistance()
            VoiceIntentType.STOP_WALKING_ASSISTANCE -> stopWalkingAssistance()

            VoiceIntentType.OPEN_GOOGLE_MAPS -> {
                val dest = intent.destination ?: conversationContext.state.value.activeDestination
                if (dest.isNullOrBlank()) {
                    speakStatus("maps_missing_dest", "Say open Google Maps followed by a destination name.")
                } else {
                    conversationContext.recordDestinationFocus(dest, awaitingConfirmation = false)
                    val launched = googleMapsLauncher.launchWalkingNavigation(dest)
                    if (launched.launched) {
                        speakStatus(
                            "maps_launched",
                            "Launching Google Maps walking navigation to $dest. Obstacle assistance stays ready."
                        )
                    } else {
                        speakStatus("maps_err", launched.errorMessage ?: "Unable to open Google Maps.")
                    }
                }
            }

            VoiceIntentType.START_NAVIGATION -> {
                val dest = intent.destination
                if (dest.isNullOrBlank()) {
                    speakStatus("nav_prompt_dest", "Say a destination, for example, take me to College Library.")
                } else {
                    conversationContext.recordDestinationFocus(dest, awaitingConfirmation = true)
                    // Launch official Google Maps walking navigation directly when confirmed or ready
                    val msg = "Ready to navigate to $dest in Google Maps. Say yes to launch, or no to cancel."
                    navigationEngine.prepareDestination(dest)
                    speakStatus("nav_confirm", msg)
                }
            }

            VoiceIntentType.CONFIRM_YES -> {
                val pending = navigationEngine.pendingDestinationQuery.value
                    ?: conversationContext.state.value.activeDestination
                if (!pending.isNullOrBlank()) {
                    conversationContext.clearDestinationConfirmation()
                    val result = navigationEngine.startGoogleMapsWalking(pending)
                    if (result.launched) {
                        speakStatus("maps_confirm_go", "Launching Google Maps walking directions to $pending.")
                    } else {
                        speakStatus("maps_confirm_err", result.errorMessage ?: "Could not launch Google Maps.")
                    }
                } else {
                    speakStatus("nothing_confirm", "Nothing awaiting confirmation.")
                }
            }

            VoiceIntentType.CONFIRM_NO, VoiceIntentType.CANCEL -> {
                conversationContext.clearDestinationConfirmation()
                navigationEngine.stopNavigation()
                speakStatus("nav_cancelled", "Cancelled.")
            }

            VoiceIntentType.STOP_NAVIGATION -> {
                conversationContext.clearDestinationConfirmation()
                navigationEngine.stopNavigation()
            }

            VoiceIntentType.REPEAT_INSTRUCTION -> navigationEngine.repeatInstruction()

            VoiceIntentType.WHERE_AM_I -> {
                navigationEngine.startLocationTracking()
                val loc = navigationEngine.state.value.currentLocation
                val msg = if (loc != null) {
                    val lat = String.format(Locale.US, "%.4f", loc.point.latitude)
                    val lon = String.format(Locale.US, "%.4f", loc.point.longitude)
                    "Current location latitude $lat, longitude $lon, accuracy ${loc.accuracyMeters.roundToInt()} metres."
                } else {
                    "GPS location is waiting for fix."
                }
                speakStatus("where_am_i", msg)
            }

            VoiceIntentType.HOW_FAR_DESTINATION -> {
                val dest = conversationContext.state.value.activeDestination
                val msg = if (!dest.isNullOrBlank()) {
                    "Walking navigation for $dest is managed in Google Maps."
                } else {
                    "No active walking destination."
                }
                speakStatus("how_far", msg)
            }

            VoiceIntentType.WHAT_IS_AHEAD -> {
                val snap = sensorFusionEngine.snapshot.value
                val hazard = snap.activeHazard
                val msg = when {
                    hazard != null -> hazard.spokenMessage
                    snap.detections.isNotEmpty() -> {
                        val first = snap.detections.first()
                        "${first.label} detected ${first.direction.spokenLabel}."
                    }
                    snap.tofSummary?.centreMinMm != null -> {
                        val metres = snap.tofSummary.centreMinMm / 1000.0
                        String.format(Locale.US, "Nearest centre reading approximately %.1f metres.", metres)
                    }
                    else -> "No object or distance reading currently available."
                }
                speakStatus("what_ahead", msg)
            }

            VoiceIntentType.CONNECT_GLASSES -> {
                speakStatus(
                    "connect_glasses_manual",
                    "Open Devices to scan and connect your SmartVision Wi-Fi glasses."
                )
            }

            VoiceIntentType.CHECK_DEVICE_STATUS -> {
                val sensorState = hardwareConnectionManager.sensorData.value.connectionState
                val camState = hardwareConnectionManager.cameraMetrics.value.connectionState
                val bt = bluetoothAudioManager.status.value
                val btText = if (bt.bluetoothConnected) "connected" else "not connected"
                speakStatus(
                    "device_status",
                    "Wi-Fi glasses sensors ${sensorState.displayName}. Camera ${camState.displayName}. Bluetooth earbuds $btText."
                )
            }

            VoiceIntentType.CHECK_BATTERY -> {
                val phonePct = performanceProfileManager.snapshot.value.batteryPercent
                val glassesPct = hardwareConnectionManager.sensorData.value.telemetry?.batteryPercent
                val msg = buildString {
                    if (glassesPct != null) {
                        append("Glasses battery $glassesPct percent. ")
                    } else {
                        append("Glasses battery telemetry unsupported by firmware. ")
                    }
                    if (phonePct != null) {
                        append("Phone battery $phonePct percent.")
                    }
                }
                speakStatus("battery_status", msg.trim())
            }

            VoiceIntentType.SET_PROFILE -> {
                val target = intent.slots["profile"]?.let { runCatching { PerformanceProfileMode.valueOf(it) }.getOrNull() }
                if (target != null) {
                    settingsRepository.setPerformanceProfile(target)
                    speakStatus("set_profile", "Switched performance profile to ${target.label}.")
                }
            }

            VoiceIntentType.READ_PERFORMANCE -> {
                val perf = performanceProfileManager.snapshot.value
                val diag = sensorFusionEngine.snapshot.value
                speakStatus(
                    "read_perf",
                    "Profile ${perf.effectiveTier.name.lowercase()} at ${perf.targetInputSize}p, thermal ${perf.thermalStatusLabel}, AI backend ${diag.accelerationBackend}."
                )
            }

            VoiceIntentType.HELP -> {
                speakStatus(
                    "voice_help",
                    "You can say: Start walking assistance, What is ahead, Take me to College Library, Open Google Maps, Where am I, Check device status, or Switch to Lite mode."
                )
            }

            VoiceIntentType.UNKNOWN -> {
                speakStatus("unknown_cmd", "Command not recognized. Say help for available commands.")
            }
        }
    }

    private fun observeFusionAndConnectivity() {
        fusionObserverJob?.cancel()
        previousSensorState = hardwareConnectionManager.sensorData.value.connectionState
        fusionObserverJob = scope.launch {
            launch {
                sensorFusionEngine.snapshot.collect { snap ->
                    _latestHazard.value = snap.activeHazard
                    snap.activeHazard?.let { hazard ->
                        conversationContext.recordHazard(hazard.spokenMessage)
                        val sent = alertManager.emitAlert(
                            dedupKey = "hazard_${hazard.riskLevel.name}_${hazard.direction?.name ?: "NONE"}",
                            message = hazard.spokenMessage,
                            priority = hazard.priority
                        )
                        if (sent && latestSettings.hapticFeedbackEnabled &&
                            hazard.priority.level <= AudioPriority.P1_OBSTACLE_WARNING.level
                        ) {
                            triggerHapticAlert(isCritical = hazard.priority == AudioPriority.P0_CRITICAL)
                        }
                    }
                }
            }
            launch {
                hardwareConnectionManager.sensorData.collect { frame ->
                    val state = frame.connectionState
                    if (previousSensorState.isOperational &&
                        (state == ConnectionState.DISCONNECTED || state == ConnectionState.ERROR)
                    ) {
                        alertManager.emitAlert(
                            dedupKey = "sensor_disconnected",
                            message = "Distance sensor disconnected. Obstacle assistance unavailable.",
                            priority = AudioPriority.P0_CRITICAL
                        )
                    } else if (previousSensorState != ConnectionState.STALE && state == ConnectionState.STALE) {
                        alertManager.emitAlert(
                            dedupKey = "sensor_stale",
                            message = "Sensor data is stale. Check Wi-Fi glasses connection.",
                            priority = AudioPriority.P0_CRITICAL
                        )
                    }
                    previousSensorState = state
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun triggerHapticAlert(isCritical: Boolean) {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (!vibrator.hasVibrator()) return
            if (isCritical) {
                vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 140, 80, 180), -1))
            } else {
                vibrator.vibrate(VibrationEffect.createOneShot(110L, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        }
    }

    private fun speakStatus(key: String, msg: String) {
        alertManager.emitAlert(key, msg, AudioPriority.P4_STATUS)
    }

    private fun startServiceCompat(serviceClass: Class<*>) {
        runCatching {
            val intent = Intent(context, serviceClass)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private fun stopServiceCompat(serviceClass: Class<*>) {
        runCatching {
            context.stopService(Intent(context, serviceClass))
        }
    }
}
