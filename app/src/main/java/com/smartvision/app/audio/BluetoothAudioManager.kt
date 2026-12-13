package com.smartvision.app.audio

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import com.smartvision.app.domain.models.AudioDeviceStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages Bluetooth earbuds detection, communication device routing, microphone verification,
 * and audio focus. Does not assume every paired Bluetooth audio device exposes a usable mic.
 */
@Singleton
class BluetoothAudioManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val _status = MutableStateFlow(AudioDeviceStatus())
    val status: StateFlow<AudioDeviceStatus> = _status.asStateFlow()

    private var focusRequest: AudioFocusRequest? = null
    private var deviceCallbackRegistered = false

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            refreshAudioDevices()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            refreshAudioDevices()
        }
    }

    init {
        registerCallback()
        refreshAudioDevices()
    }

    private fun registerCallback() {
        if (!deviceCallbackRegistered) {
            audioManager.registerAudioDeviceCallback(deviceCallback, null)
            deviceCallbackRegistered = true
        }
    }

    fun refreshAudioDevices() {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)

        val btOutputs = outputs.filter { isBluetoothAudioType(it.type) }
        val btInputs = inputs.filter { isBluetoothMicType(it.type) }

        val preferredOut = btOutputs.firstOrNull()
        val hasBtOut = preferredOut != null
        val hasBtMic = btInputs.isNotEmpty()
        val hasAnyOut = outputs.isNotEmpty()
        val hasAnyMic = inputs.isNotEmpty()

        val routeLabel = when {
            hasBtOut && hasBtMic -> "Bluetooth Earbuds (${preferredOut?.productName ?: "BT"})"
            hasBtOut -> "BT Audio Out Only (Phone Mic Fallback)"
            else -> "Phone Speaker / Mic"
        }

        val err = when {
            !hasAnyOut -> "No audio output device available"
            !hasBtOut -> "Bluetooth earbuds not connected (using phone speaker)"
            !hasBtMic -> "Connected Bluetooth device has no usable microphone"
            else -> null
        }

        _status.value = _status.value.copy(
            bluetoothConnected = hasBtOut,
            deviceName = preferredOut?.productName?.toString(),
            hasOutputRoute = hasAnyOut,
            hasUsableMicrophone = hasBtMic || hasAnyMic,
            activeRouteLabel = routeLabel,
            errorMessage = err
        )
    }

    @Suppress("DEPRECATION")
    fun enableBluetoothVoiceRouting(): Boolean {
        refreshAudioDevices()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val commDevices = audioManager.availableCommunicationDevices
            val btComm = commDevices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            }
            if (btComm != null) {
                val ok = audioManager.setCommunicationDevice(btComm)
                _status.value = _status.value.copy(scoActive = ok)
                return ok
            }
            return false
        } else {
            val btMic = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
            if (btMic) {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                audioManager.startBluetoothSco()
                audioManager.isBluetoothScoOn = true
                _status.value = _status.value.copy(scoActive = true)
                return true
            }
            return false
        }
    }

    @Suppress("DEPRECATION")
    fun disableBluetoothVoiceRouting() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { audioManager.clearCommunicationDevice() }
        } else {
            runCatching {
                audioManager.isBluetoothScoOn = false
                audioManager.stopBluetoothSco()
                audioManager.mode = AudioManager.MODE_NORMAL
            }
        }
        _status.value = _status.value.copy(scoActive = false)
    }

    fun requestTransientSpeechFocus(): Boolean {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .setAcceptsDelayedFocusGain(false)
            .build()
        focusRequest = req
        return audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    fun abandonFocus() {
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    fun setTtsReady(ready: Boolean) {
        _status.value = _status.value.copy(ttsReady = ready)
    }

    fun adjustVolume(increase: Boolean) {
        val dir = if (increase) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        runCatching {
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI)
        }
    }

    fun openBluetoothSettings(): Boolean = runCatching {
        val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    private fun isBluetoothAudioType(type: Int): Boolean {
        if (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
            return true
        }
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
    }

    private fun isBluetoothMicType(type: Int): Boolean {
        if (type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) return true
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && type == AudioDeviceInfo.TYPE_BLE_HEADSET
    }
}
