package com.smartvision.app.ai

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import com.smartvision.app.domain.models.AiModelStatus
import com.smartvision.app.domain.models.DetectionResult
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import javax.inject.Inject
import javax.inject.Singleton

data class DetectorDiagnostics(
    val status: AiModelStatus = AiModelStatus.NOT_INITIALIZED,
    val modelPath: String = ObjectDetector.MODEL_ASSET_PATH,
    val inputShape: String = "N/A",
    val outputShape: String = "N/A",
    val accelerationMode: String = "CPU (4 threads)",
    val lastInferenceMs: Long = 0L,
    val aiFps: Float = 0f,
    val errorDetail: String? = null
)

/**
 * Runs on-device YOLOv8n object detection using Google LiteRT (Interpreter).
 * Never uses cloud AI APIs and never fabricates detections if yolov8n.tflite is absent.
 */
@Singleton
class ObjectDetector @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val preprocessor = ImagePreprocessor()
    private val postprocessor = DetectionPostprocessor()

    private var interpreter: Interpreter? = null
    private var labels: List<String> = emptyList()
    private var inputSize: Int = 640
    private var outputDim1: Int = 84
    private var outputDim2: Int = 8400
    private var channelsFirst: Boolean = true
    private var outputArray: Array<Array<FloatArray>>? = null

    private val _diagnostics = MutableStateFlow(DetectorDiagnostics())
    val diagnostics: StateFlow<DetectorDiagnostics> = _diagnostics.asStateFlow()

    private var fpsWindowStart = SystemClock.elapsedRealtime()
    private var fpsCount = 0

    @Synchronized
    fun initialize(): AiModelStatus {
        if (interpreter != null) return AiModelStatus.READY

        labels = loadLabels()
        val modelBuffer = loadModelAssetOrNull(MODEL_ASSET_PATH)
        if (modelBuffer == null) {
            _diagnostics.value = DetectorDiagnostics(
                status = AiModelStatus.MODEL_MISSING,
                errorDetail = "Place exported yolov8n.tflite at app/src/main/assets/$MODEL_ASSET_PATH (see scripts/export_yolo_model.py)"
            )
            return AiModelStatus.MODEL_MISSING
        }

        return try {
            val options = Interpreter.Options().apply {
                setNumThreads(2)
                setUseNNAPI(false) // Safe deterministic CPU default; hardware delegates tested separately
            }
            val interp = Interpreter(modelBuffer, options)
            val inShape = interp.getInputTensor(0).shape() // e.g. [1, 640, 640, 3]
            val outShape = interp.getOutputTensor(0).shape() // e.g. [1, 84, 8400]

            inputSize = if (inShape.size >= 3) inShape[1] else 640
            outputDim1 = if (outShape.size >= 2) outShape[1] else 84
            outputDim2 = if (outShape.size >= 3) outShape[2] else 8400
            channelsFirst = outputDim1 < outputDim2 && outputDim1 >= 5
            outputArray = Array(1) { Array(outputDim1) { FloatArray(outputDim2) } }

            // Warm-up inference
            val warmupBmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            val (warmupIn, _) = preprocessor.preprocess(warmupBmp, inputSize)
            interp.run(warmupIn, outputArray)
            warmupBmp.recycle()

            interpreter = interp
            _diagnostics.value = DetectorDiagnostics(
                status = AiModelStatus.READY,
                inputShape = inShape.contentToString(),
                outputShape = outShape.contentToString(),
                accelerationMode = "LiteRT CPU (4 threads)"
            )
            AiModelStatus.READY
        } catch (e: Exception) {
            interpreter?.close()
            interpreter = null
            _diagnostics.value = DetectorDiagnostics(
                status = AiModelStatus.ERROR,
                errorDetail = e.message ?: "Failed to initialize LiteRT interpreter"
            )
            AiModelStatus.ERROR
        }
    }

    @Synchronized
    fun detect(bitmap: Bitmap, confidenceThreshold: Float): List<DetectionResult> {
        val interp = interpreter ?: return emptyList()
        val outArr = outputArray ?: return emptyList()

        val startedMs = SystemClock.elapsedRealtime()
        val (inputBuf, transform) = preprocessor.preprocess(bitmap, inputSize)
        interp.run(inputBuf, outArr)

        val detections = postprocessor.decodeYoloOutput(
            outputTensor = outArr[0],
            transposedChannelsFirst = channelsFirst,
            labels = labels,
            transform = transform,
            confidenceThreshold = confidenceThreshold,
            timestampElapsedMs = startedMs
        )

        val now = SystemClock.elapsedRealtime()
        val latency = (now - startedMs).coerceAtLeast(1L)
        fpsCount++
        val elapsed = now - fpsWindowStart
        var fps = _diagnostics.value.aiFps
        if (elapsed >= 1_000L) {
            fps = (fpsCount * 1000f) / elapsed
            fpsCount = 0
            fpsWindowStart = now
        }
        _diagnostics.value = _diagnostics.value.copy(
            lastInferenceMs = latency,
            aiFps = fps
        )
        return detections
    }

    @Synchronized
    fun close() {
        interpreter?.close()
        interpreter = null
        outputArray = null
        _diagnostics.value = _diagnostics.value.copy(status = AiModelStatus.NOT_INITIALIZED)
    }

    private fun loadLabels(): List<String> = runCatching {
        context.assets.open(LABELS_ASSET_PATH).bufferedReader().useLines { lines ->
            lines.map { it.trim() }.filter { it.isNotEmpty() }.toList()
        }
    }.getOrDefault(emptyList())

    private fun loadModelAssetOrNull(assetPath: String): MappedByteBuffer? = runCatching {
        val afd = context.assets.openFd(assetPath)
        FileInputStream(afd.fileDescriptor).use { fis ->
            fis.channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.length)
        }
    }.getOrNull()

    companion object {
        const val MODEL_ASSET_PATH = "models/yolov8n.tflite"
        const val LABELS_ASSET_PATH = "labels/coco_labels.txt"
    }
}
