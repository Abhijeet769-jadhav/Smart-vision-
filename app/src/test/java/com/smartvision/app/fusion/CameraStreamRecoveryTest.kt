package com.smartvision.app.fusion

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.smartvision.app.connectivity.WifiCameraManager
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.fusion.WalkingFusion
import com.smartvision.fusion.WalkingFusion.Config as WfConfig
import com.smartvision.fusion.WalkingFusion.Imu
import com.smartvision.fusion.WalkingFusion.Policy
import com.smartvision.fusion.WalkingFusion.Risk
import com.smartvision.fusion.WalkingFusion.Scan
import com.smartvision.fusion.WalkingFusion.Side
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class CameraStreamRecoveryTest {

    private fun fakeJpeg(size: Int, embedStraySoi: Boolean = false): ByteArray {
        val bytes = ByteArray(size) { 0x42 }
        bytes[0] = 0xFF.toByte()
        bytes[1] = 0xD8.toByte()
        if (embedStraySoi && size > 60) {
            // Simulate noisy low-light payload containing stray 0xFF 0xD8 marker bytes
            bytes[40] = 0xFF.toByte()
            bytes[41] = 0xD8.toByte()
        }
        bytes[size - 2] = 0xFF.toByte()
        bytes[size - 1] = 0xD9.toByte()
        return bytes
    }

    private fun multipartChunk(jpeg: ByteArray, includeContentLength: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        val header = buildString {
            append("--frame\r\n")
            append("Content-Type: image/jpeg\r\n")
            if (includeContentLength) append("Content-Length: ${jpeg.size}\r\n")
            append("\r\n")
        }
        out.write(header.toByteArray(Charsets.US_ASCII))
        out.write(jpeg)
        out.write("\r\n".toByteArray(Charsets.US_ASCII))
        return out.toByteArray()
    }

    @Test
    fun parseMjpegStream_prefersContentLengthAndHandlesStrayNoiseMarkers() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val mgr = WifiCameraManager(ctx)
        val j1 = fakeJpeg(400, embedStraySoi = true)
        val j2 = fakeJpeg(512, embedStraySoi = true)
        val payload = ByteArrayOutputStream().apply {
            write(multipartChunk(j1, includeContentLength = true))
            write(multipartChunk(j2, includeContentLength = true))
        }.toByteArray()

        val received = mutableListOf<Int>()
        val count = mgr.parseMjpegStream(
            input = ByteArrayInputStream(payload),
            maxFrames = 5,
            shouldContinue = { true },
            frameHandler = { bytes, _ ->
                received.add(bytes.size)
                true
            }
        )
        assertEquals(2, count)
        assertEquals(listOf(400, 512), received)
    }

    @Test
    fun parseMjpegStream_fallsBackToMarkerScanWithoutContentLength() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val mgr = WifiCameraManager(ctx)
        val j1 = fakeJpeg(320)
        val j2 = fakeJpeg(360)
        val payload = ByteArrayOutputStream().apply {
            write(multipartChunk(j1, includeContentLength = false))
            write(multipartChunk(j2, includeContentLength = false))
        }.toByteArray()

        val received = mutableListOf<Int>()
        val count = mgr.parseMjpegStream(
            input = ByteArrayInputStream(payload),
            maxFrames = 5,
            shouldContinue = { true },
            frameHandler = { bytes, _ ->
                received.add(bytes.size)
                true
            }
        )
        assertEquals(2, count)
        assertEquals(listOf(320, 360), received)
    }

    @Test
    fun parseMjpegStream_parsesRealUploadedRoomJpegBytesAndDropsCorruptFrame() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val mgr = WifiCameraManager(ctx)
        val sampleFile = File(
            "C:\\Users\\chava\\.gemini\\antigravity\\brain\\79f4ab35-36ca-473c-9b6c-b6e9145dd379\\scratch\\test_images_dec21\\WhatsApp Image 2026-12-21 at 12.12.25 PM.jpeg"
        )
        if (!sampleFile.exists()) return // Skip gracefully if scratch file absent on another machine
        val realJpeg = sampleFile.readBytes()
        val corrupt = ByteArray(300) { 0x11 } // Missing JPEG SOI/EOI
        val payload = ByteArrayOutputStream().apply {
            write(multipartChunk(corrupt, includeContentLength = true))
            write(multipartChunk(realJpeg, includeContentLength = true))
        }.toByteArray()

        val sizes = mutableListOf<Int>()
        val count = mgr.parseMjpegStream(
            input = ByteArrayInputStream(payload),
            maxFrames = 5,
            shouldContinue = { true },
            frameHandler = { bytes, _ ->
                sizes.add(bytes.size)
                true
            }
        )
        assertEquals(1, count)
        assertEquals(realJpeg.size, sizes.single())
        assertTrue("Corrupt frame must increment droppedFrames", mgr.metrics.value.droppedFrames >= 1)
    }

    @Test
    fun reconnectBackoff_neverReturnsZeroAndStaysBounded() {
        assertEquals(350L, WifiCameraManager.computeReconnectBackoffMs(1, hadFrames = true))
        assertEquals(500L, WifiCameraManager.computeReconnectBackoffMs(1, hadFrames = false))
        assertEquals(2_500L, WifiCameraManager.computeReconnectBackoffMs(20, hadFrames = false))
    }

    @Test
    fun wifiCameraManager_keepsRetryingPast6DropsAndRecoversOnLocalServer() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val mgr = WifiCameraManager(ctx)
        val server = ServerSocket(0)
        val port = server.localPort
        val attempts = AtomicInteger(0)
        val running = java.util.concurrent.atomic.AtomicBoolean(true)

        val acceptThread = thread(isDaemon = true) {
            while (running.get()) {
                try {
                    val sock = server.accept()
                    val n = attempts.incrementAndGet()
                    thread(isDaemon = true) {
                        sock.use { s ->
                            val ins = s.getInputStream()
                            val buf = ByteArray(1024)
                            ins.read(buf) // Consume GET /stream request
                            val os = s.getOutputStream()
                            if (n <= 7) {
                                // Simulate ESP32 dropping socket 7 times in a row (past old retryCount>=6 limit!)
                                os.write("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\n\r\n".toByteArray())
                                os.flush()
                            } else {
                                os.write("HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace;boundary=frame\r\n\r\n".toByteArray())
                                os.write(multipartChunk(fakeJpeg(400), includeContentLength = true))
                                os.flush()
                            }
                        }
                    }
                } catch (_: Exception) {
                    break
                }
            }
        }

        try {
            mgr.startStream("http://127.0.0.1:$port/stream")
            val deadline = System.currentTimeMillis() + 18_000L
            while (attempts.get() < 8 && System.currentTimeMillis() < deadline) {
                Thread.sleep(100L)
            }
            assertTrue(
                "Camera MUST keep retrying past the old 6-attempt limit (got ${attempts.get()} attempts)",
                attempts.get() >= 8
            )
            assertTrue(mgr.metrics.value.connectionState != ConnectionState.DISCONNECTED)
        } finally {
            mgr.stopStream()
            running.set(false)
            runCatching { server.close() }
            acceptThread.join(500)
        }
    }

    @Test
    fun walkingFusion_matchesDec21RoomPhotoDirectionAndWording() {
        val cfg = WfConfig(2_000L, 500L, 400L, 150L, 2, 100, 500, 1_000, 4_000, 1.5, 90.0)
        fun policy(calibrated: Boolean) = object : Policy {
            private val grid = IntArray(WalkingFusion.ZONES)
            override fun validLegacy(zone: Int, mm: Int): Boolean = mm in 100..4_000
            override fun update(filteredInputMm: IntArray, earliestReadMs: Long) {
                System.arraycopy(filteredInputMm, 0, grid, 0, WalkingFusion.ZONES)
            }
            override fun risk(zone: Int): Risk = when {
                grid[zone] !in 100..4_000 -> Risk.NONE
                grid[zone] < 500 -> Risk.CRITICAL
                grid[zone] < 1_000 -> Risk.WARNING
                grid[zone] < 2_000 -> Risk.AWARENESS
                else -> Risk.NONE
            }
            override fun reliableMetres(zone: Int, mm: Int): Boolean = false
            override fun mountedSide(zone: Int): Side {
                if (!calibrated) return Side.UNKNOWN
                return when (zone % 8) {
                    in 0..2 -> Side.LEFT
                    in 3..4 -> Side.CENTRE
                    else -> Side.RIGHT
                }
            }
            override fun inPath(zone: Int): Boolean = calibrated && (zone % 8) in 3..4
            override fun reset() { grid.fill(0) }
        }

        // Photo 12.12.34 PM (11:57): red wall/cabinet sloping right -> left (263 mm right, 532 mm left)
        val rightWallGrid = IntArray(64) { 3_000 }.apply {
            this[7] = 263  // col 7 (RIGHT)
            this[6] = 283
            this[4] = 325
            this[0] = 532  // col 0 (LEFT)
        }
        val calmImu = Imu(0.0, -9.80665, 0.0, 0.0, 0.0, 0.0)

        // Calibrated: MUST say "Stop. Obstacle on your right." and stay silent on repeats!
        val wfCal = WalkingFusion(cfg, policy(calibrated = true), false)
        val d1 = wfCal.accept(Scan(true, -1, -1, -1, -1, -1, rightWallGrid, null, calmImu), 1_000, 1_020, 1_020, null)
        assertNotNull(d1.alert)
        assertEquals("Stop. Obstacle on your right.", d1.alert!!.words())
        wfCal.delivery(d1.alert, true)
        val dRepeat = wfCal.accept(Scan(true, -1, -1, -1, -1, -1, rightWallGrid, null, calmImu), 1_200, 1_220, 1_220, null)
        assertNull("Stationary hazard must not repeat", dRepeat.alert)

        // Uncalibrated: MUST withhold side ("Stop. Obstacle nearby.") — never guess wrong side!
        val wfUncal = WalkingFusion(cfg, policy(calibrated = false), false)
        val dUncal = wfUncal.accept(Scan(true, -1, -1, -1, -1, -1, rightWallGrid, null, null), 1_000, 1_020, 1_020, null)
        assertNotNull(dUncal.alert)
        assertEquals("Stop. Obstacle nearby.", dUncal.alert!!.words())

        // Photo 12.12.30 PM (12:00): curtain/wall on LEFT (809 mm), CENTRE clear (2200-2500 mm)
        val leftCurtainGrid = IntArray(64) { 2_300 }.apply {
            this[0] = 815; this[1] = 897; this[24] = 809; this[25] = 817; this[26] = 859
        }
        val wfLeft = WalkingFusion(cfg, policy(calibrated = true), false)
        val dLeft = wfLeft.accept(Scan(true, -1, -1, -1, -1, -1, leftCurtainGrid, null, calmImu), 1_000, 1_020, 1_020, null)
        assertNotNull(dLeft.alert)
        assertEquals(Risk.WARNING, dLeft.alert!!.risk)
        assertEquals("Obstacle on your left.", dLeft.alert!!.words())
    }
}
