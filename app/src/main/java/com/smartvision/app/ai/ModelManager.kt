package com.smartvision.app.ai

import android.content.Context
import android.graphics.Bitmap
import com.smartvision.app.core.performance.PerformanceProfileManager
import com.smartvision.app.domain.models.AiModelStatus
import com.smartvision.app.domain.models.DetectionResult
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages the lifecycle, adaptive resolution (320/416/640), GPU/CPU delegation,
 * and execution of the local Google LiteRT YOLO26n INT8 object detector.
 */
@Singleton
class ModelManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val objectDetector: ObjectDetector,
    private val performanceProfileManager: PerformanceProfileManager
) {
    val diagnostics: StateFlow<DetectorDiagnostics> = objectDetector.diagnostics

    fun isModelAssetPresent(): Boolean = listOf(
        ObjectDetector.MODEL_320_ASSET_PATH,
        ObjectDetector.MODEL_416_ASSET_PATH,
        ObjectDetector.MODEL_640_ASSET_PATH
    ).any { path ->
        runCatching { context.assets.open(path).use { true } }.getOrDefault(false)
    }

    fun ensureInitialized(): AiModelStatus {
        val perf = performanceProfileManager.snapshot.value
        return objectDetector.initialize(
            targetInputSize = perf.targetInputSize,
            preferGpu = perf.allowGpuDelegate
        )
    }

    fun detectFrame(
        bitmap: Bitmap,
        confidenceThreshold: Float,
        horizontalOffsetFraction: Float = 0f
    ): List<DetectionResult> {
        val status = ensureInitialized()
        if (status != AiModelStatus.READY) {
            return emptyList()
        }
        return objectDetector.detect(
            bitmap = bitmap,
            confidenceThreshold = confidenceThreshold,
            horizontalOffsetFraction = horizontalOffsetFraction
        )
    }

    fun release() {
        objectDetector.close()
    }
}
