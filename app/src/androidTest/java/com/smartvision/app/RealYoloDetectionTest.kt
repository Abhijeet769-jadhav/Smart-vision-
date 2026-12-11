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
    fun detectsRealObjectsAcrossAdaptiveYolo26nInt8Resolutions() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val testContext = InstrumentationRegistry.getInstrumentation().context

        val detector = ObjectDetector(appContext)
        val busBmp = testContext.assets.open("bus.jpg").use { BitmapFactory.decodeStream(it) }
        val zidaneBmp = testContext.assets.open("zidane.jpg").use { BitmapFactory.decodeStream(it) }

        for (res in listOf(320, 416, 640)) {
            val status = detector.initialize(targetInputSize = res, preferGpu = true)
            assertEquals("Expected READY for imgsz=$res", AiModelStatus.READY, status)

            val diag = detector.diagnostics.value
            assertEquals(res, diag.activeInputSize)
            assertEquals("INT8", diag.quantization)

            val busDetections = detector.detect(busBmp, confidenceThreshold = 0.35f)
            val afterBusDiag = detector.diagnostics.value
            Log.i(
                "RealYoloDetectionTest",
                "YOLO26n-$res [${afterBusDiag.accelerationMode}] bus.jpg (${afterBusDiag.lastInferenceMs}ms, ${busDetections.size} dets): " +
                    busDetections.joinToString { "${it.label}:${"%.2f".format(it.confidence)}@${it.direction}" }
            )
            assertTrue("Expected bus at imgsz=$res", busDetections.any { it.label == "bus" })
            assertTrue("Expected person at imgsz=$res", busDetections.any { it.label == "person" })

            val zidaneDetections = detector.detect(zidaneBmp, confidenceThreshold = 0.35f)
            assertTrue("Expected person in zidane.jpg at imgsz=$res", zidaneDetections.any { it.label == "person" })
        }

        detector.close()
    }
}
