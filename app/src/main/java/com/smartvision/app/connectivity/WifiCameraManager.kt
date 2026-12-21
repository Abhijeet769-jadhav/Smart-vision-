package com.smartvision.app.connectivity

import android.content.Context
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.Log
import com.smartvision.app.core.config.AppSettings
import com.smartvision.app.core.network.LocalNetworkGuard
import com.smartvision.app.domain.models.CameraFrame
import com.smartvision.app.domain.models.CameraMetrics
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.domain.models.DataProvenance
import com.smartvision.app.domain.repositories.CameraFrameProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Single-stream resilient HTTP MJPEG client matched to fixed ESP32-S3 port 81 `/stream`.
 *
 * Fixes for observed dark/close-object drops and stuck "Connection Lost" states:
 * - Never permanently gives up retrying after 6 failures; auto-reconnects with bounded backoff
 *   until [stopStream] is explicitly called.
 * - Enforces settle delay on BOTH exceptions AND clean EOF so the ESP32 single-threaded HTTP
 *   server can cleanly release its previous LwIP socket.
 * - Parses multipart `Content-Length:` headers directly (fast, immune to stray 0xFF 0xD8 bytes
 *   inside noisy low-light JPEGs) with safe fallback to SOI/EOI scanning.
 * - Runs a dedicated stale-frame watchdog that transitions to STALE and resets FPS to 0 when
 *   no frame arrives within [STALE_FRAME_THRESHOLD_MS] (never leaves "18.0 FPS" on a dead stream).
 * - Uses `retryOnConnectionFailure(false)` and longer `8s` read timeout for dark-scene exposure.
 * - Invalidates cached socket factory on error so Wi-Fi/hotspot switches recover automatically.
 */
@Singleton
class WifiCameraManager @Inject constructor(
    @ApplicationContext private val context: Context
) : CameraFrameProvider {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _latestFrame = MutableStateFlow<CameraFrame?>(null)
    override val latestFrame: StateFlow<CameraFrame?> = _latestFrame.asStateFlow()

    private val _metrics = MutableStateFlow(CameraMetrics())
    override val metrics: StateFlow<CameraMetrics> = _metrics.asStateFlow()

    private var streamJob: Job? = null
    private var watchdogJob: Job? = null
    @Volatile
    private var activeCall: Call? = null
    @Volatile
    private var streamWanted: Boolean = false
    private var currentStreamUrl: String = AppSettings.DEFAULT_ESP32_STREAM_URL

    @Volatile
    private var cachedClient: OkHttpClient? = null
    @Volatile
    private var cachedWifiHandle: Long? = null

    private var frameCounter = 0L
    private var fpsWindowStartMs = SystemClock.elapsedRealtime()
    private var fpsFrames = 0
    private var fpsBytes = 0L
    @Volatile
    var lastDecodeLatencyMs: Long = 0L
        private set
    @Volatile
    var lastFrameArrivalElapsedMs: Long = 0L
        private set
    @Volatile
    var lastWifiHandleUsed: Long? = null
        private set
    @Volatile
    var streamRetryCount: Int = 0
        private set

    fun currentFrameAgeMs(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Long? {
        val arrival = lastFrameArrivalElapsedMs
        return if (arrival > 0L) (nowElapsedMs - arrival).coerceAtLeast(0L) else null
    }

    @Synchronized
    private fun invalidateClient() {
        cachedClient = null
        cachedWifiHandle = null
    }

    @Synchronized
    private fun getSharedClient(): OkHttpClient {
        val wifiNet = findWifiNetwork()
        val handle = wifiNet?.networkHandle
        val existing = cachedClient
        if (existing != null && cachedWifiHandle == handle) {
            return existing
        }
        val builder = OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false) // Prevent overlapping sockets on ESP32 single-client port 81
            .addInterceptor(LocalNetworkGuard.CleartextLocalOnlyInterceptor())
        if (wifiNet != null) {
            builder.socketFactory(wifiNet.socketFactory)
        }
        return builder.build().also {
            cachedClient = it
            cachedWifiHandle = handle
        }
    }

    @Suppress("DEPRECATION")
    private fun findWifiNetwork(): Network? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        return cm.allNetworks.firstOrNull { net ->
            val caps = cm.getNetworkCapabilities(net)
            caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        }
    }

    override suspend fun startStream(streamUrl: String) {
        currentStreamUrl = streamUrl.trim()
        streamWanted = true
        streamJob?.cancel()
        watchdogJob?.cancel()
        runCatching { activeCall?.cancel() }
        activeCall = null

        _metrics.value = CameraMetrics(
            connectionState = ConnectionState.CONNECTING,
            provenance = DataProvenance.REAL_HARDWARE
        )

        watchdogJob = scope.launch {
            while (isActive && streamWanted) {
                delay(WATCHDOG_INTERVAL_MS)
                val lastArrival = lastFrameArrivalElapsedMs
                val state = _metrics.value.connectionState
                if (lastArrival > 0L && state == ConnectionState.LIVE) {
                    val age = (SystemClock.elapsedRealtime() - lastArrival).coerceAtLeast(0L)
                    if (age >= STALE_FRAME_THRESHOLD_MS) {
                        fpsFrames = 0
                        fpsBytes = 0L
                        fpsWindowStartMs = SystemClock.elapsedRealtime()
                        _metrics.value = _metrics.value.copy(
                            connectionState = ConnectionState.STALE,
                            fps = 0f,
                            throughputKbps = 0f,
                            errorMessage = "Frame stalled (${age / 1000.0}s) — reconnecting",
                            provenance = DataProvenance.REAL_HARDWARE
                        )
                        // Force-cancel stalled read so the reconnect loop recovers promptly
                        runCatching { activeCall?.cancel() }
                    }
                }
            }
        }

        streamJob = scope.launch {
            var retryCount = 0
            // Brief settle pause if a previous stream was just cancelled
            delay(150L)
            while (isActive && streamWanted) {
                var framesInThisAttempt = 0
                try {
                    framesInThisAttempt = streamMjpegLoop(currentStreamUrl)
                    if (!isActive || !streamWanted) break
                    // Clean EOF from ESP32 (dark scene / close object / socket close):
                    // never spin in a 0 ms loop — back off cleanly so ESP32 LwIP recovers.
                    retryCount = if (framesInThisAttempt > 0) 1 else (retryCount + 1)
                    streamRetryCount = retryCount
                    resetLiveThroughput()
                    _metrics.value = _metrics.value.copy(
                        connectionState = ConnectionState.CONNECTING,
                        fps = 0f,
                        throughputKbps = 0f,
                        errorMessage = if (framesInThisAttempt > 0) {
                            "Stream ended — reconnecting..."
                        } else {
                            "Camera returned empty stream — retrying..."
                        },
                        provenance = DataProvenance.REAL_HARDWARE
                    )
                } catch (e: Exception) {
                    if (!isActive || !streamWanted) break
                    retryCount++
                    streamRetryCount = retryCount
                    invalidateClient() // Rebind in case Wi-Fi handle changed
                    resetLiveThroughput()
                    Log.w(TAG, "Camera stream attempt #$retryCount failed: ${e.message}")
                    _metrics.value = _metrics.value.copy(
                        connectionState = if (retryCount >= 3) ConnectionState.ERROR else ConnectionState.CONNECTING,
                        fps = 0f,
                        throughputKbps = 0f,
                        errorMessage = "${e.message ?: "Camera stream unavailable"} (retry #$retryCount)",
                        provenance = DataProvenance.REAL_HARDWARE
                    )
                } finally {
                    activeCall = null
                }
                if (!isActive || !streamWanted) break
                val backoffMs = computeReconnectBackoffMs(retryCount, framesInThisAttempt > 0)
                delay(backoffMs)
            }
        }
    }

    private fun resetLiveThroughput() {
        fpsFrames = 0
        fpsBytes = 0L
        fpsWindowStartMs = SystemClock.elapsedRealtime()
    }

    private fun streamMjpegLoop(url: String): Int {
        val client = getSharedClient()
        val req = Request.Builder()
            .url(url)
            .header("Cache-Control", "no-cache")
            .header("Connection", "close")
            .build()
        val call = client.newCall(req)
        activeCall = call
        call.execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code} from ESP32 camera")
            }
            val body = response.body ?: throw IllegalStateException("Empty camera response body")
            val contentType = response.header("Content-Type").orEmpty()

            if (contentType.contains("image/jpeg", ignoreCase = true)) {
                val bytes = body.bytes()
                return if (emitDecodedJpeg(bytes, SystemClock.elapsedRealtime())) 1 else 0
            }

            return parseMjpegStream(body.byteStream(), maxFrames = Int.MAX_VALUE)
        }
    }

    /**
     * Parses multipart MJPEG preferring exact `Content-Length:` byte reads when present,
     * with safe fallback to raw JPEG SOI (`0xFF 0xD8`) .. EOI (`0xFF 0xD9`) scanning.
     *
     * Returns the count of valid frames emitted.
     */
    internal fun parseMjpegStream(
        input: InputStream,
        maxFrames: Int,
        shouldContinue: () -> Boolean = { streamWanted || maxFrames == 1 },
        frameHandler: (bytes: ByteArray, startMs: Long) -> Boolean = { b, ts -> emitDecodedJpeg(b, ts) }
    ): Int {
        val stream = if (input is BufferedInputStream) input else BufferedInputStream(input, 16384)
        var parsedFrames = 0
        val lineBuf = ByteArrayOutputStream(256)

        while (parsedFrames < maxFrames && shouldContinue()) {
            val contentLength = readNextPartContentLength(stream, lineBuf) ?: break
            if (contentLength in MIN_FRAME_BYTES..MAX_FRAME_BYTES) {
                val startMs = SystemClock.elapsedRealtime()
                val bytes = readExactBytes(stream, contentLength) ?: break
                if (looksLikeJpeg(bytes)) {
                    if (frameHandler(bytes, startMs)) {
                        parsedFrames++
                    }
                } else {
                    incrementDropped()
                }
            } else {
                // Header lacked a valid Content-Length — fall back to SOI/EOI scan for one frame.
                val startMs = SystemClock.elapsedRealtime()
                val scanned = readSingleJpegByMarkers(stream) ?: break
                if (frameHandler(scanned, startMs)) {
                    parsedFrames++
                } else {
                    incrementDropped()
                }
            }
        }
        return parsedFrames
    }

    /**
     * Reads multipart headers up to the blank line (`\r\n\r\n`).
     * Returns:
     * - `> 0` when a `Content-Length:` header was parsed
     * - `0` when a header block ended without `Content-Length` (or raw JPEG bytes started immediately)
     * - `null` on clean EOF
     */
    private fun readNextPartContentLength(stream: BufferedInputStream, lineBuf: ByteArrayOutputStream): Int? {
        var contentLength = 0
        var sawAnyHeaderLine = false
        stream.mark(2)
        val b0 = stream.read()
        if (b0 < 0) return null
        val b1 = stream.read()
        if (b1 < 0) return null
        stream.reset()
        // If stream begins directly with raw JPEG SOI (no multipart headers), signal marker fallback.
        if (b0 == 0xFF && b1 == 0xD8) return 0

        while (true) {
            lineBuf.reset()
            while (true) {
                val c = stream.read()
                if (c < 0) return null
                if (c == '\n'.code) break
                if (c != '\r'.code && lineBuf.size() < 256) {
                    lineBuf.write(c)
                }
            }
            val line = lineBuf.toString("US-ASCII").trim()
            if (line.isEmpty()) {
                if (sawAnyHeaderLine) return contentLength
                continue
            }
            sawAnyHeaderLine = true
            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                val parsed = line.substringAfter(':').trim().toIntOrNull()
                if (parsed != null && parsed > 0) {
                    contentLength = parsed
                }
            }
        }
    }

    private fun readExactBytes(stream: InputStream, count: Int): ByteArray? {
        val out = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = stream.read(out, offset, count - offset)
            if (read <= 0) return null
            offset += read
        }
        return out
    }

    private fun readSingleJpegByMarkers(stream: InputStream): ByteArray? {
        val jpegBuffer = ByteArrayOutputStream(32768)
        var inFrame = false
        var prevByte = -1
        var skippedNoise = 0
        while (true) {
            val next = stream.read()
            if (next < 0) return null
            val b = next and 0xFF
            if (!inFrame) {
                if (prevByte == 0xFF && b == 0xD8) { // JPEG SOI
                    inFrame = true
                    jpegBuffer.reset()
                    jpegBuffer.write(0xFF)
                    jpegBuffer.write(0xD8)
                } else {
                    skippedNoise++
                    if (skippedNoise > MAX_FRAME_BYTES) return null
                }
            } else {
                jpegBuffer.write(b)
                if (prevByte == 0xFF && b == 0xD9) { // JPEG EOI
                    val frameBytes = jpegBuffer.toByteArray()
                    return if (frameBytes.size in MIN_FRAME_BYTES..MAX_FRAME_BYTES) frameBytes else null
                } else if (jpegBuffer.size() > MAX_FRAME_BYTES) {
                    return null
                }
            }
            prevByte = b
        }
    }

    private fun looksLikeJpeg(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        val soi = (bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xFF) == 0xD8
        val eoi = (bytes[bytes.size - 2].toInt() and 0xFF) == 0xFF && (bytes[bytes.size - 1].toInt() and 0xFF) == 0xD9
        return soi && eoi
    }

    private fun incrementDropped() {
        _metrics.value = _metrics.value.copy(droppedFrames = _metrics.value.droppedFrames + 1)
    }

    private fun emitDecodedJpeg(bytes: ByteArray, startMs: Long): Boolean {
        if (bytes.size < MIN_FRAME_BYTES || bytes.size > MAX_FRAME_BYTES) {
            incrementDropped()
            return false
        }
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (bitmap == null || bitmap.width <= 0 || bitmap.height <= 0) {
            incrementDropped()
            return false
        }

        val now = SystemClock.elapsedRealtime()
        val decodeMs = (now - startMs).coerceAtLeast(0L)
        frameCounter++
        fpsFrames++
        fpsBytes += bytes.size
        val elapsed = now - fpsWindowStartMs
        var fps = _metrics.value.fps
        var kbps = _metrics.value.throughputKbps
        if (elapsed >= 1_000L) {
            fps = (fpsFrames * 1000f) / elapsed
            kbps = ((fpsBytes * 8f) / 1000f) / (elapsed / 1000f)
            fpsFrames = 0
            fpsBytes = 0L
            fpsWindowStartMs = now
        }

        // SV-04 fix: use JPEG SOI arrival time (same SystemClock.elapsedRealtime domain as ToF receivedAtElapsedMs)
        _latestFrame.value = CameraFrame(
            bitmap = bitmap,
            timestampElapsedMs = startMs,
            width = bitmap.width,
            height = bitmap.height,
            sourceLabel = "ESP32 Wi-Fi ($currentStreamUrl)",
            provenance = DataProvenance.REAL_HARDWARE,
            sequence = frameCounter
        )

        lastDecodeLatencyMs = decodeMs
        lastFrameArrivalElapsedMs = startMs
        lastWifiHandleUsed = cachedWifiHandle
        _metrics.value = _metrics.value.copy(
            connectionState = ConnectionState.LIVE,
            fps = fps,
            width = bitmap.width,
            height = bitmap.height,
            throughputKbps = kbps,
            lastLatencyMs = decodeMs,
            errorMessage = null,
            provenance = DataProvenance.REAL_HARDWARE
        )
        return true
    }

    override suspend fun stopStream() {
        streamWanted = false
        streamJob?.cancel()
        streamJob = null
        watchdogJob?.cancel()
        watchdogJob = null
        runCatching { activeCall?.cancel() }
        activeCall = null
        _latestFrame.value = null
        lastFrameArrivalElapsedMs = 0L
        resetLiveThroughput()
        _metrics.value = CameraMetrics(connectionState = ConnectionState.DISCONNECTED)
    }

    /**
     * Captures one valid JPEG frame directly from the `/stream` MJPEG endpoint
     * without assuming any nonexistent `/capture` endpoint.
     */
    override suspend fun captureSingleFrame(): CameraFrame? {
        _latestFrame.value?.let { live ->
            if (SystemClock.elapsedRealtime() - live.timestampElapsedMs < 2_000L) {
                return live
            }
        }
        return runCatching {
            val client = getSharedClient()
            val req = Request.Builder()
                .url(currentStreamUrl)
                .header("Cache-Control", "no-cache")
                .header("Connection", "close")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body ?: return@use null
                parseMjpegStream(body.byteStream(), maxFrames = 1)
                _latestFrame.value
            }
        }.getOrNull()
    }

    companion object {
        private const val TAG = "WifiCameraManager"
        private const val MIN_FRAME_BYTES = 256
        private const val MAX_FRAME_BYTES = 512 * 1024
        private const val CONNECT_TIMEOUT_MS = 5_000L
        private const val READ_TIMEOUT_MS = 8_000L
        private const val STALE_FRAME_THRESHOLD_MS = 3_000L
        private const val WATCHDOG_INTERVAL_MS = 750L

        internal fun computeReconnectBackoffMs(retryCount: Int, hadFrames: Boolean): Long {
            if (hadFrames) return 350L
            return (retryCount.coerceAtLeast(1) * 500L).coerceIn(400L, 2_500L)
        }
    }
}
