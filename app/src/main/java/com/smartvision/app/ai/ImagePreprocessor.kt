package com.smartvision.app.ai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

data class LetterboxTransform(
    val inputSize: Int,
    val scale: Float,
    val padX: Float,
    val padY: Float,
    val sourceWidth: Int,
    val sourceHeight: Int
)

/**
 * Resizes and letterboxes camera frames to square RGB FLOAT32 tensors [0.0, 1.0]
 * suitable for YOLOv8n LiteRT inference.
 */
class ImagePreprocessor {

    private var letterboxBitmap: Bitmap? = null
    private var pixelBuffer: IntArray = IntArray(0)
    private var inputBuffer: ByteBuffer? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    fun preprocess(
        source: Bitmap,
        inputSize: Int,
        brightnessGain: Float = 1.0f
    ): Pair<ByteBuffer, LetterboxTransform> {
        val srcW = source.width.coerceAtLeast(1)
        val srcH = source.height.coerceAtLeast(1)
        val scale = min(inputSize.toFloat() / srcW, inputSize.toFloat() / srcH)
        val newW = (srcW * scale).toInt().coerceAtLeast(1)
        val newH = (srcH * scale).toInt().coerceAtLeast(1)
        val padX = (inputSize - newW) / 2f
        val padY = (inputSize - newH) / 2f

        val targetBmp = letterboxBitmap?.takeIf { it.width == inputSize && it.height == inputSize }
            ?: Bitmap.createBitmap(inputSize, inputSize, Bitmap.Config.ARGB_8888).also {
                letterboxBitmap = it
            }

        val canvas = Canvas(targetBmp)
        canvas.drawColor(Color.rgb(114, 114, 114))
        val dstRect = Rect(
            padX.toInt(),
            padY.toInt(),
            (padX + newW).toInt(),
            (padY + newH).toInt()
        )
        canvas.drawBitmap(source, null, dstRect, paint)

        val totalPixels = inputSize * inputSize
        if (pixelBuffer.size != totalPixels) {
            pixelBuffer = IntArray(totalPixels)
        }
        targetBmp.getPixels(pixelBuffer, 0, inputSize, 0, 0, inputSize, inputSize)

        val requiredBytes = totalPixels * 3 * 4
        val buf = inputBuffer?.takeIf { it.capacity() == requiredBytes }
            ?: ByteBuffer.allocateDirect(requiredBytes).order(ByteOrder.nativeOrder()).also {
                inputBuffer = it
            }
        buf.rewind()

        for (pixel in pixelBuffer) {
            val r = ((((pixel ushr 16) and 0xFF) / 255.0f) * brightnessGain).coerceIn(0f, 1f)
            val g = ((((pixel ushr 8) and 0xFF) / 255.0f) * brightnessGain).coerceIn(0f, 1f)
            val b = (((pixel and 0xFF) / 255.0f) * brightnessGain).coerceIn(0f, 1f)
            buf.putFloat(r)
            buf.putFloat(g)
            buf.putFloat(b)
        }
        buf.rewind()

        return buf to LetterboxTransform(
            inputSize = inputSize,
            scale = scale,
            padX = padX,
            padY = padY,
            sourceWidth = srcW,
            sourceHeight = srcH
        )
    }
}
