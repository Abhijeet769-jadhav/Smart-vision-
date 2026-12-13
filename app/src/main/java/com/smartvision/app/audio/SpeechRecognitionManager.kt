package com.smartvision.app.audio

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.smartvision.app.core.permissions.PermissionHelper
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

enum class SpeechRecognitionState {
    IDLE,
    LISTENING,
    PROCESSING,
    UNAVAILABLE,
    ERROR
}

/**
 * Tap-to-speak Android SpeechRecognizer manager:
 * - Prefers on-device Android speech recognition (API 31+ SpeechRecognizer.isOnDeviceRecognitionAvailable)
 * - Falls back cleanly only when online/platform service permits; never runs continuous recording loops
 * - Stops TTS before listening and always destroys the recognizer on completion/error
 */
@Singleton
class SpeechRecognitionManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val bluetoothAudioManager: BluetoothAudioManager,
    private val textToSpeechManager: TextToSpeechManager
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null

    private val _state = MutableStateFlow(SpeechRecognitionState.IDLE)
    val state: StateFlow<SpeechRecognitionState> = _state.asStateFlow()

    private val _transcript = MutableStateFlow("")
    val transcript: StateFlow<String> = _transcript.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private var onFinalTranscript: ((String) -> Unit)? = null

    fun isOnDeviceRecognitionAvailable(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    fun isAnyRecognitionAvailable(): Boolean =
        isOnDeviceRecognitionAvailable() || SpeechRecognizer.isRecognitionAvailable(context)

    fun startListening(
        languageCode: String = "en-US",
        requireOffline: Boolean = false,
        onResult: (String) -> Unit
    ) {
        if (!PermissionHelper.checkStatus(context).microphoneGranted) {
            _state.value = SpeechRecognitionState.ERROR
            _errorMessage.value = "Microphone permission is required for voice commands."
            return
        }
        if (textToSpeechManager.isSpeaking.value) {
            textToSpeechManager.stop()
        }

        val onDeviceReady = isOnDeviceRecognitionAvailable()
        if (requireOffline && !onDeviceReady) {
            _state.value = SpeechRecognitionState.UNAVAILABLE
            _errorMessage.value = "On-device offline speech recognition is unavailable on this device."
            return
        }

        if (!isAnyRecognitionAvailable()) {
            _state.value = SpeechRecognitionState.UNAVAILABLE
            _errorMessage.value = "Speech recognition service is unavailable on this device."
            return
        }

        if (!onDeviceReady && !hasInternetConnection()) {
            _state.value = SpeechRecognitionState.UNAVAILABLE
            _errorMessage.value = "Offline voice recognition unavailable and device is offline."
            return
        }

        onFinalTranscript = onResult
        _errorMessage.value = null
        _transcript.value = ""

        mainHandler.post {
            runCatching {
                destroyRecognizerLocked()
                bluetoothAudioManager.enableBluetoothVoiceRouting()

                val recognizer = if (onDeviceReady && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                } else {
                    SpeechRecognizer.createSpeechRecognizer(context)
                }
                speechRecognizer = recognizer
                recognizer.setRecognitionListener(listener)

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageCode)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }
                _state.value = SpeechRecognitionState.LISTENING
                recognizer.startListening(intent)
            }.onFailure { err ->
                bluetoothAudioManager.disableBluetoothVoiceRouting()
                destroyRecognizerLocked()
                _state.value = SpeechRecognitionState.ERROR
                _errorMessage.value = err.message ?: "Failed to start microphone recognition."
            }
        }
    }

    fun stopListening() {
        mainHandler.post {
            runCatching { speechRecognizer?.stopListening() }
            destroyRecognizerLocked()
            bluetoothAudioManager.disableBluetoothVoiceRouting()
            if (_state.value == SpeechRecognitionState.LISTENING) {
                _state.value = SpeechRecognitionState.IDLE
            }
        }
    }

    private fun destroyRecognizerLocked() {
        runCatching { speechRecognizer?.destroy() }
        speechRecognizer = null
    }

    private fun hasInternetConnection(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            _state.value = SpeechRecognitionState.LISTENING
        }

        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {
            _state.value = SpeechRecognitionState.PROCESSING
        }

        override fun onError(error: Int) {
            bluetoothAudioManager.disableBluetoothVoiceRouting()
            destroyRecognizerLocked()
            _state.value = SpeechRecognitionState.ERROR
            _errorMessage.value = when (error) {
                SpeechRecognizer.ERROR_NO_MATCH -> "No speech recognized. Please try again."
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Listening timed out."
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission missing."
                SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "Offline speech model unavailable."
                else -> "Speech recognition error (code $error)."
            }
        }

        override fun onResults(results: Bundle?) {
            bluetoothAudioManager.disableBluetoothVoiceRouting()
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            destroyRecognizerLocked()
            _transcript.value = text
            _state.value = SpeechRecognitionState.IDLE
            if (text.isNotBlank()) {
                onFinalTranscript?.invoke(text)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (partial.isNotBlank()) {
                _transcript.value = partial
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }
}
