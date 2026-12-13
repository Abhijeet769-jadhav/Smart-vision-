package com.smartvision.app.audio

import android.app.ActivityManager
import android.annotation.SuppressLint
import android.content.ComponentCallbacks2
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.smartvision.app.core.permissions.PermissionHelper
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min

enum class WakeWordState(val label: String) {
    STOPPED("Inactive"),
    INITIALIZING("Preparing offline speech models"),
    LISTENING_WAKE_WORD("Listening for \"Hey Smart Glasses\""),
    CAPTURING_COMMAND("Wake phrase heard — listening"),
    PAUSED_FOR_TTS("Paused during voice output"),
    UNAVAILABLE("Offline speech models unavailable"),
    ERROR("Audio error")
}

/**
 * Offline voice frontend powered by sherpa-onnx:
 * - Always-ready Zipformer KWS listening for "Hey Smart Glasses" gated by Silero VAD
 * - Offline Moonshine quantized English ASR for spoken command capture (zero cloud speech calls)
 * - Automatic Bluetooth headset mic routing + TTS acoustic tail echo suppression
 */
@Singleton
class SherpaVoiceEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val bluetoothAudioManager: BluetoothAudioManager,
    private val textToSpeechManager: TextToSpeechManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _wakeState = MutableStateFlow(WakeWordState.STOPPED)
    val wakeState: StateFlow<WakeWordState> = _wakeState.asStateFlow()

    private val _lastWakeTimestampMs = MutableStateFlow(0L)
    val lastWakeTimestampMs: StateFlow<Long> = _lastWakeTimestampMs.asStateFlow()

    private var keywordSpotter: KeywordSpotter? = null
    private var vad: Vad? = null
    private var offlineRecognizer: OfflineRecognizer? = null
    private var wakeModelsPrepared = false
    private var asrModelsPrepared = false

    private var audioLoopJob: Job? = null
    private var lastTtsFinishedAtMs = 0L

    @Volatile
    private var manualCommandModeRequested = false

    private var onCommandTranscript: ((String) -> Unit)? = null
    private var onWakeCallback: (() -> Unit)? = null
    private var onStateCallback: ((String, Boolean) -> Unit)? = null

    fun setListeners(
        onWakeWord: () -> Unit,
        onCommand: (String) -> Unit,
        onFallbackError: (String, Boolean) -> Unit
    ) {
        onWakeCallback = onWakeWord
        onCommandTranscript = onCommand
        onStateCallback = onFallbackError
    }

    /**
     * Lightweight startup initializer for continuous hands-free listening:
     * extracts and loads ONLY Zipformer KWS (~5 MB) and Silero VAD (~0.2 MB).
     * Heavy Moonshine ASR (~44 MB .ort / ~150 MB native RAM) is deferred until a command is captured.
     */
    @Synchronized
    fun ensureWakeInitialized(): Boolean {
        if (wakeModelsPrepared && keywordSpotter != null) {
            return true
        }
        return runCatching {
            val kwsDir = copyAssetDir("sherpa-kws")
            val vadDir = copyAssetDir("sherpa-vad")

            val kwsEncoder = File(kwsDir, "encoder.int8.onnx")
            val kwsDecoder = File(kwsDir, "decoder.onnx")
            val kwsJoiner = File(kwsDir, "joiner.int8.onnx")
            val kwsTokens = File(kwsDir, "tokens.txt")
            val kwsKeywords = File(kwsDir, "keywords.txt")
            val vadModel = File(vadDir, "silero_vad.int8.onnx")

            if (!kwsEncoder.exists() || !kwsDecoder.exists() || !kwsJoiner.exists() || !kwsTokens.exists() || !kwsKeywords.exists()) {
                _wakeState.value = WakeWordState.UNAVAILABLE
                return false
            }

            if (keywordSpotter == null) {
                Log.i(TAG, "Initializing KeywordSpotter...")
                val kwsConfig = KeywordSpotterConfig(
                    featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                    modelConfig = OnlineModelConfig(
                        transducer = OnlineTransducerModelConfig(
                            encoder = kwsEncoder.absolutePath,
                            decoder = kwsDecoder.absolutePath,
                            joiner = kwsJoiner.absolutePath
                        ),
                        tokens = kwsTokens.absolutePath,
                        numThreads = 1,
                        provider = "cpu",
                        modelType = "zipformer2"
                    ),
                    maxActivePaths = 4,
                    keywordsFile = kwsKeywords.absolutePath,
                    keywordsScore = 1.2f,
                    keywordsThreshold = 0.25f,
                    numTrailingBlanks = 2
                )
                keywordSpotter = KeywordSpotter(assetManager = null, config = kwsConfig)
                Log.i(TAG, "KeywordSpotter initialized.")
            }

            if (vad == null && vadModel.exists()) {
                Log.i(TAG, "Initializing Silero VAD...")
                val vadConfig = VadModelConfig(
                    sileroVadModelConfig = SileroVadModelConfig(
                        model = vadModel.absolutePath,
                        threshold = 0.45f,
                        minSilenceDuration = 0.45f,
                        minSpeechDuration = 0.20f,
                        windowSize = VAD_WINDOW_SIZE,
                        maxSpeechDuration = 7.0f
                    ),
                    sampleRate = SAMPLE_RATE,
                    numThreads = 1,
                    provider = "cpu"
                )
                vad = Vad(assetManager = null, config = vadConfig)
                Log.i(TAG, "Silero VAD initialized.")
            }

            wakeModelsPrepared = true
            true
        }.getOrElse { err ->
            Log.e(TAG, "Wake engine initialization failed: ${err.message}", err)
            _wakeState.value = WakeWordState.ERROR
            false
        }
    }

    /**
     * On-demand initializer for offline Moonshine ASR. Kept separate from startup KWS
     * so normal idle monitoring does not hold ~150 MB of ASR ORT buffers in RAM.
     */
    @Synchronized
    fun ensureAsrInitialized(): Boolean {
        if (asrModelsPrepared && offlineRecognizer != null) {
            return true
        }
        return runCatching {
            val asrDir = copyAssetDir("sherpa-asr")
            val asrEncoder = File(asrDir, "encoder_model.ort")
            val asrDecoder = File(asrDir, "decoder_model_merged.ort")
            val asrTokens = File(asrDir, "tokens.txt")

            if (!asrEncoder.exists() || !asrDecoder.exists() || !asrTokens.exists()) {
                return false
            }

            if (offlineRecognizer == null) {
                Log.i(TAG, "Initializing Moonshine OfflineRecognizer on demand...")
                val asrConfig = OfflineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                    modelConfig = OfflineModelConfig(
                        moonshine = OfflineMoonshineModelConfig(
                            encoder = asrEncoder.absolutePath,
                            mergedDecoder = asrDecoder.absolutePath
                        ),
                        tokens = asrTokens.absolutePath,
                        numThreads = if (isLowMemoryDevice()) 1 else 2,
                        provider = "cpu",
                        modelType = "moonshine"
                    ),
                    decodingMethod = "greedy_search"
                )
                offlineRecognizer = OfflineRecognizer(assetManager = null, config = asrConfig)
                Log.i(TAG, "Moonshine OfflineRecognizer initialized.")
            }

            asrModelsPrepared = true
            true
        }.getOrElse { err ->
            Log.e(TAG, "ASR initialization failed: ${err.message}", err)
            false
        }
    }

    fun ensureInitialized(): Boolean = ensureWakeInitialized() && ensureAsrInitialized()

    fun isOfflineModelAssetsBundled(): Boolean = runCatching {
        val kws = context.assets.list("sherpa-kws")?.isNotEmpty() == true
        val asr = context.assets.list("sherpa-asr")?.isNotEmpty() == true
        kws && asr
    }.getOrDefault(false)

    @SuppressLint("MissingPermission")
    fun startHandsFreeLoop() {
        if (audioLoopJob?.isActive == true) return
        if (!PermissionHelper.checkStatus(context).microphoneGranted) {
            _wakeState.value = WakeWordState.ERROR
            return
        }
        if (isVeryLowRamDevice()) {
            Log.w(TAG, "Very low-RAM device detected (<2.5 GB); keeping background KWS dormant until mic tap.")
            _wakeState.value = WakeWordState.STOPPED
            return
        }

        _wakeState.value = WakeWordState.INITIALIZING
        audioLoopJob = scope.launch {
            try {
                // Allow initial Compose/DataStore/TTS frames to settle before loading native ONNX KWS
                delay(1_200L)
                if (!ensureWakeInitialized()) {
                    _wakeState.value = WakeWordState.UNAVAILABLE
                    return@launch
                }

            val kws = keywordSpotter ?: return@launch
            val kwsStream = kws.createStream()
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(SAMPLE_RATE / 4)

            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )

            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { recorder.release() }
                kwsStream.release()
                _wakeState.value = WakeWordState.ERROR
                return@launch
            }

            runCatching { bluetoothAudioManager.enableBluetoothVoiceRouting() }
            recorder.startRecording()
            _wakeState.value = WakeWordState.LISTENING_WAKE_WORD

            val shortChunk = ShortArray(CHUNK_SAMPLES)
            var capturingCommand = false
            val commandBuffer = ArrayList<Float>(SAMPLE_RATE * 6)
            var commandStartedAtMs = 0L
            var silenceMsAccum = 0L

            try {
                while (isActive) {
                    val now = SystemClock.elapsedRealtime()
                    if (textToSpeechManager.isSpeaking.value) {
                        lastTtsFinishedAtMs = now
                        if (_wakeState.value != WakeWordState.PAUSED_FOR_TTS) {
                            _wakeState.value = WakeWordState.PAUSED_FOR_TTS
                        }
                        // Drain mic buffer silently during TTS so echo never enters KWS/ASR
                        recorder.read(shortChunk, 0, shortChunk.size)
                        continue
                    }
                    if (now - lastTtsFinishedAtMs < TTS_TAIL_GUARD_MS) {
                        recorder.read(shortChunk, 0, shortChunk.size)
                        continue
                    }

                    if (manualCommandModeRequested && !capturingCommand) {
                        manualCommandModeRequested = false
                        capturingCommand = true
                        commandBuffer.clear()
                        commandStartedAtMs = now
                        silenceMsAccum = 0L
                        _wakeState.value = WakeWordState.CAPTURING_COMMAND
                    }

                    val read = recorder.read(shortChunk, 0, shortChunk.size)
                    if (read <= 0) {
                        delay(10L)
                        continue
                    }

                    val floats = FloatArray(read) { i -> shortChunk[i] / 32768.0f }

                        if (capturingCommand) {
                            for (sample in floats) commandBuffer.add(sample)
                            val energy = rmsEnergy(floats)
                            silenceMsAccum = if (energy < SILENCE_RMS_THRESHOLD) silenceMsAccum + 64L else 0L

                            val elapsedCmdMs = now - commandStartedAtMs
                            if ((elapsedCmdMs > 700L && silenceMsAccum >= 850L) || elapsedCmdMs >= MAX_COMMAND_MS) {
                                capturingCommand = false
                                val samples = commandBuffer.toFloatArray()
                                commandBuffer.clear()
                                val transcript = transcribeOffline(samples)
                                if (isLowMemoryDevice()) {
                                    releaseAsr()
                                }
                                _wakeState.value = WakeWordState.LISTENING_WAKE_WORD
                                if (transcript.isNotBlank()) {
                                    onCommandTranscript?.invoke(transcript)
                                } else {
                                    onStateCallback?.invoke("Did not catch command.", false)
                                }
                            }
                            continue
                        }

                        if (_wakeState.value != WakeWordState.LISTENING_WAKE_WORD) {
                            _wakeState.value = WakeWordState.LISTENING_WAKE_WORD
                        }

                        // Gate with VAD / energy before feeding KWS stream
                        val speechLikely = checkVadSpeech(floats) ?: (rmsEnergy(floats) >= SILENCE_RMS_THRESHOLD)

                        if (speechLikely) {
                            kwsStream.acceptWaveform(floats, SAMPLE_RATE)
                            while (kws.isReady(kwsStream)) {
                                kws.decode(kwsStream)
                                val kw = kws.getResult(kwsStream).keyword.trim()
                                if (kw.isNotEmpty()) {
                                    _lastWakeTimestampMs.value = SystemClock.elapsedRealtime()
                                    kws.reset(kwsStream)
                                    vad?.reset()
                                    capturingCommand = true
                                    commandBuffer.clear()
                                    commandStartedAtMs = SystemClock.elapsedRealtime()
                                    silenceMsAccum = 0L
                                    _wakeState.value = WakeWordState.CAPTURING_COMMAND
                                    onWakeCallback?.invoke()
                                    break
                                }
                            }
                        }
                    }
                } finally {
                    runCatching { recorder.stop() }
                    runCatching { recorder.release() }
                    runCatching { kwsStream.release() }
                    runCatching { bluetoothAudioManager.disableBluetoothVoiceRouting() }
                    _wakeState.value = WakeWordState.STOPPED
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Hands-free wake loop terminated: ${t.message}", t)
                _wakeState.value = WakeWordState.ERROR
            }
        }
    }

    fun triggerCommandCaptureFromWakeLoop(): Boolean {
        if (audioLoopJob?.isActive == true) {
            manualCommandModeRequested = true
            return true
        }
        return false
    }

    @SuppressLint("MissingPermission")
    fun captureSingleCommandOffline(onTranscript: (String) -> Unit, onFailure: (String) -> Unit) {
        if (triggerCommandCaptureFromWakeLoop()) {
            onCommandTranscript = onTranscript
            return
        }
        if (!PermissionHelper.checkStatus(context).microphoneGranted) {
            onFailure("Microphone permission required for voice commands.")
            return
        }

        scope.launch {
            if (!ensureAsrInitialized()) {
                onFailure("Offline speech recognizer assets unavailable.")
                return@launch
            }
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(SAMPLE_RATE / 4)

            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { recorder.release() }
                onFailure("Microphone unavailable.")
                return@launch
            }

            runCatching { bluetoothAudioManager.enableBluetoothVoiceRouting() }
            recorder.startRecording()
            _wakeState.value = WakeWordState.CAPTURING_COMMAND

            val chunk = ShortArray(CHUNK_SAMPLES)
            val collected = ArrayList<Float>(SAMPLE_RATE * 5)
            val startMs = SystemClock.elapsedRealtime()
            var silenceMs = 0L
            try {
                while (isActive) {
                    val read = recorder.read(chunk, 0, chunk.size)
                    if (read <= 0) break
                    val floats = FloatArray(read) { i -> chunk[i] / 32768.0f }
                    for (f in floats) collected.add(f)
                    val rms = rmsEnergy(floats)
                    silenceMs = if (rms < SILENCE_RMS_THRESHOLD) silenceMs + 64L else 0L
                    val elapsed = SystemClock.elapsedRealtime() - startMs
                    if ((elapsed > 750L && silenceMs >= 850L) || elapsed >= MAX_COMMAND_MS) {
                        break
                    }
                }
            } finally {
                runCatching { recorder.stop() }
                runCatching { recorder.release() }
                bluetoothAudioManager.disableBluetoothVoiceRouting()
                _wakeState.value = WakeWordState.STOPPED
            }

            val text = transcribeOffline(collected.toFloatArray())
            if (isLowMemoryDevice()) {
                releaseAsr()
            }
            if (text.isNotBlank()) onTranscript(text) else onFailure("No speech recognized offline.")
        }
    }

    fun stopHandsFreeLoop() {
        audioLoopJob?.cancel()
        audioLoopJob = null
        _wakeState.value = WakeWordState.STOPPED
    }

    fun transcribeOffline(pcmSamples: FloatArray): String {
        if (pcmSamples.size < SAMPLE_RATE / 5) return ""
        if (!ensureAsrInitialized()) return ""
        val rec = offlineRecognizer ?: return ""
        val stream = rec.createStream()
        return try {
            stream.acceptWaveform(pcmSamples, SAMPLE_RATE)
            rec.decode(stream)
            rec.getResult(stream).text.trim()
        } catch (_: Throwable) {
            ""
        } finally {
            runCatching { stream.release() }
        }
    }

    @Synchronized
    fun releaseAsr() {
        runCatching { offlineRecognizer?.release() }
        offlineRecognizer = null
        asrModelsPrepared = false
    }

    fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE) {
            releaseAsr()
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            release()
        }
    }

    @Synchronized
    fun release() {
        stopHandsFreeLoop()
        runCatching { keywordSpotter?.release() }
        runCatching { vad?.release() }
        runCatching { offlineRecognizer?.release() }
        keywordSpotter = null
        vad = null
        offlineRecognizer = null
        wakeModelsPrepared = false
        asrModelsPrepared = false
    }

    private fun checkVadSpeech(floats: FloatArray): Boolean? {
        val v = vad ?: return null
        return runCatching {
            var offset = 0
            while (offset + VAD_WINDOW_SIZE <= floats.size) {
                v.acceptWaveform(floats.copyOfRange(offset, offset + VAD_WINDOW_SIZE))
                offset += VAD_WINDOW_SIZE
            }
            v.isSpeechDetected()
        }.getOrNull()
    }

    private fun isLowMemoryDevice(): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        if (am.isLowRamDevice) return true
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return info.totalMem < 4_200L * 1024L * 1024L
    }

    private fun isVeryLowRamDevice(): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        if (am.isLowRamDevice) return true
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        // Below ~2.5 GB total RAM (e.g. 2 GB emulators / Go devices), avoid permanent background ONNX KWS
        return info.totalMem < 2_500L * 1024L * 1024L
    }

    private fun copyAssetDir(assetFolder: String): File {
        val targetDir = File(context.filesDir, "sherpa_models/$assetFolder")
        if (!targetDir.exists()) targetDir.mkdirs()
        val entries = context.assets.list(assetFolder).orEmpty()
        for (name in entries) {
            val outFile = File(targetDir, name)
            val expectedLen = runCatching { context.assets.openFd("$assetFolder/$name").use { it.length } }.getOrDefault(-1L)
            if (!outFile.exists() || (expectedLen > 0L && outFile.length() != expectedLen)) {
                context.assets.open("$assetFolder/$name").use { input ->
                    outFile.outputStream().use { output -> input.copyTo(output) }
                }
            }
        }
        return targetDir
    }

    private fun rmsEnergy(samples: FloatArray): Float {
        if (samples.isEmpty()) return 0f
        var sumSq = 0.0
        for (i in samples.indices) {
            val s = samples[i]
            sumSq += s * s
        }
        return kotlin.math.sqrt(sumSq / min(samples.size, samples.size)).toFloat()
    }

    companion object {
        private const val TAG = "SherpaVoiceEngine"
        private const val SAMPLE_RATE = 16_000
        private const val VAD_WINDOW_SIZE = 512
        private const val CHUNK_SAMPLES = 1024 // ~64ms at 16 kHz (2 x 512 VAD windows)
        private const val TTS_TAIL_GUARD_MS = 280L
        private const val MAX_COMMAND_MS = 5_500L
        private const val SILENCE_RMS_THRESHOLD = 0.012f
    }
}
