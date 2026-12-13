package com.smartvision.app

import android.app.Application
import com.smartvision.app.audio.SherpaVoiceEngine
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class SmartVisionApplication : Application() {

    @Inject
    lateinit var sherpaVoiceEngine: SherpaVoiceEngine

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::sherpaVoiceEngine.isInitialized) {
            sherpaVoiceEngine.onTrimMemory(level)
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        if (::sherpaVoiceEngine.isInitialized) {
            sherpaVoiceEngine.releaseAsr()
        }
    }
}
