package com.smartvision.app.navigation

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.smartvision.app.connectivity.WifiSensorProvider
import com.smartvision.app.core.config.PerformanceProfileMode
import com.smartvision.app.core.network.LocalNetworkGuard
import com.smartvision.app.core.performance.PerformanceProfileManager
import com.smartvision.app.data.repositories.SettingsRepositoryImpl
import com.smartvision.app.domain.models.ComponentTestResult
import com.smartvision.app.domain.models.ComponentTestStatus
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.domain.models.GeoPoint
import com.smartvision.app.domain.models.HardwareSelfTestReport
import com.smartvision.app.domain.models.VoiceIntentType
import com.smartvision.app.guidance.VoiceIntentParser
import com.smartvision.app.hardwarelab.DiagnosticReportExporter
import com.smartvision.app.hardwarelab.ReportExportFormat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class NavigationAndHardwareLabTest {

    @Test
    fun parsesAllEssentialVoiceCommandsDeterministically() {
        val parser = VoiceIntentParser()

        assertEquals(VoiceIntentType.START_ASSISTANCE, parser.parse("Start assistance").intent)
        assertEquals(VoiceIntentType.STOP_ASSISTANCE, parser.parse("Stop assistance").intent)

        val nav1 = parser.parse("Navigate to College Library")
        assertEquals(VoiceIntentType.NAVIGATE_TO, nav1.intent)
        assertEquals("College library", nav1.destination)

        val nav2 = parser.parse("Open Google Maps to Central Station")
        assertEquals(VoiceIntentType.NAVIGATE_TO, nav2.intent)
        assertEquals("Central station", nav2.destination)

        assertEquals(VoiceIntentType.CONNECT_GLASSES, parser.parse("Connect glasses").intent)
        assertEquals(VoiceIntentType.DISCONNECT_GLASSES, parser.parse("Disconnect glasses").intent)
        assertEquals(VoiceIntentType.CONNECT_EARBUDS, parser.parse("Connect earbuds").intent)
        assertEquals(VoiceIntentType.DISCONNECT_EARBUDS, parser.parse("Disconnect earbuds").intent)
        assertEquals(VoiceIntentType.VOLUME_UP, parser.parse("Volume up").intent)
        assertEquals(VoiceIntentType.VOLUME_DOWN, parser.parse("Volume down").intent)
        assertEquals(VoiceIntentType.REPEAT_LAST_ALERT, parser.parse("Repeat last alert").intent)
        assertEquals(VoiceIntentType.CONNECTION_STATUS, parser.parse("Connection status").intent)
        assertEquals(VoiceIntentType.CANCEL, parser.parse("Cancel").intent)
    }

    @Test
    fun googleMapsLauncherBuildsOfficialWalkingNavigationUri() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val launcher = GoogleMapsNavigationLauncher(ctx)

        val uri = launcher.buildOfficialWalkingUri("College Library", null).toString()
        assertTrue(uri.startsWith("google.navigation:q="))
        assertTrue(uri.contains("mode=w"))

        val coordUri = launcher.buildOfficialWalkingUri(null, GeoPoint(18.5204, 73.8567)).toString()
        assertTrue(coordUri.contains("18.5204"))
        assertTrue(coordUri.contains("mode=w"))

        val blankRes = launcher.launchWalkingNavigation("  ", null)
        assertFalse(blankRes.launched)
    }

    @Test
    fun adaptivePerformanceUses320pBaselineAndRespondsToThermalApi() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val mgr = PerformanceProfileManager(ctx, SettingsRepositoryImpl(ctx))

        // Mid-range 4GB 4-core phone -> 320p LITE CPU baseline
        val baseline4Gb = mgr.resolveForInputs(
            requested = PerformanceProfileMode.AUTO,
            preferGpu = false,
            thermalStatus = 0,
            totalRamMb = 4_096L,
            availableRamMb = 2_000L,
            batteryPercent = 80,
            isCharging = false,
            cpuCores = 4
        )
        assertEquals(PerformanceProfileMode.LITE, baseline4Gb.effectiveTier)
        assertEquals(320, baseline4Gb.targetInputSize)
        assertFalse(baseline4Gb.allowGpuDelegate)

        // Flagship >=8GB 8-core -> scales up cleanly
        val perfHigh = mgr.resolveForInputs(
            requested = PerformanceProfileMode.AUTO,
            preferGpu = true,
            thermalStatus = 0,
            totalRamMb = 8_192L,
            availableRamMb = 4_000L,
            batteryPercent = 80,
            isCharging = false,
            cpuCores = 8
        )
        assertEquals(PerformanceProfileMode.PERFORMANCE, perfHigh.effectiveTier)
        assertEquals(640, perfHigh.targetInputSize)
        assertTrue(perfHigh.allowGpuDelegate)

        // Severe thermal throttling forces LITE 320p CPU fallback
        val perfThermal = mgr.resolveForInputs(
            requested = PerformanceProfileMode.PERFORMANCE,
            preferGpu = true,
            thermalStatus = PerformanceProfileManager.THERMAL_SEVERE,
            totalRamMb = 8_192L,
            availableRamMb = 4_000L,
            batteryPercent = 80,
            isCharging = false,
            cpuCores = 8
        )
        assertEquals(PerformanceProfileMode.LITE, perfThermal.effectiveTier)
        assertEquals(320, perfThermal.targetInputSize)
        assertFalse(perfThermal.allowGpuDelegate)
        assertTrue(perfThermal.targetInferenceIntervalMs >= 500L)
    }

    @Test
    fun enforcesLocalCleartextOnlyGuard() {
        assertTrue(LocalNetworkGuard.isAllowedCleartextHost("192.168.55.21"))
        assertTrue(LocalNetworkGuard.isAllowedCleartextHost("10.0.0.5"))
        assertFalse(LocalNetworkGuard.isAllowedCleartextHost("api.openrouteservice.org"))
    }

    @Test
    fun exportsDiagnosticReportsWithoutSensitiveLocationByDefault() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val exporter = DiagnosticReportExporter(ctx)
        val diag = com.smartvision.app.hardwarelab.EngineeringDiagnosticsSnapshot(
            capturedAtElapsedMs = 5_000L,
            selectedNetworkInfo = "TRANSPORT_WIFI(handle=123)",
            sensorHttpLatencyMs = 42L,
            sensorFreshnessMs = 110L,
            consecutiveSensorErrors = 0,
            totalWifiRecoveries = 1,
            identicalSensorPayloadCount = 4,
            cameraFrameAgeMs = 85L,
            cameraDecodeLatencyMs = 18L,
            cameraRetryCount = 0,
            inferenceLatencyMs = 92L,
            aiFps = 6.5f,
            activeResolution = 320,
            accelerationBackend = "LiteRT CPU (4 threads)",
            modelInputDataType = "FLOAT32",
            modelOutputDataType = "FLOAT32",
            hazardRiskLevel = "WARNING",
            hazardDirection = "CENTRE",
            hazardObjectLabel = "person",
            hazardDistanceMm = 900,
            hazardDistanceReliable = true,
            hazardSpokenMessage = "Caution. Person 0.9 metres directly ahead.",
            lastHazardToTtsDispatchMs = 14L,
            rawTofDistancesMm = IntArray(64) { if (it == 27) 900 else 2100 },
            rawTofValidity = IntArray(64) { 5 },
            rawTofReceivedElapsedMs = 4_890L
        )
        val report = HardwareSelfTestReport(
            generatedAtIso = "2026-12-13T10:00:00Z",
            testModeLabel = "ESP32 Wi-Fi (192.168.55.21)",
            results = listOf(
                ComponentTestResult("VL53L5CX ToF", ComponentTestStatus.WORKING, details = "Nearest=900 mm")
            ),
            packetRateHz = 10.0f,
            cameraFps = 8.0f,
            cameraResolution = "320x240",
            knownLimitations = listOf("Physical hardware bench check pending"),
            engineeringDiagnostics = diag
        )
        val txt = exporter.formatReport(report, ReportExportFormat.TXT)
        val csv = exporter.formatReport(report, ReportExportFormat.CSV)
        val json = exporter.formatReport(report, ReportExportFormat.JSON)

        assertTrue(txt.contains("ENGINEERING DIAGNOSTICS"))
        assertTrue(txt.contains("UNKNOWN (Android elapsedRealtime receive/SOI time only)"))
        assertTrue(txt.contains("TRANSPORT_WIFI(handle=123)"))
        assertTrue(txt.contains("Hazard-to-TTS Dispatch Latency: 14 ms"))
        assertTrue(txt.contains("Raw ToF Distances (mm):"))
        assertTrue(txt.contains("Raw ToF Validity Flags:"))
        assertTrue(csv.contains("Engineering Diagnostics"))
        assertTrue(csv.contains("rawTof=["))
        assertTrue(json.contains("\"engineering_diagnostics\""))
        assertTrue(json.contains("\"sensor_http_latency_ms\": 42"))
        assertTrue(json.contains("\"camera_decode_latency_ms\": 18"))
        assertTrue(json.contains("\"hazard_to_tts_dispatch_ms\": 14"))
        assertTrue(json.contains("\"raw_tof_distances_mm\""))
        assertTrue(json.contains("\"raw_tof_validity\""))
        assertFalse(json.contains("latitude"))
    }

    @Test
    fun guidanceEngineStopFromServiceIsIdempotentAndClearsState() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsRepositoryImpl(ctx)
        val wifiCam = com.smartvision.app.connectivity.WifiCameraManager(ctx)
        val wifiSensor = WifiSensorProvider(ctx)
        val phoneCam = com.smartvision.app.connectivity.PhoneCameraProvider(ctx)
        val unavailable = com.smartvision.app.connectivity.UnavailableSensorProvider()
        val connMgr = com.smartvision.app.connectivity.HardwareConnectionManager(
            wifiCam, wifiSensor, phoneCam, unavailable, settings
        )
        val perfMgr = PerformanceProfileManager(ctx, settings)
        val detector = com.smartvision.app.ai.ObjectDetector(ctx)
        val modelMgr = com.smartvision.app.ai.ModelManager(ctx, detector, perfMgr)
        val analyzer = com.smartvision.app.ai.ObstacleAnalyzer()
        val traceBuf = com.smartvision.app.hardwarelab.DecisionTraceBuffer()
        val fusion = com.smartvision.app.ai.SensorFusionEngine(connMgr, modelMgr, analyzer, settings, perfMgr, traceBuf)
        val btAudio = com.smartvision.app.audio.BluetoothAudioManager(ctx)
        val tts = com.smartvision.app.audio.TextToSpeechManager(ctx, btAudio)
        val speech = com.smartvision.app.audio.SpeechRecognitionManager(ctx, btAudio, tts)
        val priorityMgr = com.smartvision.app.audio.AudioPriorityManager(tts)
        val alertMgr = com.smartvision.app.guidance.AlertManager(priorityMgr)
        val locMgr = LocationManager(ctx)
        val launcher = GoogleMapsNavigationLauncher(ctx)
        val navEngine = NavigationEngine(ctx, locMgr, launcher, alertMgr)
        val engine = com.smartvision.app.guidance.GuidanceEngine(
            ctx, connMgr, fusion, navEngine,
            com.smartvision.app.guidance.VoiceIntentParser(),
            alertMgr, priorityMgr, btAudio, tts, speech, settings, traceBuf
        )

        // Calling stopWalkingAssistance(fromService = true) when idle must be safe & leave inactive
        engine.stopWalkingAssistance(fromService = true)
        assertFalse(engine.isWalkingAssistanceActive.value)
        org.junit.Assert.assertNull(engine.latestHazard.value)

        // Starting in PHONE_CAMERA_ONLY without permission or glasses fails honestly and stays inactive
        engine.startWalkingAssistance()
        assertFalse(engine.isWalkingAssistanceActive.value)
        tts.shutdown()
    }

    @Test
    fun wifiProviderStartsDisconnectedWithoutFakeDevices() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val wifiProvider = WifiSensorProvider(ctx)

        assertEquals(ConnectionState.DISCONNECTED, wifiProvider.sensorData.value.connectionState)
        assertTrue(wifiProvider.discoveredDevices.value.isEmpty())
    }
}
