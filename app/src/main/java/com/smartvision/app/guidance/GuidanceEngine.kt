package com.smartvision.app.guidance

import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.smartvision.app.ai.SensorFusionEngine
import com.smartvision.app.audio.AudioPriorityManager
import com.smartvision.app.audio.BluetoothAudioManager
import com.smartvision.app.audio.SpeechRecognitionManager
import com.smartvision.app.audio.TextToSpeechManager
import com.smartvision.app.connectivity.HardwareConnectionManager
import com.smartvision.app.core.config.AppSettings
import com.smartvision.app.core.config.OperatingHardwareMode
import com.smartvision.app.core.permissions.PermissionHelper
import com.smartvision.app.domain.models.AudioPriority
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.domain.models.ObstacleHazard
import com.smartvision.app.domain.models.SessionState
import com.smartvision.app.domain.models.VoiceIntent
import com.smartvision.app.domain.models.VoiceIntentType
import com.smartvision.app.domain.repositories.SettingsRepository
import com.smartvision.app.hardwarelab.DecisionTraceBuffer
import com.smartvision.app.hardwarelab.DecisionTraceEntry
import com.smartvision.app.navigation.NavigationEngine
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
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Central SmartVision assistance and voice-command coordinator.
 * Starts no sensors, camera streams, speech listeners, or foreground services on app launch;
 * resources spin up strictly on explicit user action and are released when stopped.
 */
@Singleton
class GuidanceEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val hardwareConnectionManager: HardwareConnectionManager,
    private val sensorFusionEngine: SensorFusionEngine,
    private val navigationEngine: NavigationEngine,
    private val voiceIntentParser: VoiceIntentParser,
    private val alertManager: AlertManager,
    private val audioPriorityManager: AudioPriorityManager,
    private val bluetoothAudioManager: BluetoothAudioManager,
    private val textToSpeechManager: TextToSpeechManager,
    private val speechRecognitionManager: SpeechRecognitionManager,
    private val settingsRepository: SettingsRepository,
    private val decisionTraceBuffer: DecisionTraceBuffer
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val hazardStateMachine = HazardStateMachine()
    private val sessionGeneration = AtomicLong(0L)

    private val _sessionState = MutableStateFlow(SessionState.STOPPED)
    val sessionState: StateFlow<SessionState> = _sessionState.asStateFlow()

    private val _isWalkingAssistanceActive = MutableStateFlow(false)
    val isWalkingAssistanceActive: StateFlow<Boolean> = _isWalkingAssistanceActive.asStateFlow()

    private val _lastInterpretedIntent = MutableStateFlow<VoiceIntent?>(null)
    val lastInterpretedIntent: StateFlow<VoiceIntent?> = _lastInterpretedIntent.asStateFlow()

    private val _lastSpokenResponse = MutableStateFlow("")
    val lastSpokenResponse: StateFlow<String> = _lastSpokenResponse.asStateFlow()

    private val _latestHazard = MutableStateFlow<ObstacleHazard?>(null)
    val latestHazard: StateFlow<ObstacleHazard?> = _latestHazard.asStateFlow()

    private val _lastStatusError = MutableStateFlow<String?>(null)
    val lastStatusError: StateFlow<String?> = _lastStatusError.asStateFlow()

    private val _lastHazardToTtsDispatchMs = MutableStateFlow(0L)
    val lastHazardToTtsDispatchMs: StateFlow<Long> = _lastHazardToTtsDispatchMs.asStateFlow()

    private var latestSettings = AppSettings()
    private var fusionObserverJob: Job? = null
    @Volatile
    private var fusionCoordinator: SmartVisionFusionCoordinator? = null
    private val fusionWatchdogScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var previousSensorState: ConnectionState = ConnectionState.DISCONNECTED
    private var previousBtConnected: Boolean = false
    private var lastAlertSpoken: String = ""
    private var lastFusionOutageAnnounced: Boolean = false
    @Volatile
    private var lastLiveAudioEventId: String? = null

    /**
     * Silent companion contextual review coordinator. Runs downstream of [SmartVisionFusionCoordinator]
     * with zero TTS dispatch, zero suppression, and zero steering hooks.
     */
    val contextReviewCoordinator = ContextReviewCoordinator(
        parentScope = fusionWatchdogScope,
        limitsProvider = { null }, // Uncalibrated live path reports CALIBRATION_REQUIRED until physically measured
        onEntryRecorded = { entry -> recordContextReviewTrace(entry) }
    )
    val contextReviewSnapshot: StateFlow<ContextReviewSnapshot> = contextReviewCoordinator.snapshot

    /**
     * Debug rollback switch (no UI preference): when true (default), [SmartVisionFusionCoordinator]
     * is the sole event arbiter for Wi-Fi range hazards. Flip to false to revert to legacy path.
     */
    @Volatile
    var calmFusionArbiterEnabled: Boolean = true

    init {
        scope.launch {
            settingsRepository.settings.collect { s ->
                latestSettings = s
                textToSpeechManager.setSpeechRate(s.ttsSpeechRate)
                textToSpeechManager.setSpeechPitch(s.ttsSpeechPitch)
                audioPriorityManager.defaultCooldownMs = s.alertCooldownMs
                audioPriorityManager.criticalCooldownMs = s.criticalCooldownMs
            }
        }
        scope.launch {
            textToSpeechManager.lastSpokenText.collect { text ->
                if (text.isNotBlank()) {
                    _lastSpokenResponse.value = text
                    lastAlertSpoken = text
                }
            }
        }
    }

    fun startWalkingAssistance() {
        if (_isWalkingAssistanceActive.value) return
        _lastStatusError.value = null
        bluetoothAudioManager.refreshAudioDevices()

        val mode = hardwareConnectionManager.currentMode.value
        val sensorConnected = hardwareConnectionManager.sensorData.value.connectionState.isOperational
        val camConnected = hardwareConnectionManager.cameraMetrics.value.connectionState.isOperational

        if (mode == OperatingHardwareMode.PHONE_CAMERA_ONLY) {
            if (!PermissionHelper.checkStatus(context).cameraGranted) {
                val err = "Camera permission is required for Phone Camera mode."
                _lastStatusError.value = err
                speakVoiceResponse("cam_perm_err", err)
                return
            }
            scope.launch {
                if (!camConnected) {
                    hardwareConnectionManager.startCameraStream()
                }
            }
        } else {
            if (!sensorConnected && !camConnected) {
                val err = "SmartVision glasses are not connected. Connect glasses in Devices first."
                _lastStatusError.value = err
                speakVoiceResponse("assist_not_connected", err)
                return
            }
            scope.launch {
                if (!camConnected) {
                    hardwareConnectionManager.startCameraStream()
                }
            }
        }

        val gen = sessionGeneration.incrementAndGet()
        _sessionState.value = SessionState.STARTING
        audioPriorityManager.setSessionGeneration(gen)
        hazardStateMachine.reset()
        lastFusionOutageAnnounced = false
        lastLiveAudioEventId = null
        sensorFusionEngine.currentSessionId = "sess_$gen"
        _isWalkingAssistanceActive.value = true
        if (mode == OperatingHardwareMode.REAL_HARDWARE_WIFI && calmFusionArbiterEnabled) {
            contextReviewCoordinator.startSession(gen)
            val verifiedUnits = latestSettings.calibration.takeIf { it.imuUnitsVerified }?.let {
                com.smartvision.fusion.ImuUnits(
                    it.imuAccelScaleToSi.toDouble(),
                    it.imuGyroScaleToDps.toDouble()
                )
            }
            val coord = SmartVisionFusionCoordinator(
                scope = fusionWatchdogScope,
                thresholdsProvider = { latestSettings.distanceThresholdsCm },
                calibrationProvider = { latestSettings.calibration },
                imuUnits = verifiedUnits, // Null until physically verified in Calibration Assistant
                watchdogMs = 250L,
                onLiveDecision = { d -> handleLiveFusionDecision(gen, d) },
                onShadowDecision = { d -> recordShadowFusionDecision(gen, d) },
                onLiveObservation = { d, scan, reqMs, respMs ->
                    contextReviewCoordinator.enqueue(
                        sessionGen = gen,
                        decision = d,
                        scan = scan,
                        requestMs = reqMs,
                        readyMs = respMs,
                        liveAudioEventId = lastLiveAudioEventId
                    )
                }
            )
            fusionCoordinator?.stop()
            fusionCoordinator = coord
            hardwareConnectionManager.setRawSensorCallback { json, reqMs, respMs ->
                if (sessionGeneration.get() == gen && _isWalkingAssistanceActive.value) {
                    coord.onSensors(json, reqMs, respMs)
                }
            }
            sensorFusionEngine.onCalibratedVision = { v ->
                if (sessionGeneration.get() == gen && _isWalkingAssistanceActive.value) {
                    coord.onCamera(v)
                } else if (v == null) {
                    contextReviewCoordinator.invalidateHistory("CAMERA_DISCONNECTED")
                }
            }
        } else {
            contextReviewCoordinator.stop()
            hardwareConnectionManager.setRawSensorCallback(null)
            sensorFusionEngine.onCalibratedVision = null
        }
        startAssistanceService()
        sensorFusionEngine.start()
        observeFusionAndConnectivity(gen)
        _sessionState.value = if (sensorConnected || mode == OperatingHardwareMode.PHONE_CAMERA_ONLY) SessionState.ACTIVE else SessionState.DEGRADED
        alertManager.emitAlert("assist_start", "Walking assistance started.", AudioPriority.P4_STATUS, sessionGeneration = gen)
    }

    fun stopWalkingAssistance(fromService: Boolean = false) {
        if (!_isWalkingAssistanceActive.value && _sessionState.value == SessionState.STOPPED) return
        _sessionState.value = SessionState.STOPPING
        val nextGen = sessionGeneration.incrementAndGet()
        audioPriorityManager.setSessionGeneration(nextGen)
        _isWalkingAssistanceActive.value = false
        hardwareConnectionManager.setRawSensorCallback(null)
        sensorFusionEngine.onCalibratedVision = null
        fusionCoordinator?.stop()
        fusionCoordinator = null
        contextReviewCoordinator.stop()
        lastLiveAudioEventId = null
        fusionObserverJob?.cancel()
        fusionObserverJob = null
        hazardStateMachine.invalidateAll()
        sensorFusionEngine.stop()
        _latestHazard.value = null
        audioPriorityManager.clearAll()
        scope.launch {
            hardwareConnectionManager.stopCameraStream()
        }
        if (!fromService) {
            stopAssistanceService()
        }
        _sessionState.value = SessionState.STOPPED
    }

    fun toggleWalkingAssistance() {
        if (_isWalkingAssistanceActive.value) stopWalkingAssistance() else startWalkingAssistance()
    }

    fun startVoiceCommandListening(onDestinationSpoken: ((String) -> Unit)? = null) {
        speechRecognitionManager.startListening(languageCode = "en-US") { transcript ->
            scope.launch {
                val parsed = processVoiceTranscript(transcript)
                if (parsed.intent == VoiceIntentType.NAVIGATE_TO && !parsed.destination.isNullOrBlank()) {
                    onDestinationSpoken?.invoke(parsed.destination)
                }
            }
        }
    }

    fun stopVoiceCommandListening() {
        speechRecognitionManager.stopListening()
    }

    suspend fun processVoiceTranscript(transcript: String): VoiceIntent {
        val parsed = voiceIntentParser.parse(transcript)
        _lastInterpretedIntent.value = parsed
        executeVoiceIntent(parsed)
        return parsed
    }

    private suspend fun executeVoiceIntent(intent: VoiceIntent) {
        when (intent.intent) {
            VoiceIntentType.START_ASSISTANCE -> startWalkingAssistance()
            VoiceIntentType.STOP_ASSISTANCE -> stopWalkingAssistance()

            VoiceIntentType.NAVIGATE_TO -> {
                val dest = intent.destination
                if (dest.isNullOrBlank()) {
                    speakVoiceResponse("nav_need_dest", "Say navigate to followed by a destination.")
                } else {
                    val result = navigationEngine.startGoogleMapsWalking(dest)
                    if (!result.launched) {
                        speakVoiceResponse("nav_fail", result.errorMessage ?: "Unable to launch Google Maps.")
                    }
                }
            }

            VoiceIntentType.CONNECT_GLASSES -> {
                speakVoiceResponse("conn_glasses", "Connecting to SmartVision Wi-Fi glasses.")
                hardwareConnectionManager.connectGlasses()
                hardwareConnectionManager.startCameraStream()
            }

            VoiceIntentType.DISCONNECT_GLASSES -> {
                if (_isWalkingAssistanceActive.value) {
                    stopWalkingAssistance()
                }
                hardwareConnectionManager.disconnectGlasses()
                speakVoiceResponse("disc_glasses", "SmartVision glasses disconnected.")
            }

            VoiceIntentType.CONNECT_EARBUDS, VoiceIntentType.DISCONNECT_EARBUDS -> {
                val opened = bluetoothAudioManager.openBluetoothSettings()
                val msg = if (opened) {
                    "Opening Android Bluetooth settings for earbuds."
                } else {
                    "Open Android Bluetooth settings to manage earbuds."
                }
                speakVoiceResponse("bt_settings", msg)
            }

            VoiceIntentType.VOLUME_UP -> {
                bluetoothAudioManager.adjustVolume(increase = true)
                speakVoiceResponse("vol_up", "Volume increased.")
            }

            VoiceIntentType.VOLUME_DOWN -> {
                bluetoothAudioManager.adjustVolume(increase = false)
                speakVoiceResponse("vol_down", "Volume decreased.")
            }

            VoiceIntentType.REPEAT_LAST_ALERT -> {
                val msg = lastAlertSpoken.ifBlank { "No recent alert to repeat." }
                speakVoiceResponse("repeat_${System.currentTimeMillis() / 1000}", msg)
            }

            VoiceIntentType.CONNECTION_STATUS -> {
                val sensorState = hardwareConnectionManager.sensorData.value.connectionState.displayName
                val camState = hardwareConnectionManager.cameraMetrics.value.connectionState.displayName
                val bt = bluetoothAudioManager.status.value
                val btText = if (bt.bluetoothConnected) "connected" else "not connected"
                speakVoiceResponse(
                    "conn_status",
                    "Glasses sensors $sensorState. Camera $camState. Earbuds $btText."
                )
            }

            VoiceIntentType.CANCEL -> {
                stopVoiceCommandListening()
                audioPriorityManager.clearAll()
            }

            VoiceIntentType.UNKNOWN -> {
                speakVoiceResponse("unknown_cmd", "Command not recognized.")
            }
        }
    }

    private fun observeFusionAndConnectivity(sessionGen: Long) {
        fusionObserverJob?.cancel()
        previousSensorState = hardwareConnectionManager.sensorData.value.connectionState
        previousBtConnected = bluetoothAudioManager.status.value.bluetoothConnected

        fusionObserverJob = scope.launch {
            launch {
                sensorFusionEngine.snapshot.collect { snap ->
                    if (sessionGeneration.get() != sessionGen || !_isWalkingAssistanceActive.value) return@collect
                    val useFusionArbiter = hardwareConnectionManager.currentMode.value == OperatingHardwareMode.REAL_HARDWARE_WIFI &&
                        calmFusionArbiterEnabled && fusionCoordinator != null
                    if (useFusionArbiter) {
                        // WalkingFusion is the SOLE audio arbiter for Wi-Fi range hazards (prevents duplicate speakers).
                        // Keep latest visual hazard updated for UI/diagnostics only.
                        _latestHazard.value = snap.activeHazard
                        return@collect
                    }
                    val now = android.os.SystemClock.elapsedRealtime()
                    val tofFresh = snap.tofSummary?.isFresh == true
                    val outcome = hazardStateMachine.evaluate(snap.activeHazard, now, tofFresh)
                    _latestHazard.value = snap.activeHazard?.copy(hazardId = outcome?.hazardId)

                    val hazard = snap.activeHazard
                    if (outcome != null && hazard != null) {
                        var emitted = false
                        if (outcome.shouldSpeak) {
                            emitted = alertManager.emitAlert(
                                dedupKey = "hazard_${outcome.hazardId}_${hazard.riskLevel.name}",
                                message = outcome.spokenMessage,
                                priority = outcome.priority,
                                sessionGeneration = sessionGen,
                                hazardId = outcome.hazardId,
                                validityCheck = {
                                    _isWalkingAssistanceActive.value &&
                                        sessionGeneration.get() == sessionGen &&
                                        outcome.hazardId in hazardStateMachine.activeHazardIds()
                                }
                            )
                            if (emitted) {
                                val latency = (android.os.SystemClock.elapsedRealtime() - hazard.timestampElapsedMs)
                                    .coerceAtLeast(0L)
                                _lastHazardToTtsDispatchMs.value = latency
                            }
                        }
                        decisionTraceBuffer.record(
                            DecisionTraceEntry(
                                sessionId = "sess_$sessionGen",
                                frameId = null,
                                acquisitionId = snap.tofSummary?.timestampElapsedMs,
                                trackId = hazard.trackId,
                                hazardId = outcome.hazardId,
                                utteranceId = if (emitted) "utt_${now}" else null,
                                sourceType = if (hazard.distanceReliable) "fused" else "depth_or_cam",
                                monotonicElapsedMs = now,
                                sourceTimestampMs = hazard.timestampElapsedMs,
                                confidence = hazard.rangeConfidence,
                                validityProvenance = snap.tofSummary?.acquisitionFreshness?.name ?: "NO_TOF",
                                associationReason = hazard.associationReason,
                                riskBefore = outcome.lifecycle.name,
                                riskAfter = hazard.riskLevel.name,
                                suppressionReason = outcome.suppressionReason,
                                queueAgeMs = (now - hazard.timestampElapsedMs).coerceAtLeast(0L),
                                outputMessage = if (emitted) outcome.spokenMessage else null
                            )
                        )
                    }
                }
            }
            launch {
                hardwareConnectionManager.sensorData.collect { frame ->
                    if (sessionGeneration.get() != sessionGen || !_isWalkingAssistanceActive.value) return@collect
                    val state = frame.connectionState
                    if (previousSensorState.isOperational &&
                        (state == ConnectionState.DISCONNECTED || state == ConnectionState.ERROR)
                    ) {
                        hazardStateMachine.invalidateAll()
                        _sessionState.value = SessionState.DEGRADED
                        alertManager.emitAlert(
                            dedupKey = "sensor_lost",
                            message = "Obstacle assistance unavailable.",
                            priority = AudioPriority.P0_CRITICAL,
                            sessionGeneration = sessionGen
                        )
                    } else if (previousSensorState != ConnectionState.STALE && state == ConnectionState.STALE) {
                        hazardStateMachine.invalidateAll()
                        _sessionState.value = SessionState.DEGRADED
                        alertManager.emitAlert(
                            dedupKey = "sensor_stale",
                            message = "Sensor telemetry stale.",
                            priority = AudioPriority.P1_OBSTACLE_WARNING,
                            sessionGeneration = sessionGen
                        )
                    } else if (!previousSensorState.isOperational && state == ConnectionState.LIVE) {
                        _sessionState.value = SessionState.ACTIVE
                    }
                    previousSensorState = state
                }
            }
            launch {
                bluetoothAudioManager.status.collect { audio ->
                    if (sessionGeneration.get() != sessionGen || !_isWalkingAssistanceActive.value) return@collect
                    if (previousBtConnected && !audio.bluetoothConnected) {
                        val msg = if (audio.hasOutputRoute) {
                            "Bluetooth earbuds disconnected. Using phone speaker."
                        } else {
                            "Audio output unavailable."
                        }
                        alertManager.emitAlert("bt_lost", msg, AudioPriority.P0_CRITICAL, sessionGeneration = sessionGen)
                    }
                    previousBtConnected = audio.bluetoothConnected
                }
            }
        }
    }

    private fun handleLiveFusionDecision(sessionGen: Long, d: com.smartvision.fusion.WalkingFusion.Decision) {
        if (d.cancelPending) {
            alertManager.cancelPendingHazards(sessionGen)
        }
        if (sessionGeneration.get() != sessionGen || !_isWalkingAssistanceActive.value) return
        val now = android.os.SystemClock.elapsedRealtime()
        val coord = fusionCoordinator ?: return

        // Announce sustained range loss once per outage with recovery transition
        if (d.state == com.smartvision.fusion.WalkingFusion.State.UNAVAILABLE) {
            if (!lastFusionOutageAnnounced) {
                lastFusionOutageAnnounced = true
                _sessionState.value = SessionState.DEGRADED
                alertManager.emitAlert(
                    dedupKey = "fusion_range_lost_$sessionGen",
                    message = "Distance assistance unavailable.",
                    priority = AudioPriority.P1_OBSTACLE_WARNING,
                    sessionGeneration = sessionGen,
                    utteranceId = "sv_outage_$sessionGen"
                )
            }
        } else if (d.state != com.smartvision.fusion.WalkingFusion.State.STOPPED &&
            d.state != com.smartvision.fusion.WalkingFusion.State.WAITING &&
            lastFusionOutageAnnounced
        ) {
            lastFusionOutageAnnounced = false
            _sessionState.value = SessionState.ACTIVE
            alertManager.emitAlert(
                dedupKey = "fusion_range_recovered_$sessionGen",
                message = "Distance assistance resumed.",
                priority = AudioPriority.P4_STATUS,
                sessionGeneration = sessionGen,
                utteranceId = "sv_recover_$sessionGen"
            )
        }

        val alert = d.alert
        var emitted = false
        var msg: String? = null
        var emittedEventId: String? = null
        if (alert != null) {
            msg = alert.words()
            val candidateUtteranceId = "sv_${sessionGen}_${alert.token}"
            val prio = when (alert.risk) {
                com.smartvision.fusion.WalkingFusion.Risk.CRITICAL -> AudioPriority.P0_CRITICAL
                com.smartvision.fusion.WalkingFusion.Risk.WARNING -> AudioPriority.P1_OBSTACLE_WARNING
                else -> AudioPriority.P4_STATUS
            }
            val expiresMs = (alert.expiresMs - now).coerceIn(100L, 4_000L)
            emitted = alertManager.emitAlert(
                dedupKey = "wf_${sessionGen}_${alert.token}",
                message = msg,
                priority = prio,
                expiresAfterMs = expiresMs,
                sessionGeneration = sessionGen,
                hazardId = "wf_zone_${d.zone}",
                utteranceId = candidateUtteranceId,
                validityCheck = {
                    _isWalkingAssistanceActive.value &&
                        sessionGeneration.get() == sessionGen &&
                        coord.canDispatchLive(alert)
                },
                onDelivery = { started -> coord.reportLiveDelivery(alert, started) }
            )
            if (emitted) {
                emittedEventId = candidateUtteranceId
                _lastHazardToTtsDispatchMs.value = (android.os.SystemClock.elapsedRealtime() - now).coerceAtLeast(0L)
            }
        }
        lastLiveAudioEventId = emittedEventId

        decisionTraceBuffer.record(
            DecisionTraceEntry(
                sessionId = "sess_$sessionGen",
                frameId = null,
                acquisitionId = null,
                trackId = null,
                hazardId = if (d.zone >= 0) "wf_zone_${d.zone}" else null,
                utteranceId = if (emitted && alert != null) "sv_${sessionGen}_${alert.token}" else null,
                sourceType = "walking_fusion_live",
                monotonicElapsedMs = now,
                sourceTimestampMs = now,
                confidence = null,
                validityProvenance = d.state.name,
                associationReason = "motion=${d.motion.name},valid=${d.validZones},cancel=${d.cancelPending}",
                riskBefore = d.state.name,
                riskAfter = d.risk.name,
                suppressionReason = if (alert == null) "arbiter_calm" else if (!emitted) "audio_rejected" else null,
                queueAgeMs = 0L,
                outputMessage = if (emitted) msg else null
            )
        )
    }

    private fun recordShadowFusionDecision(sessionGen: Long, d: com.smartvision.fusion.WalkingFusion.Decision) {
        if (d.alert == null && d.risk == com.smartvision.fusion.WalkingFusion.Risk.NONE) return
        val now = android.os.SystemClock.elapsedRealtime()
        decisionTraceBuffer.record(
            DecisionTraceEntry(
                sessionId = "sess_$sessionGen",
                frameId = null,
                acquisitionId = null,
                trackId = null,
                hazardId = if (d.zone >= 0) "wf_shadow_zone_${d.zone}" else null,
                utteranceId = null, // Shadow NEVER outputs audio
                sourceType = "walking_fusion_shadow",
                monotonicElapsedMs = now,
                sourceTimestampMs = now,
                confidence = null,
                validityProvenance = d.state.name,
                associationReason = "shadow_raw_override=true,motion=${d.motion.name},valid=${d.validZones}",
                riskBefore = d.state.name,
                riskAfter = d.risk.name,
                suppressionReason = "shadow_only_no_audio",
                queueAgeMs = 0L,
                outputMessage = d.alert?.words()
            )
        )
    }

    private fun recordContextReviewTrace(entry: ContextReviewEntry) {
        decisionTraceBuffer.record(
            DecisionTraceEntry(
                sessionId = "sess_${sessionGeneration.get()}",
                frameId = null,
                acquisitionId = null,
                trackId = entry.trackId?.toInt(),
                hazardId = entry.zone?.let { "ctx_zone_$it" },
                utteranceId = null, // Silent comparison mode NEVER dispatches audio
                sourceType = "context_review_silent",
                monotonicElapsedMs = entry.timestampElapsedMs,
                sourceTimestampMs = entry.timestampElapsedMs,
                confidence = null,
                validityProvenance = entry.sourceFreshness,
                associationReason = "proposal=${entry.proposal},trend=${entry.trend ?: "UNKNOWN"},path=${entry.path ?: "UNKNOWN"},close=${entry.closingMmPerSecond ?: "UNKNOWN"},liveAudio=${entry.liveAudioEventId ?: "none"}",
                riskBefore = entry.liveBaselineRisk,
                riskAfter = entry.proposal,
                suppressionReason = entry.reason,
                queueAgeMs = entry.queueAgeMs,
                outputMessage = null
            )
        )
    }

    fun runSyntheticContextCheck(): ContextReviewSnapshot =
        contextReviewCoordinator.runSyntheticFixtureReplay()

    private fun speakVoiceResponse(key: String, msg: String) {
        alertManager.emitAlert(key, msg, AudioPriority.P3_VOICE_RESPONSE)
    }

    private fun startAssistanceService() {
        runCatching {
            val intent = Intent(context, WalkingAssistanceService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }.onFailure { err ->
            Log.w(TAG, "Unable to start WalkingAssistanceService: ${err.message}")
            _lastStatusError.value = "Background assistance service restricted by system (${err.message})."
        }
    }

    private fun stopAssistanceService() {
        runCatching {
            context.stopService(Intent(context, WalkingAssistanceService::class.java))
        }.onFailure { err ->
            Log.w(TAG, "Unable to stop WalkingAssistanceService: ${err.message}")
        }
    }

    companion object {
        private const val TAG = "GuidanceEngine"
    }
}
