# Bluetooth Earbuds & Audio Priority Integration

## Overview
Bluetooth earbuds connect directly to the Android smartphone (not to the ESP32-S3).

## Audio Routing (`BluetoothAudioManager`)
- Uses `AudioManager.getDevices(GET_DEVICES_OUTPUTS / GET_DEVICES_INPUTS)` and `AudioDeviceCallback` to detect A2DP (`TYPE_BLUETOOTH_A2DP`), HFP/SCO (`TYPE_BLUETOOTH_SCO`), and BLE Audio (`TYPE_BLE_HEADSET`) endpoints.
- Uses `AudioManager.setCommunicationDevice(...)` on Android 12+ (API 31+) with `startBluetoothSco()` fallback on API 29–30 when routing microphone input for voice commands.
- Explicitly checks whether a connected Bluetooth device exposes a usable microphone (`GET_DEVICES_INPUTS`), rather than assuming A2DP-only headphones have a mic.
- Announces and displays `Earbuds / Audio Channel Disconnected` if Bluetooth audio drops during active sessions, and pauses silent navigation rather than continuing without audio.

## Text-to-Speech & Priority Arbitration (`AudioPriorityManager`)
- **P0**: Critical proximity warning (< 50 cm) or essential assistance failure (e.g. sensor/audio disconnect)
- **P1**: Important obstacle warning (50–100 cm)
- **P2**: Immediate GPS turn-by-turn navigation instruction
- **P3**: General object awareness (100–200 cm)
- **P4**: Status & informational messages
- Higher-priority events interrupt lower-priority TTS playback (`QUEUE_FLUSH`), enforce configurable per-key cooldowns, discard expired/stale messages, and resume interrupted navigation guidance when safe.
- **Echo Guard**: Speech recognition is muted/paused while TTS is actively speaking to prevent app speech from triggering voice commands.

## On-Device Speech Recognition & Future Languages
- Uses Android `SpeechRecognizer.createOnDeviceSpeechRecognizer(...)` (API 31+) or offline-preferred `RecognizerIntent.EXTRA_PREFER_OFFLINE` without falling back silently to cloud STT.
- Deterministic `VoiceIntentParser` parses English commands (`Start walking assistance`, `Take me to ...`, `Where am I?`, `Repeat instruction`, `Stop navigation`, `Yes`, `No`, `Check device status`, `Check battery`, etc.) and abstracts lexicon tables for future Hindi and Marathi localization.
