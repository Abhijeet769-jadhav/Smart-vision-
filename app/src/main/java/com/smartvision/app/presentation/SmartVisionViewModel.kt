package com.smartvision.app.presentation

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.smartvision.app.ai.ModelManager
import com.smartvision.app.ai.SensorFusionEngine
import com.smartvision.app.audio.BluetoothAudioManager
import com.smartvision.app.audio.SpeechRecognitionManager
import com.smartvision.app.audio.TextToSpeechManager
import com.smartvision.app.connectivity.HardwareConnectionManager
import com.smartvision.app.core.config.AppSettings
import com.smartvision.app.core.config.OperatingHardwareMode
import com.smartvision.app.core.permissions.PermissionHelper
import com.smartvision.app.core.permissions.PermissionStatus
import com.smartvision.app.domain.repositories.SettingsRepository
import com.smartvision.app.guidance.GuidanceEngine
import com.smartvision.app.hardwarelab.HardwareTestManager
import com.smartvision.app.hardwarelab.ReportExportFormat
import com.smartvision.app.navigation.NavigationEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SmartVisionViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    val settingsRepository: SettingsRepository,
    val hardwareConnectionManager: HardwareConnectionManager,
    val sensorFusionEngine: SensorFusionEngine,
    val modelManager: ModelManager,
    val navigationEngine: NavigationEngine,
    val guidanceEngine: GuidanceEngine,
    val bluetoothAudioManager: BluetoothAudioManager,
    val textToSpeechManager: TextToSpeechManager,
    val speechRecognitionManager: SpeechRecognitionManager,
    val hardwareTestManager: HardwareTestManager
) : ViewModel() {

    val settings: StateFlow<AppSettings> = settingsRepository.settings

    private val _permissions = MutableStateFlow(PermissionHelper.checkStatus(appContext))
    val permissions: StateFlow<PermissionStatus> = _permissions.asStateFlow()

    val sensorData = hardwareConnectionManager.sensorData
    val sensorLastError = hardwareConnectionManager.sensorLastError
    val discoveredDevices = hardwareConnectionManager.discoveredDevices
    val isScanning = hardwareConnectionManager.isScanning
    val latestCameraFrame = hardwareConnectionManager.latestCameraFrame
    val cameraMetrics = hardwareConnectionManager.cameraMetrics

    val fusionSnapshot = sensorFusionEngine.snapshot
    val isAssistanceActive = guidanceEngine.isWalkingAssistanceActive
    val latestHazard = guidanceEngine.latestHazard
    val lastGuidanceError = guidanceEngine.lastStatusError
    val lastInterpretedIntent = guidanceEngine.lastInterpretedIntent
    val lastSpokenResponse = guidanceEngine.lastSpokenResponse

    val navigationState = navigationEngine.state
    val audioStatus = bluetoothAudioManager.status
    val ttsReady = textToSpeechManager.isReady
    val speechState = speechRecognitionManager.state
    val speechTranscript = speechRecognitionManager.transcript
    val speechError = speechRecognitionManager.errorMessage

    val selfTestRunning = hardwareTestManager.selfTestRunner.isRunning
    val selfTestReport = hardwareTestManager.selfTestRunner.latestReport
    val lastSingleTestResult = hardwareTestManager.lastSingleTestResult
    val lastTestDetections = hardwareTestManager.lastTestDetections
    val engineeringDiagnostics = hardwareTestManager.engineeringDiagnostics
    val decisionTraceEntries = hardwareTestManager.decisionTraceBuffer.recentEntries
    val shadowFusionEnabled = hardwareTestManager.shadowFusionEnabled
    val contextReviewSnapshot = hardwareTestManager.contextReviewSnapshot
    val calibrationAssistantState = hardwareTestManager.calibrationAssistantState
    val recordingSessionPath = hardwareTestManager.recordingSessionPath
    val lastCalibrationMessage = hardwareTestManager.lastCalibrationMessage
    val sessionState = guidanceEngine.sessionState
    val lastExportPath = hardwareTestManager.lastExportPath

    fun refreshPermissions() {
        _permissions.value = PermissionHelper.checkStatus(appContext)
    }

    // Walking Assistance
    fun toggleWalkingAssistance() = guidanceEngine.toggleWalkingAssistance()
    fun stopWalkingAssistance() = guidanceEngine.stopWalkingAssistance()

    // Glasses & Earbuds Connectivity (Manual only)
    fun saveEsp32Ip(ipOrUrl: String) {
        viewModelScope.launch { settingsRepository.setEsp32Ip(ipOrUrl) }
    }

    fun setHardwareMode(mode: OperatingHardwareMode) {
        viewModelScope.launch { settingsRepository.setHardwareMode(mode) }
    }

    fun startGlassesScan() = viewModelScope.launch { hardwareConnectionManager.startGlassesScan() }
    fun stopGlassesScan() = viewModelScope.launch { hardwareConnectionManager.stopGlassesScan() }
    fun connectGlasses(address: String? = null) = viewModelScope.launch { hardwareConnectionManager.connectGlasses(address) }
    fun disconnectGlasses() = viewModelScope.launch { hardwareConnectionManager.disconnectGlasses() }
    fun openBluetoothSettings() = bluetoothAudioManager.openBluetoothSettings()
    fun refreshAudioDevices() = bluetoothAudioManager.refreshAudioDevices()

    // Camera Stream Control
    fun startCameraStream() = viewModelScope.launch { hardwareConnectionManager.startCameraStream() }
    fun stopCameraStream() = viewModelScope.launch { hardwareConnectionManager.stopCameraStream() }

    // Voice Command (Tap-to-speak)
    fun startVoiceListening(onDestinationSpoken: ((String) -> Unit)? = null) =
        guidanceEngine.startVoiceCommandListening(onDestinationSpoken)

    fun stopVoiceListening() = guidanceEngine.stopVoiceCommandListening()

    // Navigation (Google Maps Android Intents)
    fun refreshLocationAndNetwork() = navigationEngine.refreshConnectivityAndGps()
    fun startWalkingNavigation(destination: String) = navigationEngine.startGoogleMapsWalking(destination)
    fun openGoogleMapsApp() = navigationEngine.openGoogleMapsApp()

    // Hardware Test Screen Actions
    fun runEsp32ConnectionTest(host: String = settings.value.esp32Host) =
        viewModelScope.launch { hardwareTestManager.runEsp32ConnectionTest(host) }

    fun runCameraTest() = viewModelScope.launch { hardwareTestManager.runCameraTest() }
    fun runTofCheck(knownCm: Int? = null) { hardwareTestManager.runTofCheck(knownCm) }
    fun runImuCheck() = viewModelScope.launch { hardwareTestManager.runImuCheck() }
    fun runObjectDetectionTest() = viewModelScope.launch { hardwareTestManager.runObjectDetectionTest() }
    fun runAudioTest() { hardwareTestManager.runAudioTest() }
    fun runMicrophoneCheck() { hardwareTestManager.runMicrophoneCheck() }
    fun runAllHardwareTests() = viewModelScope.launch { hardwareTestManager.runAllTests() }
    fun refreshEngineeringDiagnostics() {
        hardwareTestManager.captureEngineeringDiagnostics()
        hardwareTestManager.recordCurrentSnapshotIfActive()
    }
    fun setShadowFusionEnabled(enabled: Boolean) = hardwareTestManager.setShadowFusionEnabled(enabled)
    fun runSyntheticContextCheck() { hardwareTestManager.runSyntheticContextCheck() }
    fun cycleCalibrationReferenceMm() { hardwareTestManager.cycleCalibrationReferenceMm() }
    fun adjustCameraTofHorizontalOffset(delta: Float) { hardwareTestManager.adjustCameraTofHorizontalOffset(delta) }
    fun verifyGravityAndUnits() { hardwareTestManager.verifyGravityAndUnits() }
    fun recordCalibrationTarget(side: String) {
        hardwareTestManager.recordCalibrationTarget(side, settings.value.calibration.zoneMapping)
    }
    fun saveVerifiedCalibration() {
        val state = hardwareTestManager.calibrationAssistantState.value
        val verified = com.smartvision.app.hardwarelab.CalibrationAssistant.buildVerifiedCalibration(
            settings.value.calibration,
            state
        ) ?: return
        viewModelScope.launch {
            settingsRepository.setCalibration(verified)
        }
    }
    fun captureImuBias() { hardwareTestManager.captureImuBias() }
    fun zeroImuReference() { hardwareTestManager.zeroImuReference() }
    fun resetImuCalibration() { hardwareTestManager.resetImuCalibration() }
    fun startOptInRecording() { hardwareTestManager.startOptInRecording() }
    fun stopOptInRecording() { hardwareTestManager.stopOptInRecording() }
    fun deleteLastRecordedSession() { hardwareTestManager.deleteLastRecordedSession() }
    fun toggleTofFlipHorizontal() {
        viewModelScope.launch {
            val cur = settings.value.calibration
            settingsRepository.setCalibration(
                cur.copy(zoneMapping = cur.zoneMapping.copy(flipHorizontal = !cur.zoneMapping.flipHorizontal))
            )
        }
    }
    fun toggleTofFlipVertical() {
        viewModelScope.launch {
            val cur = settings.value.calibration
            settingsRepository.setCalibration(
                cur.copy(zoneMapping = cur.zoneMapping.copy(flipVertical = !cur.zoneMapping.flipVertical))
            )
        }
    }
    fun rollbackCalibration() {
        hardwareTestManager.resetCalibrationAssistant()
        viewModelScope.launch {
            settingsRepository.setCalibration(com.smartvision.app.core.config.CameraToTofCalibration())
        }
    }
    fun exportDiagnosticReport(format: ReportExportFormat) =
        viewModelScope.launch { hardwareTestManager.exportReport(format) }
}
