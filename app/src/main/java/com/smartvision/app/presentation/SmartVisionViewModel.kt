package com.smartvision.app.presentation

import android.content.Context
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.smartvision.app.ai.ModelManager
import com.smartvision.app.ai.SensorFusionEngine
import com.smartvision.app.audio.BluetoothAudioManager
import com.smartvision.app.audio.SherpaVoiceEngine
import com.smartvision.app.audio.SpeechRecognitionManager
import com.smartvision.app.audio.TextToSpeechManager
import com.smartvision.app.connectivity.HardwareConnectionManager
import com.smartvision.app.core.config.AppSettings
import com.smartvision.app.core.config.AppThemeMode
import com.smartvision.app.core.config.CameraToTofCalibration
import com.smartvision.app.core.config.DistanceThresholdsCm
import com.smartvision.app.core.config.OperatingHardwareMode
import com.smartvision.app.core.config.PerformanceProfileMode
import com.smartvision.app.core.config.WarningVerbosity
import com.smartvision.app.core.config.WifiTopologyMode
import com.smartvision.app.core.performance.PerformanceProfileManager
import com.smartvision.app.core.permissions.PermissionHelper
import com.smartvision.app.core.permissions.PermissionStatus
import com.smartvision.app.domain.models.LogSeverity
import com.smartvision.app.domain.models.PlotSignal
import com.smartvision.app.domain.repositories.SettingsRepository
import com.smartvision.app.guidance.ConversationContextManager
import com.smartvision.app.guidance.GuidanceEngine
import com.smartvision.app.hardwarelab.HardwareTestManager
import com.smartvision.app.hardwarelab.ReportExportFormat
import com.smartvision.app.navigation.NavigationEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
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
    val sherpaVoiceEngine: SherpaVoiceEngine,
    val conversationContextManager: ConversationContextManager,
    val hardwareTestManager: HardwareTestManager,
    val performanceProfileManager: PerformanceProfileManager
) : ViewModel() {

    val settings: StateFlow<AppSettings> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    val performanceSnapshot = performanceProfileManager.snapshot
    val wakeWordState = sherpaVoiceEngine.wakeState
    val conversationContextState = conversationContextManager.state

    private val _permissions = MutableStateFlow(PermissionHelper.checkStatus(appContext))
    val permissions: StateFlow<PermissionStatus> = _permissions.asStateFlow()

    val sensorData = hardwareConnectionManager.sensorData
    val discoveredDevices = hardwareConnectionManager.discoveredDevices
    val isScanning = hardwareConnectionManager.isScanning
    val latestCameraFrame = hardwareConnectionManager.latestCameraFrame
    val cameraMetrics = hardwareConnectionManager.cameraMetrics

    val fusionSnapshot = sensorFusionEngine.snapshot
    val isAssistanceActive = guidanceEngine.isWalkingAssistanceActive
    val latestHazard = guidanceEngine.latestHazard
    val lastInterpretedIntent = guidanceEngine.lastInterpretedIntent
    val lastSpokenResponse = guidanceEngine.lastSpokenResponse

    val detectorDiagnostics = modelManager.diagnostics

    val navigationState = navigationEngine.state
    val pendingConfirmation = navigationEngine.pendingConfirmation
    val recentDestinations = navigationEngine.recentDestinations
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val audioStatus = bluetoothAudioManager.status
    val ttsReady = textToSpeechManager.isReady
    val speechState = speechRecognitionManager.state
    val speechTranscript = speechRecognitionManager.transcript
    val speechError = speechRecognitionManager.errorMessage

    val serialLogs = hardwareTestManager.serialMonitorManager.logs
    val serialPaused = hardwareTestManager.serialMonitorManager.isPaused
    val serialAutoScroll = hardwareTestManager.serialMonitorManager.autoScroll
    val serialSearchQuery = hardwareTestManager.serialMonitorManager.searchQuery
    val serialSelectedSeverities = hardwareTestManager.serialMonitorManager.selectedSeverities

    val plotSamples = hardwareTestManager.serialPlotterManager.samples
    val plotSelectedSignals = hardwareTestManager.serialPlotterManager.selectedSignals
    val plotPaused = hardwareTestManager.serialPlotterManager.isPaused
    val plotWindowSeconds = hardwareTestManager.serialPlotterManager.windowSeconds

    val lastCommandResponse = hardwareTestManager.diagnosticCommandManager.lastResponse
    val selfTestRunning = hardwareTestManager.selfTestRunner.isRunning
    val selfTestReport = hardwareTestManager.selfTestRunner.latestReport
    val lastSingleTestResult = hardwareTestManager.lastSingleTestResult
    val lastExportPath = hardwareTestManager.lastExportPath

    fun refreshPermissions() {
        _permissions.value = PermissionHelper.checkStatus(appContext)
        guidanceEngine.syncWakeWordLoop()
    }

    fun bindPhoneCameraLifecycle(owner: LifecycleOwner) {
        hardwareConnectionManager.phoneCameraProvider.bindLifecycle(owner)
    }

    fun completeOnboarding() {
        viewModelScope.launch {
            settingsRepository.setOnboardingCompleted(true)
        }
    }

    fun toggleWalkingAssistance() {
        guidanceEngine.toggleWalkingAssistance()
    }

    fun startGlassesScan() = viewModelScope.launch { hardwareConnectionManager.startGlassesScan() }
    fun stopGlassesScan() = viewModelScope.launch { hardwareConnectionManager.stopGlassesScan() }
    fun connectGlasses(address: String? = null) = viewModelScope.launch { hardwareConnectionManager.connectGlasses(address) }
    fun disconnectGlasses() = viewModelScope.launch { hardwareConnectionManager.disconnectGlasses() }
    fun reconnectGlasses() = viewModelScope.launch { hardwareConnectionManager.reconnectGlasses() }

    fun startCameraStream() = viewModelScope.launch { hardwareConnectionManager.startCameraStream() }
    fun stopCameraStream() = viewModelScope.launch { hardwareConnectionManager.stopCameraStream() }
    fun captureTestFrame() = viewModelScope.launch { hardwareConnectionManager.captureTestFrame() }
    fun zeroImuReference() = hardwareConnectionManager.zeroImuReference()
    fun calibrateImuStationary(): Boolean = hardwareConnectionManager.calibrateImuStationary()

    fun refreshAudioDevices() = bluetoothAudioManager.refreshAudioDevices()
    fun speakAudioTest() {
        hardwareTestManager.audioTester.speakTestTone()
    }

    fun startVoiceListening() = guidanceEngine.startVoiceCommandListening()
    fun stopVoiceListening() = guidanceEngine.stopVoiceCommandListening()
    fun submitVoiceTextCommand(text: String) {
        viewModelScope.launch { guidanceEngine.processVoiceTranscript(text) }
    }

    fun prepareDestination(query: String) {
        navigationEngine.prepareDestination(query)
    }

    fun confirmAndLaunchGoogleMaps() {
        viewModelScope.launch { navigationEngine.startGoogleMapsWalking() }
    }

    fun launchGoogleMapsDirect(query: String) {
        viewModelScope.launch { navigationEngine.startGoogleMapsWalking(query = query) }
    }

    fun cancelConfirmation() = navigationEngine.cancelPendingConfirmation()
    fun stopNavigation() = navigationEngine.stopNavigation()
    fun repeatNavigationInstruction() = navigationEngine.repeatInstruction()
    fun refreshLocation() = navigationEngine.startLocationTracking()

    // Settings updates
    fun setHardwareMode(mode: OperatingHardwareMode) = viewModelScope.launch { settingsRepository.setHardwareMode(mode) }
    fun setEsp32Url(url: String) = viewModelScope.launch { settingsRepository.setEsp32CameraUrl(url) }
    fun setWifiTopology(topology: WifiTopologyMode) = viewModelScope.launch { settingsRepository.setWifiTopology(topology) }
    fun setLanguageCode(code: String) = viewModelScope.launch { settingsRepository.setLanguageCode(code) }
    fun setTtsRate(rate: Float) = viewModelScope.launch { settingsRepository.setTtsSpeechRate(rate) }
    fun setTtsPitch(pitch: Float) = viewModelScope.launch { settingsRepository.setTtsSpeechPitch(pitch) }
    fun setWarningVerbosity(verbosity: WarningVerbosity) = viewModelScope.launch { settingsRepository.setWarningVerbosity(verbosity) }
    fun setHapticFeedback(enabled: Boolean) = viewModelScope.launch { settingsRepository.setHapticFeedback(enabled) }
    fun setHandsFreeWakeWord(enabled: Boolean) = viewModelScope.launch { settingsRepository.setHandsFreeWakeWord(enabled) }
    fun setPerformanceProfile(profile: PerformanceProfileMode) = viewModelScope.launch { settingsRepository.setPerformanceProfile(profile) }
    fun setPreferGpuAcceleration(enabled: Boolean) = viewModelScope.launch { settingsRepository.setPreferGpuAcceleration(enabled) }
    fun setCalibration(calibration: CameraToTofCalibration) = viewModelScope.launch { settingsRepository.setCalibration(calibration) }
    fun setDetectionConfidence(conf: Float) = viewModelScope.launch { settingsRepository.setDetectionConfidence(conf) }
    fun setDistanceThresholds(thresholds: DistanceThresholdsCm) = viewModelScope.launch { settingsRepository.setDistanceThresholds(thresholds) }
    fun setAlertCooldown(ms: Long) = viewModelScope.launch { settingsRepository.setAlertCooldownMs(ms) }
    fun setThemeMode(mode: AppThemeMode) = viewModelScope.launch { settingsRepository.setThemeMode(mode) }
    fun setHighContrast(enabled: Boolean) = viewModelScope.launch { settingsRepository.setHighContrast(enabled) }
    fun setLargeTypography(enabled: Boolean) = viewModelScope.launch { settingsRepository.setLargeTypography(enabled) }
    fun setDeveloperMode(enabled: Boolean) = viewModelScope.launch { settingsRepository.setDeveloperMode(enabled) }

    // Hardware Testing Lab actions
    fun sendDiagnosticCommand(raw: String) {
        viewModelScope.launch { hardwareTestManager.diagnosticCommandManager.executeRawInput(raw) }
    }

    fun toggleSerialPaused() = hardwareTestManager.serialMonitorManager.togglePaused()
    fun setSerialAutoScroll(enabled: Boolean) = hardwareTestManager.serialMonitorManager.setAutoScroll(enabled)
    fun setSerialSearchQuery(query: String) = hardwareTestManager.serialMonitorManager.setSearchQuery(query)
    fun toggleSerialSeverity(sev: LogSeverity) = hardwareTestManager.serialMonitorManager.toggleSeverity(sev)
    fun clearSerialLogs() = hardwareTestManager.serialMonitorManager.clearLogs()

    fun togglePlotSignal(sig: PlotSignal) = hardwareTestManager.serialPlotterManager.toggleSignal(sig)
    fun selectPlotPreset(signals: Set<PlotSignal>) = hardwareTestManager.serialPlotterManager.selectSignalPreset(signals)
    fun togglePlotPaused() = hardwareTestManager.serialPlotterManager.togglePaused()
    fun setPlotWindowSeconds(sec: Int) = hardwareTestManager.serialPlotterManager.setWindowSeconds(sec)
    fun clearPlot() = hardwareTestManager.serialPlotterManager.clear()

    fun runSingleComponentTest(category: String, knownDistanceCm: Int? = null) {
        viewModelScope.launch {
            hardwareTestManager.runSingleTest(
                category = category,
                knownDistanceCm = knownDistanceCm,
                streamUrl = settings.value.esp32CameraUrl
            )
        }
    }

    fun runAllHardwareTests() {
        viewModelScope.launch { hardwareTestManager.runAllTests() }
    }

    fun exportDiagnosticReport(format: ReportExportFormat) {
        viewModelScope.launch { hardwareTestManager.exportReport(format) }
    }

    fun exportPlotCsv() {
        viewModelScope.launch { hardwareTestManager.exportPlotCsv() }
    }

    fun exportSerialLogsTxt() {
        viewModelScope.launch { hardwareTestManager.exportSerialLogsTxt() }
    }
}
