package com.smartvision.app.navigation

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.smartvision.app.core.config.PerformanceProfileMode
import com.smartvision.app.core.network.LocalNetworkGuard
import com.smartvision.app.core.performance.PerformanceProfileManager
import com.smartvision.app.connectivity.WifiSensorProvider
import com.smartvision.app.data.repositories.SettingsRepositoryImpl
import com.smartvision.app.domain.models.ComponentTestResult
import com.smartvision.app.domain.models.ComponentTestStatus
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.domain.models.DiagnosticCommand
import com.smartvision.app.domain.models.GeoPoint
import com.smartvision.app.domain.models.HardwareSelfTestReport
import com.smartvision.app.domain.models.VoiceIntentType
import com.smartvision.app.guidance.ActionPreconditionContext
import com.smartvision.app.guidance.ConversationContextManager
import com.smartvision.app.guidance.ValidatedActionRegistry
import com.smartvision.app.guidance.VoiceIntentParser
import com.smartvision.app.hardwarelab.DiagnosticReportExporter
import com.smartvision.app.hardwarelab.ReportExportFormat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class NavigationAndHardwareLabTest {

    @Test
    fun hybridNlpParsesExactAndFuzzyVoiceCommandsDeterministically() {
        val parser = VoiceIntentParser()

        assertEquals(VoiceIntentType.START_WALKING_ASSISTANCE, parser.parse("Start walking assistance").intent)
        assertEquals(VoiceIntentType.STOP_WALKING_ASSISTANCE, parser.parse("Stop walking assistance").intent)

        val nav1 = parser.parse("Hey Smart Glasses, take me to College Library")
        assertEquals(VoiceIntentType.START_NAVIGATION, nav1.intent)
        assertEquals("College library", nav1.destination)

        val gmaps = parser.parse("Open Google Maps to Central Station")
        assertEquals(VoiceIntentType.OPEN_GOOGLE_MAPS, gmaps.intent)
        assertEquals("Central station", gmaps.destination)

        val prof = parser.parse("Switch to Lite mode")
        assertEquals(VoiceIntentType.SET_PROFILE, prof.intent)
        assertEquals("LITE", prof.slots["profile"])

        // Fuzzy Hybrid NLP recovery on slightly noisy transcript
        val fuzzy = parser.parse("open googl maps")
        assertEquals(VoiceIntentType.OPEN_GOOGLE_MAPS, fuzzy.intent)
        assertEquals("hybrid_fuzzy", fuzzy.parserSource)

        assertEquals(VoiceIntentType.WHERE_AM_I, parser.parse("Where am I?").intent)
        assertEquals(VoiceIntentType.REPEAT_INSTRUCTION, parser.parse("Repeat instruction").intent)
        assertEquals(VoiceIntentType.HOW_FAR_DESTINATION, parser.parse("How far is my destination?").intent)
        assertEquals(VoiceIntentType.WHAT_IS_AHEAD, parser.parse("What is ahead?").intent)
        assertEquals(VoiceIntentType.STOP_NAVIGATION, parser.parse("Stop navigation").intent)
        assertEquals(VoiceIntentType.CANCEL, parser.parse("Cancel").intent)
        assertEquals(VoiceIntentType.CONFIRM_YES, parser.parse("Yes").intent)
        assertEquals(VoiceIntentType.CONFIRM_NO, parser.parse("No").intent)
        assertEquals(VoiceIntentType.CONNECT_GLASSES, parser.parse("Connect glasses").intent)
        assertEquals(VoiceIntentType.CHECK_DEVICE_STATUS, parser.parse("Check device status").intent)
        assertEquals(VoiceIntentType.CHECK_BATTERY, parser.parse("Check battery").intent)
    }

    @Test
    fun conversationContextAndActionRegistryValidatePreconditions() {
        val ctxMgr = ConversationContextManager()
        val parser = VoiceIntentParser()
        val registry = ValidatedActionRegistry()

        ctxMgr.recordDestinationFocus("Main Gate", awaitingConfirmation = true, nowElapsedMs = 1_000L)
        val bareMaps = parser.parse("Open Google Maps")
        val resolved = ctxMgr.resolveWithContext(bareMaps, nowElapsedMs = 5_000L)
        assertEquals("Main Gate", resolved.destination)

        // Precondition check: deny START_WALKING_ASSISTANCE when Wi-Fi glasses disconnected
        val blocked = registry.validate(
            parser.parse("Start walking assistance"),
            ActionPreconditionContext(
                locationPermissionGranted = true,
                hasGlassesOrPhoneCameraReady = false,
                hasPendingDestinationConfirmation = false
            )
        )
        assertFalse(blocked?.accepted ?: true)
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
    fun adaptivePerformanceProfilesRespondToRamAndThermalApi() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val mgr = PerformanceProfileManager(ctx, SettingsRepositoryImpl(ctx))

        // 4GB phone + nominal thermal -> LITE/BALANCED; >=8GB 8-core -> PERFORMANCE 640p GPU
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

        // Thermal severe forces LITE 320p + throttled interval + CPU fallback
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
    fun enforcesLocalCleartextOnlyAndDiagnosticAllowlist() {
        assertTrue(LocalNetworkGuard.isAllowedCleartextHost("192.168.4.1"))
        assertTrue(LocalNetworkGuard.isAllowedCleartextHost("10.0.0.5"))
        assertFalse(LocalNetworkGuard.isAllowedCleartextHost("api.openrouteservice.org"))

        assertEquals(DiagnosticCommand.PING, DiagnosticCommand.fromInput(" ping "))
        assertNull(DiagnosticCommand.fromInput("FLASH_FIRMWARE"))
        assertNull(DiagnosticCommand.fromInput("rm -rf /"))
    }

    @Test
    fun exportsDiagnosticReportsWithoutSensitiveLocationByDefault() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val exporter = DiagnosticReportExporter(ctx)
        val report = HardwareSelfTestReport(
            generatedAtIso = "2026-12-11T10:00:00Z",
            testModeLabel = "SmartVision Glasses (Wi-Fi :81/:82)",
            firmwareVersion = "1.0.0",
            results = listOf(
                ComponentTestResult("VL53L5CX ToF", ComponentTestStatus.PASS, details = "Valid=64/64")
            ),
            packetRateHz = 10.0f,
            packetLossPercent = 0.0f,
            cameraFps = 8.0f,
            cameraResolution = "320x240",
            knownLimitations = listOf("Bench verification")
        )
        val txt = exporter.formatReport(report, ReportExportFormat.TXT)
        val csv = exporter.formatReport(report, ReportExportFormat.CSV)
        val json = exporter.formatReport(report, ReportExportFormat.JSON)

        assertTrue(txt.contains("VL53L5CX ToF: Passed"))
        assertTrue(csv.contains("VL53L5CX ToF"))
        assertTrue(json.contains("\"firmware_version\": \"1.0.0\""))
        assertFalse(json.contains("latitude"))
    }

    @Test
    fun wifiProviderStartsDisconnectedWithoutFakeDevices() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val wifiProvider = WifiSensorProvider(ctx)

        assertEquals(ConnectionState.DISCONNECTED, wifiProvider.sensorData.value.connectionState)
        assertTrue(wifiProvider.discoveredDevices.value.isEmpty())
    }
}
