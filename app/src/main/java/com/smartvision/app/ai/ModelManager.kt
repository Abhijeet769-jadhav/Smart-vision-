package com.smartvision.app.ai

import android.content.Context
import android.graphics.Bitmap
import com.smartvision.app.domain.models.AiModelStatus
import com.smartvision.app.domain.models.DetectionResult
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages the lifecycle, asset verification, and thread-safe execution of the local
 * Google LiteRT YOLOv8n object detector.
 */
@Singleton
class ModelManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val objectDetector: ObjectDetector
) {
    val diagnostics: StateFlow<DetectorDiagnostics> = objectDetector.diagnostics

    fun isModelAssetPresent(): Boolean = runCatching {
        context.assets.open(ObjectDetector.MODEL_ASSET_PATH).use { true }
    }.getOrDefault(false)

    fun ensureInitialized(): AiModelStatus {
        val current = objectDetector.diagnostics.value.status
        if (current == AiModelStatus.READY) return current
        return objectDetector.initialize()
    }

    fun detectFrame(bitmap: Bitmap, confidenceThreshold: Float): List<DetectionResult> {
        if (objectDetector.diagnostics.value.status == AiModelStatus.NOT_INITIALIZED) {
            objectDetector.initialize()
        }
        if (objectDetector.diagnostics.value.status != AiModelStatus.READY) {
            return emptyList()
        }
        return objectDetector.detect(bitmap, confidenceThreshold)
    }

    fun release() {
        objectDetector.close()
    }
}
