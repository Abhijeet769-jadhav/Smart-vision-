package com.smartvision.app.guidance

import android.content.Context
import android.content.Intent
import android.os.Build
import com.smartvision.app.ai.SensorFusionEngine
import com.smartvision.app.audio.AudioPriorityManager
import com.smartvision.app.audio.BluetoothAudioManager
import com.smartvision.app.audio.SpeechRecognitionManager
import com.smartvision.app.audio.TextToSpeechManager
import com.smartvision.app.connectivity.HardwareConnectionManager
import com.smartvision.app.domain.models.AudioPriority
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.domain.models.NavigationStatus
import com.smartvision.app.domain.models.ObstacleHazard
import com.smartvision.app.domain.models.VoiceIntent
import com.smartvision.app.domain.models.VoiceIntentType
import com.smartvision.app.domain.repositories.SettingsRepository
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

/**
 * Central SmartVision guidance engine coordinating:
 * - Simultaneous Walking Assistance (local AI + ToF + IMU) and GPS Navigation
 * - Audio priority scheduling (P0 critical/failure -> P4 status)
 * - Deterministic voice command execution & confirmation flows
 * - Explicit sensor/audio disconnect announcements
 */
@Singleton
class GuidanceEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val hardwareConnectionManager: HardwareConnectionManager,
    private val sensorFusionEngine: SensorFusionEngine,
    private val navigationEngine: NavigationEngine,
    private val bluetoothAudioManager: BluetoothAudioManager,
    private val textToSpeechManager: TextToSpeechManager,
    private val speechRecognitionManager: SpeechRecognitionManager,
    private val audioPriorityManager: AudioPriorityManager,
    private val alertManager: AlertManager,
    private val voiceIntentParser: VoiceIntentParser,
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

    private var fusionObserverJob: Job? = null
    private var previousSensorState: ConnectionState = ConnectionState.DISCONNECTED
    private var previousBtConnected: Boolean = false

    init {
        scope.launch {
            settingsRepository.settings.collect { s ->
                textToSpeechManager.setSpeechRate(s.ttsSpeechRate)
                audioPriorityManager.defaultCooldownMs = s.alertCooldownMs
                audioPriorityManager.criticalCooldownMs = s.criticalCooldownMs
            }
        }
        scope.launch {
            textToSpeechManager.lastSpokenText.collect { text ->
                if (text.isNotBlank()) {
                    _lastSpokenResponse.value = text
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
                } else if (navState.status == NavigationStatus.IDLE || navState.status == NavigationStatus.ARRIVED) {
                    stopServiceCompat(NavigationForegroundService::class.java)
                }
            }
        }
    }

    fun startWalkingAssistance() {
        if (_isWalkingAssistanceActive.value) return
        _isWalkingAssistanceActive.value = true
        bluetoothAudioManager.refreshAudioDevices()
        startServiceCompat(WalkingAssistanceService::class.java)

        scope.launch {
            if (hardwareConnectionManager.sensorData.value.connectionState == ConnectionState.DISCONNECTED) {
                hardwareConnectionManager.connectGlasses()
            }
            if (hardwareConnectionManager.cameraMetrics.value.connectionState == ConnectionState.DISCONNECTED) {
                hardwareConnectionManager.startCameraStream()
            }
        }

        sensorFusionEngine.start()
        observeFusionAndConnectivity()

        val modePrefix = if (hardwareConnectionManager.currentMode.value.isSimulated) {
            "Walking assistance started in simulation mode."
        } else {
            "Walking assistance started."
        }
        alertManager.emitAlert("assist_start", modePrefix, AudioPriority.P4_STATUS)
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
        speechRecognitionManager.startListening { transcript ->
            scope.launch {
                processVoiceTranscript(transcript)
            }
        }
    }

    fun stopVoiceCommandListening() {
        speechRecognitionManager.stopListening()
    }

    suspend fun processVoiceTranscript(transcript: String): VoiceIntent {
        val intent = voiceIntentParser.parse(transcript)
        _lastInterpretedIntent.value = intent
        executeVoiceIntent(intent)
        return intent
    }

    private suspend fun executeVoiceIntent(intent: VoiceIntent) {
        when (intent.intent) {
            VoiceIntentType.START_WALKING_ASSISTANCE -> startWalkingAssistance()
            VoiceIntentType.STOP_WALKING_ASSISTANCE -> stopWalkingAssistance()

            VoiceIntentType.START_NAVIGATION -> {
                val dest = intent.destination
                if (dest.isNullOrBlank()) {
                    speakStatus("nav_prompt_dest", "Please say a destination, for example, take me to College Library.")
                } else {
                    val results = navigationEngine.searchDestinations(dest)
                    val top = results.firstOrNull()
                    if (top != null) {
                        val demoLabel = if (top.isDemo) " demo route" else ""
                        speakStatus(
                            "nav_confirm",
                            "Found ${top.name}$demoLabel. Say yes to start navigation, or no to cancel."
                        )
                    } else {
                        speakStatus("nav_not_found", "Could not find destination $dest.")
                    }
                }
            }

            VoiceIntentType.CONFIRM_YES -> {
                if (navigationEngine.pendingConfirmation.value != null) {
                    navigationEngine.confirmAndStartRoute()
                } else {
                    speakStatus("nothing_confirm", "Nothing awaiting confirmation.")
                }
            }

            VoiceIntentType.CONFIRM_NO, VoiceIntentType.CANCEL -> {
                if (navigationEngine.pendingConfirmation.value != null) {
                    navigationEngine.cancelPendingConfirmation()
                    speakStatus("nav_cancelled", "Destination cancelled.")
                } else if (navigationEngine.state.value.status == NavigationStatus.NAVIGATING) {
                    navigationEngine.stopNavigation()
                } else {
                    speakStatus("cancelled", "Cancelled.")
                }
            }

            VoiceIntentType.STOP_NAVIGATION -> navigationEngine.stopNavigation()
            VoiceIntentType.REPEAT_INSTRUCTION -> navigationEngine.repeatInstruction()

            VoiceIntentType.WHERE_AM_I -> {
                navigationEngine.startLocationTracking()
                val loc = navigationEngine.state.value.currentLocation
                val msg = if (loc != null) {
                    val lat = String.format(Locale.US, "%.4f", loc.point.latitude)
                    val lon = String.format(Locale.US, "%.4f", loc.point.longitude)
                    "Current location latitude $lat, longitude $lon, accuracy ${loc.accuracyMeters.roundToInt()} metres."
                } else {
                    "GPS location is not available yet."
                }
                speakStatus("where_am_i", msg)
            }

            VoiceIntentType.HOW_FAR_DESTINATION -> {
                val nav = navigationEngine.state.value
                val msg = if (nav.status == NavigationStatus.NAVIGATING) {
                    val dist = nav.remainingDistanceMeters.roundToInt()
                    val mins = (nav.remainingEtaSeconds / 60.0).roundToInt().coerceAtLeast(1)
                    "Destination is approximately $dist metres away, about $mins minutes walking."
                } else {
                    "No active walking route."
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
                    else -> "No object or distance reading currently detected."
                }
                speakStatus("what_ahead", msg)
            }

            VoiceIntentType.CONNECT_GLASSES -> {
                speakStatus("connect_glasses", "Connecting to SmartVision glasses.")
                hardwareConnectionManager.connectGlasses()
                hardwareConnectionManager.startCameraStream()
            }

            VoiceIntentType.CHECK_DEVICE_STATUS -> {
                val sensorState = hardwareConnectionManager.sensorData.value.connectionState
                val camState = hardwareConnectionManager.cameraMetrics.value.connectionState
                val bt = bluetoothAudioManager.status.value
                val btText = if (bt.bluetoothConnected) "connected" else "not connected"
                speakStatus(
                    "device_status",
                    "Glasses sensors ${sensorState.displayName}. Camera ${camState.displayName}. Bluetooth earbuds $btText."
                )
            }

            VoiceIntentType.CHECK_BATTERY -> {
                val pct = hardwareConnectionManager.sensorData.value.telemetry?.batteryPercent
                val msg = if (pct != null) {
                    "Smart glasses battery is $pct percent."
                } else {
                    "Battery telemetry unavailable."
                }
                speakStatus("battery_status", msg)
            }

            VoiceIntentType.UNKNOWN -> {
                speakStatus("unknown_cmd", "Command not recognized. Say what is ahead, take me to a destination, or check device status.")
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
                        alertManager.emitAlert(
                            dedupKey = "hazard_${hazard.riskLevel.name}_${hazard.direction?.name ?: "NONE"}",
                            message = hazard.spokenMessage,
                            priority = hazard.priority
                        )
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
                            message = "Sensor data is stale. Check glasses connection.",
                            priority = AudioPriority.P0_CRITICAL
                        )
                    }
                    previousSensorState = state
                }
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
