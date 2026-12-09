package com.smartvision.app.simulation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import com.smartvision.app.domain.models.CameraFrame
import com.smartvision.app.domain.models.CameraMetrics
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.domain.models.DataProvenance
import com.smartvision.app.domain.repositories.CameraFrameProvider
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
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.sin

/**
 * Generates explicitly labeled synthetic 320x240 test frames at ~8 FPS when testing
 * without the ESP32 camera or smartphone camera.
 */
@Singleton
class MockCameraProvider @Inject constructor() : CameraFrameProvider {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _latestFrame = MutableStateFlow<CameraFrame?>(null)
    override val latestFrame: StateFlow<CameraFrame?> = _latestFrame.asStateFlow()

    private val _metrics = MutableStateFlow(CameraMetrics())
    override val metrics: StateFlow<CameraMetrics> = _metrics.asStateFlow()

    private var streamJob: Job? = null
    private var seq = 0L

    private val bgPaint = Paint().apply { color = Color.rgb(18, 32, 48) }
    private val gridPaint = Paint().apply { color = Color.rgb(40, 75, 105); strokeWidth = 1f }
    private val boxPaint = Paint().apply { color = Color.rgb(13, 148, 136); style = Paint.Style.FILL }
    private val textPaint = Paint().apply { color = Color.WHITE; textSize = 14f; isAntiAlias = true }
    private val badgePaint = Paint().apply { color = Color.rgb(217, 119, 6); style = Paint.Style.FILL }

    override suspend fun startStream(streamUrl: String) {
        streamJob?.cancel()
        streamJob = scope.launch {
            while (isActive) {
                val frame = generateSyntheticFrame()
                _latestFrame.value = frame
                _metrics.value = CameraMetrics(
                    connectionState = ConnectionState.SIMULATED,
                    fps = 8.0f,
                    width = 320,
                    height = 240,
                    droppedFrames = 0L,
                    throughputKbps = 480f,
                    lastLatencyMs = 12L,
                    provenance = DataProvenance.SIMULATED
                )
                delay(125L) // 8 FPS
            }
        }
    }

    override suspend fun stopStream() {
        streamJob?.cancel()
        streamJob = null
        _metrics.value = CameraMetrics(connectionState = ConnectionState.DISCONNECTED, provenance = DataProvenance.SIMULATED)
    }

    override suspend fun captureSingleFrame(): CameraFrame {
        val frame = generateSyntheticFrame()
        _latestFrame.value = frame
        return frame
    }

    private fun generateSyntheticFrame(): CameraFrame {
        val w = 320
        val h = 240
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)

        // Thirds dividers (Left / Centre / Right)
        canvas.drawLine(w / 3f, 0f, w / 3f, h.toFloat(), gridPaint)
        canvas.drawLine(2f * w / 3f, 0f, 2f * w / 3f, h.toFloat(), gridPaint)

        // Moving synthetic target silhouette
        val now = SystemClock.elapsedRealtime()
        val offset = ((sin(now / 1100.0) + 1.0) * 0.5 * (w - 80)).toFloat()
        canvas.drawRect(offset, 80f, offset + 56f, 195f, boxPaint)

        // Explicit SIMULATED banner
        canvas.drawRect(0f, 0f, w.toFloat(), 26f, badgePaint)
        canvas.drawText("SIMULATED CAMERA FRAME #${++seq} (320x240)", 8f, 18f, textPaint)

        return CameraFrame(
            bitmap = bmp,
            timestampElapsedMs = now,
            width = w,
            height = h,
            sourceLabel = "SIMULATED TEST STREAM",
            provenance = DataProvenance.SIMULATED,
            sequence = seq
        )
    }
}
