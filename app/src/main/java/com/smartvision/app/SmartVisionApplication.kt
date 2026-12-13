package com.smartvision.app

import android.app.Application
import android.content.ComponentCallbacks2
import com.smartvision.app.ai.ObjectDetector
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class SmartVisionApplication : Application() {

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        ) {
            ObjectDetector.releaseActiveInstance()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        ObjectDetector.releaseActiveInstance()
    }
}
