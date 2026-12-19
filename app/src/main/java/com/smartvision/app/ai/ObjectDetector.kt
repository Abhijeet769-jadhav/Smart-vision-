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
import org.tensorflow.lite.Delegate
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import java.io.FileInputStream
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import javax.inject.Inject
import javax.inject.Singleton

data class DetectorDiagnostics(
    val status: AiModelStatus = AiModelStatus.NOT_INITIALIZED,
    val modelPath: String = ObjectDetector.DEFAULT_MODEL_ASSET_PATH,
    val activeInputSize: Int = 416,
    val quantization: String = "INT8",
    val inputShape: String = "N/A",
    val outputShape: String = "N/A",
    val inputDataType: String = "N/A",
    val outputDataType: String = "N/A",
    val accelerationMode: String = "Uninitialized",
    val lastInferenceMs: Long = 0L,
    val aiFps: Float = 0f,
    val errorDetail: String? = null
)

/**
 * Runs on-device YOLO26n INT8 object detection using Google LiteRT (`Interpreter`) with:
 * - Adaptive 320 / 416 / 640 inference resolution switching
 * - Automatic GPU delegate acceleration with deterministic XNNPACK CPU fallback
 * - End-to-end NMS-free [1, 300, 6] YOLO26n decoding
 */
@Singleton
class ObjectDetector @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val preprocessor = ImagePreprocessor()
    private val postprocessor = DetectionPostprocessor()

    private var interpreter: Interpreter? = null
    private var activeDelegate: Delegate? = null
    private var labels: List<String> = emptyList()
    private var inputSize: Int = 416
    private var outputDim1: Int = 300
    private var outputDim2: Int = 6
    private var channelsFirst: Boolean = false
    private var outputArray: Array<Array<FloatArray>>? = null

    private var configuredResolution: Int = -1
    private var configuredGpu: Boolean = false

    private val _diagnostics = MutableStateFlow(DetectorDiagnostics())
    val diagnostics: StateFlow<DetectorDiagnostics> = _diagnostics.asStateFlow()

    private var fpsWindowStart = SystemClock.elapsedRealtime()
    private var fpsCount = 0

    @Synchronized
    fun initialize(targetInputSize: Int = 320, preferGpu: Boolean = false): AiModelStatus {
        activeInstance = this
        val normalizedSize = when (targetInputSize) {
            320, 416, 640 -> targetInputSize
            else -> 320
        }
        if (interpreter != null && configuredResolution == normalizedSize && configuredGpu == preferGpu) {
            return AiModelStatus.READY
        }

        // Clean up any existing interpreter before switching model/delegate
        releaseInternal()

        labels = loadLabels()
        val resolvedAsset = resolveModelAssetPath(normalizedSize)
        val modelBuffer = resolvedAsset?.let { loadModelAssetOrNull(it) }
        if (modelBuffer == null) {
            _diagnostics.value = DetectorDiagnostics(
                status = AiModelStatus.MODEL_MISSING,
                modelPath = assetForResolution(normalizedSize),
                activeInputSize = normalizedSize,
                errorDetail = "Missing YOLO26n INT8 model asset under app/src/main/assets/models/"
            )
            return AiModelStatus.MODEL_MISSING
        }

        val cpuThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)

        // Try GPU delegate first when allowed, then gracefully fall back to CPU XNNPACK
        if (preferGpu) {
            val gpuResult = tryCreateInterpreter(modelBuffer, useGpu = true, cpuThreads = cpuThreads)
            if (gpuResult != null) {
                return finalizeInit(
                    interp = gpuResult.first,
                    delegate = gpuResult.second,
                    assetPath = resolvedAsset,
                    accelLabel = "LiteRT GPU Delegate",
                    requestedSize = normalizedSize,
                    preferGpu = true
                )
            }
        }

        val cpuResult = tryCreateInterpreter(modelBuffer, useGpu = false, cpuThreads = cpuThreads)
            ?: return AiModelStatus.ERROR

        return finalizeInit(
            interp = cpuResult.first,
            delegate = cpuResult.second,
            assetPath = resolvedAsset,
            accelLabel = "LiteRT CPU ($cpuThreads threads)",
            requestedSize = normalizedSize,
            preferGpu = preferGpu
        )
    }

    private fun tryCreateInterpreter(
        modelBuffer: MappedByteBuffer,
        useGpu: Boolean,
        cpuThreads: Int
    ): Pair<Interpreter, Delegate?>? {
        var delegate: Delegate? = null
        var interp: Interpreter? = null
        return try {
            val options = Interpreter.Options().apply {
                setNumThreads(cpuThreads)
                setUseXNNPACK(true)
            }
            if (useGpu) {
                val compat = CompatibilityList()
                val supported = try {
                    compat.isDelegateSupportedOnThisDevice
                } finally {
                    runCatching { compat.close() }
                }
                if (!supported) return null
                val gpuOpts = CompatOptionsHolder.bestGpuOptions()
                delegate = if (gpuOpts != null) GpuDelegate(gpuOpts) else GpuDelegate()
                options.addDelegate(delegate)
            }

            modelBuffer.rewind()
            interp = Interpreter(modelBuffer, options)

            val inShape = interp.getInputTensor(0).shape()
            val outShape = interp.getOutputTensor(0).shape()
            val modelInSize = if (inShape.size >= 3) inShape[1] else 416
            val d1 = if (outShape.size >= 2) outShape[1] else 300
            val d2 = if (outShape.size >= 3) outShape[2] else 6
            val warmupOut = Array(1) { Array(d1) { FloatArray(d2) } }

            val warmupBmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            val (warmupIn, _) = preprocessor.preprocess(warmupBmp, modelInSize)
            interp.run(warmupIn, warmupOut)
            warmupBmp.recycle()

            interp to delegate
        } catch (t: Throwable) {
            runCatching { interp?.close() }
            runCatching { delegate?.close() }
            if (!useGpu) {
                _diagnostics.value = DetectorDiagnostics(
                    status = AiModelStatus.ERROR,
                    errorDetail = t.message ?: "Failed to initialize LiteRT CPU interpreter"
                )
            }
            null
        }
    }

    private fun finalizeInit(
        interp: Interpreter,
        delegate: Delegate?,
        assetPath: String,
        accelLabel: String,
        requestedSize: Int,
        preferGpu: Boolean
    ): AiModelStatus {
        val inTensor = interp.getInputTensor(0)
        val outTensor = interp.getOutputTensor(0)
        val inShape = inTensor.shape()
        val outShape = outTensor.shape()
        val inDataType = inTensor.dataType().name
        val outDataType = outTensor.dataType().name
        inputSize = if (inShape.size >= 3) inShape[1] else requestedSize
        outputDim1 = if (outShape.size >= 2) outShape[1] else 300
        outputDim2 = if (outShape.size >= 3) outShape[2] else 6
        channelsFirst = outputDim1 > outputDim2 && outputDim2 >= 5 && outputDim1 <= 128
        outputArray = Array(1) { Array(outputDim1) { FloatArray(outputDim2) } }

        interpreter = interp
        activeDelegate = delegate
        configuredResolution = requestedSize
        configuredGpu = preferGpu

        val quantLabel = when {
            assetPath.contains("int8", ignoreCase = true) -> "INT8"
            else -> "FLOAT32"
        }

        _diagnostics.value = DetectorDiagnostics(
            status = AiModelStatus.READY,
            modelPath = assetPath,
            activeInputSize = inputSize,
            quantization = quantLabel,
            inputShape = inShape.contentToString(),
            outputShape = outShape.contentToString(),
            inputDataType = inDataType,
            outputDataType = outDataType,
            accelerationMode = accelLabel
        )
        return AiModelStatus.READY
    }

    @Synchronized
    fun detect(
        bitmap: Bitmap,
        confidenceThreshold: Float,
        horizontalOffsetFraction: Float = 0f
    ): List<DetectionResult> {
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
            timestampElapsedMs = startedMs,
            horizontalOffsetFraction = horizontalOffsetFraction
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
        releaseInternal()
        _diagnostics.value = _diagnostics.value.copy(status = AiModelStatus.NOT_INITIALIZED)
    }

    private fun releaseInternal() {
        runCatching { interpreter?.close() }
        runCatching { activeDelegate?.close() }
        interpreter = null
        activeDelegate = null
        outputArray = null
        configuredResolution = -1
    }

    private fun resolveModelAssetPath(resolution: Int): String? {
        val candidates = listOf(
            assetForResolution(resolution),
            MODEL_320_ASSET_PATH,
            MODEL_416_ASSET_PATH,
            MODEL_640_ASSET_PATH
        ).distinct()
        return candidates.firstOrNull { path ->
            runCatching { context.assets.openFd(path).close(); true }.getOrDefault(false)
        }
    }

    private fun assetForResolution(resolution: Int): String = when (resolution) {
        416 -> MODEL_416_ASSET_PATH
        640 -> MODEL_640_ASSET_PATH
        else -> MODEL_320_ASSET_PATH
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

    private object CompatOptionsHolder {
        fun bestGpuOptions(): GpuDelegate.Options? = runCatching {
            val c = CompatibilityList()
            try {
                c.bestOptionsForThisDevice
            } finally {
                runCatching { c.close() }
            }
        }.getOrNull()
    }

    companion object {
        const val MODEL_320_ASSET_PATH = "models/yolo26n_320_int8.tflite"
        const val MODEL_416_ASSET_PATH = "models/yolo26n_416_int8.tflite"
        const val MODEL_640_ASSET_PATH = "models/yolo26n_640_int8.tflite"
        const val DEFAULT_MODEL_ASSET_PATH = MODEL_320_ASSET_PATH
        const val LABELS_ASSET_PATH = "labels/coco_labels.txt"

        @Volatile
        private var activeInstance: ObjectDetector? = null

        fun releaseActiveInstance() {
            activeInstance?.close()
        }
    }
}
