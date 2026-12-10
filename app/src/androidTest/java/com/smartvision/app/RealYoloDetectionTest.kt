package com.smartvision.app

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.smartvision.app.ai.ObjectDetector
import com.smartvision.app.domain.models.AiModelStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RealYoloDetectionTest {

    @Test
    fun detectsRealObjectsInControlledPhotographsUsingBundledYolov8nLiteRt() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val testContext = InstrumentationRegistry.getInstrumentation().context

        val detector = ObjectDetector(appContext)
        val status = detector.initialize()
        assertEquals(AiModelStatus.READY, status)

        val busBmp = testContext.assets.open("bus.jpg").use { BitmapFactory.decodeStream(it) }
        val busDetections = detector.detect(busBmp, confidenceThreshold = 0.45f)
        Log.i("RealYoloDetectionTest", "bus.jpg detections (${busDetections.size}): " +
            busDetections.joinToString { "${it.label}:${"%.2f".format(it.confidence)}@${it.direction}[${it.boundingBoxNormalized}]" })
        Log.i("RealYoloDetectionTest", "bus.jpg latency=${detector.diagnostics.value.lastInferenceMs}ms input=${detector.diagnostics.value.inputShape} output=${detector.diagnostics.value.outputShape}")

        assertTrue("Expected bus in bus.jpg detections", busDetections.any { it.label == "bus" })
        assertTrue("Expected person in bus.jpg detections", busDetections.any { it.label == "person" })
        assertTrue(busDetections.all { it.boundingBoxNormalized.width() > 0f && it.boundingBoxNormalized.height() > 0f })

        val zidaneBmp = testContext.assets.open("zidane.jpg").use { BitmapFactory.decodeStream(it) }
        val zidaneDetections = detector.detect(zidaneBmp, confidenceThreshold = 0.45f)
        Log.i("RealYoloDetectionTest", "zidane.jpg detections (${zidaneDetections.size}): " +
            zidaneDetections.joinToString { "${it.label}:${"%.2f".format(it.confidence)}@${it.direction}" })
        assertTrue("Expected person in zidane.jpg detections", zidaneDetections.any { it.label == "person" })

        detector.close()
    }
}
