package com.smartvision.app.audio

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TextToSpeechManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val bluetoothAudioManager: BluetoothAudioManager
) : TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = null
    private var speechRate: Float = 1.0f
    private var speechPitch: Float = 1.0f

    private val _isReady = MutableStateFlow(false)
    val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val _lastSpokenText = MutableStateFlow("")
    val lastSpokenText: StateFlow<String> = _lastSpokenText.asStateFlow()

    private var onIdleCallback: (() -> Unit)? = null
    private val utteranceCallbacks = java.util.concurrent.ConcurrentHashMap<String, (Boolean) -> Unit>()

    init {
        runCatching {
            tts = TextToSpeech(context, this)
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale.ENGLISH
            tts?.setSpeechRate(speechRate)
            tts?.setPitch(speechPitch)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    _isSpeaking.value = true
                    utteranceId?.let { utteranceCallbacks.remove(it)?.invoke(true) }
                }

                override fun onDone(utteranceId: String?) {
                    utteranceId?.let { utteranceCallbacks.remove(it) }
                    _isSpeaking.value = false
                    bluetoothAudioManager.abandonFocus()
                    onIdleCallback?.invoke()
                }

                @Deprecated("Deprecated in API 21")
                override fun onError(utteranceId: String?) {
                    utteranceId?.let { utteranceCallbacks.remove(it)?.invoke(false) }
                    _isSpeaking.value = false
                    bluetoothAudioManager.abandonFocus()
                    onIdleCallback?.invoke()
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    utteranceId?.let { utteranceCallbacks.remove(it)?.invoke(false) }
                    _isSpeaking.value = false
                    bluetoothAudioManager.abandonFocus()
                    onIdleCallback?.invoke()
                }
            })
            _isReady.value = true
            bluetoothAudioManager.setTtsReady(true)
        } else {
            _isReady.value = false
            bluetoothAudioManager.setTtsReady(false)
            drainPendingCallbacksAsFailed()
        }
    }

    fun setOnIdleListener(listener: () -> Unit) {
        onIdleCallback = listener
    }

    fun setSpeechRate(rate: Float) {
        speechRate = rate.coerceIn(0.6f, 1.8f)
        tts?.setSpeechRate(speechRate)
    }

    fun setSpeechPitch(pitch: Float) {
        speechPitch = pitch.coerceIn(0.7f, 1.5f)
        tts?.setPitch(speechPitch)
    }

    fun speak(
        text: String,
        interrupt: Boolean,
        utteranceId: String? = null,
        onDelivery: ((Boolean) -> Unit)? = null
    ) {
        if (text.isBlank()) {
            onDelivery?.invoke(false)
            return
        }
        _lastSpokenText.value = text
        if (!_isReady.value || tts == null) {
            onDelivery?.invoke(false)
            return
        }
        bluetoothAudioManager.requestTransientSpeechFocus()
        val queueMode = if (interrupt) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        val id = utteranceId ?: UUID.randomUUID().toString()
        if (onDelivery != null) {
            utteranceCallbacks[id] = onDelivery
        }
        val result = tts?.speak(text, queueMode, Bundle(), id)
        if (result == TextToSpeech.ERROR) {
            utteranceCallbacks.remove(id)?.invoke(false)
        }
    }

    private fun drainPendingCallbacksAsFailed() {
        val keys = utteranceCallbacks.keys.toList()
        keys.forEach { key ->
            utteranceCallbacks.remove(key)?.invoke(false)
        }
    }

    fun stop() {
        drainPendingCallbacksAsFailed()
        tts?.stop()
        _isSpeaking.value = false
        bluetoothAudioManager.abandonFocus()
    }

    fun shutdown() {
        tts?.shutdown()
        _isReady.value = false
        _isSpeaking.value = false
    }
}
