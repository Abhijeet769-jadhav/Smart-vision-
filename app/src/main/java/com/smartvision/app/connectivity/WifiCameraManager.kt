package com.smartvision.app.connectivity

import android.content.Context
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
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
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Streams MJPEG or single-JPEG HTTP frames from the XIAO ESP32-S3 Sense over Wi-Fi.
 * Automatically prefers a local Wi-Fi Network socket factory when available so internet
 * cellular routing for GPS navigation can coexist cleanly.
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
    private var currentStreamUrl: String = "http://192.168.4.1/stream"

    private fun buildClient(): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .addInterceptor(LocalNetworkGuard.CleartextLocalOnlyInterceptor())

        findWifiNetwork()?.let { wifiNet ->
            builder.socketFactory(wifiNet.socketFactory)
        }
        return builder.build()
    }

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
                } catch (e: Exception) {
                    retryCount++
                    _metrics.value = _metrics.value.copy(
                        connectionState = if (retryCount > 4) ConnectionState.ERROR else ConnectionState.CONNECTING,
                        errorMessage = e.message ?: "Camera stream error",
                        provenance = DataProvenance.REAL_HARDWARE
                    )
                    if (retryCount > 6) break
                    delay((retryCount * 1_000L).coerceAtMost(5_000L))
                }
            }
        }
    }

    private fun streamMjpegLoop(url: String) {
        val client = buildClient()
        val request = Request.Builder().url(url).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code} from ESP32 camera")
            }
            val body = response.body ?: throw IllegalStateException("Empty response body")
            val contentType = response.header("Content-Type").orEmpty()

            if (contentType.contains("image/jpeg", ignoreCase = true)) {
                val bytes = body.bytes()
                emitDecodedJpeg(bytes, SystemClock.elapsedRealtime())
                return
            }

            parseMjpegStream(body.byteStream())
        }
    }

    private fun parseMjpegStream(input: InputStream) {
        val buffer = ByteArray(8192)
        val jpegBuffer = ByteArrayOutputStream(32768)
        var inFrame = false
        var prevByte = -1
        var frameStartMs = SystemClock.elapsedRealtime()

        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break

            for (i in 0 until read) {
                val b = buffer[i].toInt() and 0xFF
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
                        emitDecodedJpeg(jpegBuffer.toByteArray(), frameStartMs)
                    } else if (jpegBuffer.size() > MAX_FRAME_BYTES) {
                        inFrame = false
                        jpegBuffer.reset()
                        _metrics.value = _metrics.value.copy(
                            droppedFrames = _metrics.value.droppedFrames + 1
                        )
                    }
                }
                prevByte = b
            }
        }
    }

    private var frameCounter = 0L
    private var fpsWindowStartMs = SystemClock.elapsedRealtime()
    private var fpsFrames = 0
    private var fpsBytes = 0L

    private fun emitDecodedJpeg(bytes: ByteArray, startMs: Long) {
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        if (bitmap == null) {
            _metrics.value = _metrics.value.copy(droppedFrames = _metrics.value.droppedFrames + 1)
            return
        }

        val now = SystemClock.elapsedRealtime()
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

        _latestFrame.value = CameraFrame(
            bitmap = bitmap,
            timestampElapsedMs = now,
            width = bitmap.width,
            height = bitmap.height,
            sourceLabel = "ESP32 Wi-Fi ($currentStreamUrl)",
            provenance = DataProvenance.REAL_HARDWARE,
            sequence = frameCounter
        )

        _metrics.value = _metrics.value.copy(
            connectionState = ConnectionState.LIVE,
            fps = fps,
            width = bitmap.width,
            height = bitmap.height,
            throughputKbps = kbps,
            lastLatencyMs = (now - startMs).coerceAtLeast(0L),
            errorMessage = null,
            provenance = DataProvenance.REAL_HARDWARE
        )
    }

    override suspend fun stopStream() {
        streamJob?.cancel()
        streamJob = null
        _latestFrame.value = null
        _metrics.value = CameraMetrics(connectionState = ConnectionState.DISCONNECTED)
    }

    override suspend fun captureSingleFrame(): CameraFrame? {
        val candidates = buildList {
            add(currentStreamUrl.replace("/stream", "/capture"))
            runCatching {
                val uri = java.net.URI(currentStreamUrl)
                if (!uri.host.isNullOrBlank()) {
                    add("${uri.scheme ?: "http"}://${uri.host}/capture")
                }
            }
        }.distinct()

        val client = buildClient()
        for (captureUrl in candidates) {
            val frame = runCatching {
                val req = Request.Builder().url(captureUrl).build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val bytes = resp.body?.bytes() ?: return@use null
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@use null
                    CameraFrame(
                        bitmap = bmp,
                        timestampElapsedMs = SystemClock.elapsedRealtime(),
                        width = bmp.width,
                        height = bmp.height,
                        sourceLabel = "ESP32 Snapshot ($captureUrl)",
                        provenance = DataProvenance.REAL_HARDWARE,
                        sequence = ++frameCounter
                    )
                }
            }.getOrNull()
            if (frame != null) {
                _latestFrame.value = frame
                return frame
            }
        }
        return null
    }

    companion object {
        private const val MAX_FRAME_BYTES = 512 * 1024
    }
}
