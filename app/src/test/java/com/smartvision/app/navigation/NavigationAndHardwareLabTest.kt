package com.smartvision.app.navigation

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.smartvision.app.BuildConfig
import com.smartvision.app.connectivity.BleManager
import com.smartvision.app.core.network.LocalNetworkGuard
import com.smartvision.app.domain.models.ComponentTestResult
import com.smartvision.app.domain.models.ComponentTestStatus
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.domain.models.DiagnosticCommand
import com.smartvision.app.domain.models.GeoPoint
import com.smartvision.app.domain.models.HardwareSelfTestReport
import com.smartvision.app.domain.models.RouteStep
import com.smartvision.app.domain.models.WalkingRoute
import com.smartvision.app.guidance.VoiceIntentParser
import com.smartvision.app.domain.models.VoiceIntentType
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
    fun parsesAllRequiredVoiceCommandsDeterministically() {
        val parser = VoiceIntentParser()

        assertEquals(VoiceIntentType.START_WALKING_ASSISTANCE, parser.parse("Start walking assistance").intent)
        assertEquals(VoiceIntentType.STOP_WALKING_ASSISTANCE, parser.parse("Stop walking assistance").intent)

        val nav1 = parser.parse("Take me to College Library")
        assertEquals(VoiceIntentType.START_NAVIGATION, nav1.intent)
        assertEquals("College library", nav1.destination)

        val nav2 = parser.parse("I want to go to Main Gate")
        assertEquals(VoiceIntentType.START_NAVIGATION, nav2.intent)
        assertEquals("Main gate", nav2.destination)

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
    fun tracksRouteProgressOffRouteAndArrival() {
        val origin = GeoPoint(18.5200, 73.8500)
        val mid = GeoPoint(18.5210, 73.8500)
        val dest = GeoPoint(18.5220, 73.8500)
        val route = WalkingRoute(
            destinationName = "Library",
            destinationPoint = dest,
            polyline = listOf(origin, mid, dest),
            steps = listOf(
                RouteStep(0, "Walk north", 111.0, 90.0, mid),
                RouteStep(1, "Arrive at Library", 111.0, 90.0, dest)
            ),
            totalDistanceMeters = 222.0,
            estimatedDurationSeconds = 180.0,
            providerName = "OpenRouteService"
        )

        val onRoute = RouteProgressTracker.evaluateProgress(GeoPoint(18.5205, 73.8500), route, 0)
        assertFalse(onRoute.isOffRoute)
        assertFalse(onRoute.arrived)

        val offRoute = RouteProgressTracker.evaluateProgress(GeoPoint(18.5205, 73.8510), route, 0)
        assertTrue(offRoute.isOffRoute)

        val arrived = RouteProgressTracker.evaluateProgress(dest, route, 1)
        assertTrue(arrived.arrived)
    }

    @Test
    fun parsesOpenRouteServiceGeoJsonAndGeocode() {
        val client = OpenRouteServiceClient()
        val geoJson = """
            {
              "features": [{
                "geometry": {"coordinates": [[73.85, 18.52], [73.851, 18.521]]},
                "properties": {
                  "summary": {"distance": 150.5, "duration": 120.0},
                  "segments": [{
                    "steps": [{"instruction": "Turn left", "distance": 150.5, "duration": 120.0, "way_points": [0, 1], "type": 0}]
                  }]
                }
              }]
            }
        """.trimIndent()
        val route = client.parseDirectionsGeoJson(geoJson, "Library", GeoPoint(18.521, 73.851))
        assertEquals(2, route.polyline.size)
        assertEquals("Turn left", route.steps.first().instruction)
        assertEquals(150.5, route.totalDistanceMeters, 0.1)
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
            generatedAtIso = "2026-12-09T10:00:00Z",
            testModeLabel = "Real Hardware (Wi-Fi)",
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
    fun enforcesManualBleConnectionAndRejectsUnconfiguredRouting() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val bleManager = BleManager(ctx)

        assertEquals(ConnectionState.DISCONNECTED, bleManager.sensorData.value.connectionState)
        assertTrue(bleManager.discoveredDevices.value.isEmpty())

        // Attempting connect without selecting a discovered device address must never connect
        bleManager.connect(null)
        assertFalse(bleManager.sensorData.value.connectionState.isOperational)
        bleManager.connect("   ")
        assertFalse(bleManager.sensorData.value.connectionState.isOperational)
        bleManager.reconnect()
        assertFalse(bleManager.sensorData.value.connectionState.isOperational)

        val orsClient = OpenRouteServiceClient()
        if (BuildConfig.ORS_API_KEY.isBlank()) {
            assertFalse(orsClient.hasApiKey())
            val searchRes = orsClient.searchDestinations("College Library", null)
            assertTrue(searchRes.isFailure)
            assertTrue(searchRes.exceptionOrNull()?.message?.contains("ORS_API_KEY") == true)

            val routeRes = orsClient.buildWalkingRoute(
                GeoPoint(18.5200, 73.8500),
                GeoPoint(18.5220, 73.8500),
                "College Library"
            )
            assertTrue(routeRes.isFailure)
        }
    }
}
