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
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Single-stream HTTP MJPEG client matched to ESP32-S3 port 81 `/stream`.
 * - Maintains one active HTTP call and one shared OkHttpClient
 * - Validates JPEG boundaries (SOI 0xFFD8 .. EOI 0xFFD9) and frame sizes
 * - Keeps latest frame only (drops outdated frames)
 * - Uses Wi-Fi Network socket binding when present so cellular GPS/Maps keeps working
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
    @Volatile
    private var activeCall: Call? = null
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
    private fun getSharedClient(): OkHttpClient {
        val wifiNet = findWifiNetwork()
        val handle = wifiNet?.networkHandle
        val existing = cachedClient
        if (existing != null && cachedWifiHandle == handle) {
            return existing
        }
        val builder = OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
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
        streamJob?.cancel()
        activeCall?.cancel()

        _metrics.value = CameraMetrics(
            connectionState = ConnectionState.CONNECTING,
            provenance = DataProvenance.REAL_HARDWARE
        )

        streamJob = scope.launch {
            var retryCount = 0
            while (isActive) {
                try {
                    streamMjpegLoop(currentStreamUrl)
                    retryCount = 0
                    streamRetryCount = 0
                } catch (e: Exception) {
                    if (!isActive) break
                    retryCount++
                    streamRetryCount = retryCount
                    Log.w(TAG, "Camera stream attempt #$retryCount failed: ${e.message}")
                    _metrics.value = _metrics.value.copy(
                        connectionState = if (retryCount >= 4) ConnectionState.ERROR else ConnectionState.CONNECTING,
                        errorMessage = e.message ?: "Camera stream unavailable",
                        provenance = DataProvenance.REAL_HARDWARE
                    )
                    if (retryCount >= 6) break
                    delay((retryCount * 1_000L).coerceAtMost(4_000L))
                }
            }
        }
    }

    private fun streamMjpegLoop(url: String) {
        val client = getSharedClient()
        val call = client.newCall(Request.Builder().url(url).build())
        activeCall = call
        call.execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code} from ESP32 camera")
            }
            val body = response.body ?: throw IllegalStateException("Empty camera response body")
            val contentType = response.header("Content-Type").orEmpty()

            if (contentType.contains("image/jpeg", ignoreCase = true)) {
                val bytes = body.bytes()
                emitDecodedJpeg(bytes, SystemClock.elapsedRealtime())
                return
            }

            parseMjpegStream(body.byteStream(), maxFrames = Int.MAX_VALUE)
        }
    }

    private fun parseMjpegStream(input: InputStream, maxFrames: Int) {
        val readBuffer = ByteArray(8192)
        val jpegBuffer = ByteArrayOutputStream(32768)
        var inFrame = false
        var prevByte = -1
        var frameStartMs = SystemClock.elapsedRealtime()
        var parsedFrames = 0

        while (parsedFrames < maxFrames) {
            val read = input.read(readBuffer)
            if (read <= 0) break

            for (i in 0 until read) {
                val b = readBuffer[i].toInt() and 0xFF
                if (!inFrame) {
                    if (prevByte == 0xFF && b == 0xD8) { // JPEG SOI
                        inFrame = true
                        frameStartMs = SystemClock.elapsedRealtime()
                        jpegBuffer.reset()
                        jpegBuffer.write(0xFF)
                        jpegBuffer.write(0xD8)
                    }
                } else {
                    jpegBuffer.write(b)
                    if (prevByte == 0xFF && b == 0xD9) { // JPEG EOI
                        inFrame = false
                        val frameBytes = jpegBuffer.toByteArray()
                        if (frameBytes.size in MIN_FRAME_BYTES..MAX_FRAME_BYTES) {
                            emitDecodedJpeg(frameBytes, frameStartMs)
                            parsedFrames++
                            if (parsedFrames >= maxFrames) break
                        } else {
                            incrementDropped()
                        }
                    } else if (jpegBuffer.size() > MAX_FRAME_BYTES) {
                        inFrame = false
                        jpegBuffer.reset()
                        incrementDropped()
                    }
                }
                prevByte = b
            }
        }
    }

    private fun incrementDropped() {
        _metrics.value = _metrics.value.copy(droppedFrames = _metrics.value.droppedFrames + 1)
    }

    private fun emitDecodedJpeg(bytes: ByteArray, startMs: Long) {
        if (bytes.size < MIN_FRAME_BYTES || bytes.size > MAX_FRAME_BYTES) {
            incrementDropped()
            return
        }
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (bitmap == null || bitmap.width <= 0 || bitmap.height <= 0) {
            incrementDropped()
            return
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
        // so JPEG decode duration does not skew camera-to-ToF temporal alignment.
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
    }

    override suspend fun stopStream() {
        streamJob?.cancel()
        streamJob = null
        activeCall?.cancel()
        activeCall = null
        _latestFrame.value = null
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
            val req = Request.Builder().url(currentStreamUrl).build()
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
    }
}
