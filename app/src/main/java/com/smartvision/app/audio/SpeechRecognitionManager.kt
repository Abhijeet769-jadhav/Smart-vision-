package com.smartvision.app.audio

import android.content.Context
import android.content.Intent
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
 * Primary offline speech recognition manager:
 * - Uses bundled sherpa-onnx Moonshine quantized offline recognizer (+ Silero VAD) first
 * - Falls back gracefully to Android on-device SpeechRecognizer for platform compatibility
 * - Stops TTS before opening mic (echo prevention)
 */
@Singleton
class SpeechRecognitionManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val bluetoothAudioManager: BluetoothAudioManager,
    private val textToSpeechManager: TextToSpeechManager,
    private val sherpaVoiceEngine: SherpaVoiceEngine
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

    fun isOnDeviceRecognitionAvailable(): Boolean {
        if (sherpaVoiceEngine.isOfflineModelAssetsBundled()) return true
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context) ||
                SpeechRecognizer.isRecognitionAvailable(context)
        } else {
            SpeechRecognizer.isRecognitionAvailable(context)
        }
    }

    fun startListening(languageCode: String = "en-US", onResult: (String) -> Unit) {
        if (!PermissionHelper.checkStatus(context).microphoneGranted) {
            _state.value = SpeechRecognitionState.ERROR
            _errorMessage.value = "Microphone permission is required for voice commands."
            return
        }
        if (textToSpeechManager.isSpeaking.value) {
            textToSpeechManager.stop()
        }

        onFinalTranscript = onResult
        _errorMessage.value = null
        _transcript.value = ""

        // Prefer offline sherpa-onnx Moonshine ASR + VAD when bundled
        if (languageCode.startsWith("en", ignoreCase = true) && sherpaVoiceEngine.isOfflineModelAssetsBundled()) {
            _state.value = SpeechRecognitionState.LISTENING
            sherpaVoiceEngine.captureSingleCommandOffline(
                onTranscript = { text ->
                    _transcript.value = text
                    _state.value = SpeechRecognitionState.IDLE
                    onResult(text)
                },
                onFailure = { err ->
                    // Fall back to Android on-device recognizer if Android platform service exists
                    if (isAndroidPlatformRecognizerAvailable()) {
                        startAndroidPlatformRecognizer(languageCode)
                    } else {
                        _state.value = SpeechRecognitionState.ERROR
                        _errorMessage.value = err
                    }
                }
            )
            return
        }

        startAndroidPlatformRecognizer(languageCode)
    }

    private fun isAndroidPlatformRecognizerAvailable(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context) ||
                SpeechRecognizer.isRecognitionAvailable(context)
        } else {
            SpeechRecognizer.isRecognitionAvailable(context)
        }

    private fun startAndroidPlatformRecognizer(languageCode: String) {
        mainHandler.post {
            if (!isAndroidPlatformRecognizerAvailable()) {
                _state.value = SpeechRecognitionState.UNAVAILABLE
                _errorMessage.value = "Offline speech recognition is unavailable on this device."
                return@post
            }

            bluetoothAudioManager.enableBluetoothVoiceRouting()

            speechRecognizer?.destroy()
            speechRecognizer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
            ) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } else {
                SpeechRecognizer.createSpeechRecognizer(context)
            }

            speechRecognizer?.setRecognitionListener(listener)

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageCode)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            _state.value = SpeechRecognitionState.LISTENING
            speechRecognizer?.startListening(intent)
        }
    }

    fun stopListening() {
        mainHandler.post {
            speechRecognizer?.stopListening()
            bluetoothAudioManager.disableBluetoothVoiceRouting()
            if (_state.value == SpeechRecognitionState.LISTENING) {
                _state.value = SpeechRecognitionState.IDLE
            }
        }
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
            _state.value = SpeechRecognitionState.ERROR
            _errorMessage.value = when (error) {
                SpeechRecognizer.ERROR_NO_MATCH -> "No speech recognized. Please try again."
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Listening timed out."
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission missing."
                SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "Offline speech model unavailable for language."
                else -> "Speech recognition error (code $error)."
            }
        }

        override fun onResults(results: Bundle?) {
            bluetoothAudioManager.disableBluetoothVoiceRouting()
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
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
