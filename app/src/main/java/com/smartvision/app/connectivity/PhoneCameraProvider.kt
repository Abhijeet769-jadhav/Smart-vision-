package com.smartvision.app.connectivity

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.smartvision.app.core.permissions.PermissionHelper
import com.smartvision.app.domain.models.CameraFrame
import com.smartvision.app.domain.models.CameraMetrics
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.domain.models.DataProvenance
import com.smartvision.app.domain.repositories.CameraFrameProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Smartphone CameraX provider for local AI inference testing without ESP32 glasses.
 * Uses STRATEGY_KEEP_ONLY_LATEST to prevent stale frame queuing.
 */
@Singleton
class PhoneCameraProvider @Inject constructor(
    @ApplicationContext private val context: Context
) : CameraFrameProvider {

    private val _latestFrame = MutableStateFlow<CameraFrame?>(null)
    override val latestFrame: StateFlow<CameraFrame?> = _latestFrame.asStateFlow()

    private val _metrics = MutableStateFlow(CameraMetrics())
    override val metrics: StateFlow<CameraMetrics> = _metrics.asStateFlow()

    private val analyzerExecutor = Executors.newSingleThreadExecutor()
    private var cameraProvider: ProcessCameraProvider? = null
    private var boundLifecycleRef: WeakReference<LifecycleOwner>? = null
    private var frameCounter = 0L
    private var fpsWindowStartMs = SystemClock.elapsedRealtime()
    private var fpsFrames = 0

    fun bindLifecycle(owner: LifecycleOwner) {
        boundLifecycleRef = WeakReference(owner)
    }

    override suspend fun startStream(streamUrl: String) {
        if (!PermissionHelper.checkStatus(context).cameraGranted) {
            _metrics.value = CameraMetrics(
                connectionState = ConnectionState.ERROR,
                errorMessage = "Camera permission not granted",
                provenance = DataProvenance.PHONE_SENSOR
            )
            return
        }
        val owner = boundLifecycleRef?.get()
        if (owner == null) {
            _metrics.value = CameraMetrics(
                connectionState = ConnectionState.DEGRADED,
                errorMessage = "Open Live Camera or bind lifecycle to activate CameraX preview",
                provenance = DataProvenance.PHONE_SENSOR
            )
            return
        }

        _metrics.value = _metrics.value.copy(
            connectionState = ConnectionState.CONNECTING,
            provenance = DataProvenance.PHONE_SENSOR
        )

        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            runCatching {
                val provider = future.get()
                cameraProvider = provider
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()

                analysis.setAnalyzer(analyzerExecutor) { proxy ->
                    processImageProxy(proxy)
                }

                provider.unbindAll()
                provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, analysis)
            }.onFailure { err ->
                _metrics.value = CameraMetrics(
                    connectionState = ConnectionState.ERROR,
                    errorMessage = err.message ?: "CameraX bind failed",
                    provenance = DataProvenance.PHONE_SENSOR
                )
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun processImageProxy(proxy: ImageProxy) {
        try {
            // SV-04 fix: capture monotonic acquisition timestamp before bitmap conversion/rotation.
            val captureElapsedMs = SystemClock.elapsedRealtime()
            val bitmap = proxy.toBitmap()
            val rotated = rotateBitmapIfNeeded(bitmap, proxy.imageInfo.rotationDegrees)
            val now = SystemClock.elapsedRealtime()
            frameCounter++
            fpsFrames++
            val elapsed = now - fpsWindowStartMs
            var fps = _metrics.value.fps
            if (elapsed >= 1_000L) {
                fps = (fpsFrames * 1000f) / elapsed
                fpsFrames = 0
                fpsWindowStartMs = now
            }

            _latestFrame.value = CameraFrame(
                bitmap = rotated,
                timestampElapsedMs = captureElapsedMs,
                width = rotated.width,
                height = rotated.height,
                sourceLabel = "Smartphone Camera (CameraX)",
                provenance = DataProvenance.PHONE_SENSOR,
                sequence = frameCounter
            )
            _metrics.value = CameraMetrics(
                connectionState = ConnectionState.LIVE,
                fps = fps,
                width = rotated.width,
                height = rotated.height,
                provenance = DataProvenance.PHONE_SENSOR
            )
        } finally {
            proxy.close()
        }
    }

    private fun rotateBitmapIfNeeded(source: Bitmap, rotationDegrees: Int): Bitmap {
        if (rotationDegrees == 0) return source
        val matrix = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    override suspend fun stopStream() {
        ContextCompat.getMainExecutor(context).execute {
            cameraProvider?.unbindAll()
        }
        _metrics.value = _metrics.value.copy(connectionState = ConnectionState.DISCONNECTED, fps = 0f)
    }

    override suspend fun captureSingleFrame(): CameraFrame? = _latestFrame.value
}
