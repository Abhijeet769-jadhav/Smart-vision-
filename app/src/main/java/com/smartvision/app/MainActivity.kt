package com.smartvision.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.smartvision.app.connectivity.PhoneCameraProvider
import com.smartvision.app.presentation.SmartVisionApp
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var phoneCameraProvider: PhoneCameraProvider

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        phoneCameraProvider.bindLifecycle(this)
        enableEdgeToEdge()
        setContent {
            SmartVisionApp()
        }
    }
}
