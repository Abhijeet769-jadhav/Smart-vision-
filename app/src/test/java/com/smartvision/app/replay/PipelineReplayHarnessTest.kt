package com.smartvision.app.replay

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.smartvision.app.ai.DetectionPostprocessor
import com.smartvision.app.ai.LetterboxTransform
import com.smartvision.app.ai.ObstacleAnalyzer
import com.smartvision.app.ai.tracking.ByteTracker
import com.smartvision.app.audio.AudioPriorityManager
import com.smartvision.app.audio.BluetoothAudioManager
import com.smartvision.app.audio.TextToSpeechManager
import com.smartvision.app.connectivity.TofProcessor
import com.smartvision.app.core.config.CameraToTofCalibration
import com.smartvision.app.core.config.DistanceThresholdsCm
import com.smartvision.app.core.config.WarningVerbosity
import com.smartvision.app.domain.models.AcquisitionFreshness
import com.smartvision.app.domain.models.AudioPriority
import com.smartvision.app.domain.models.DataProvenance
import com.smartvision.app.domain.models.GuidanceEvent
import com.smartvision.app.domain.models.ImuSample
import com.smartvision.app.domain.models.TofFrame
import com.smartvision.app.guidance.HazardStateMachine
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

/**
 * JVM/Robolectric replay harness executing the ACTUAL SmartVision production Kotlin classes:
 *   DetectionPostprocessor -> ByteTracker -> TofProcessor -> ObstacleAnalyzer (+ shadow 2D)
 *   -> HazardStateMachine -> AudioPriorityManager
 *
 * Strictly isolated in `src/test/` (never bundled into debug/release APKs).
 * Skipped automatically during normal `:app:testDebugUnitTest` unless `-Dsv.replay.job=<path>` is passed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class PipelineReplayHarnessTest {

    @Test
    fun executeReplayBatch() {
        val jobPath = System.getProperty("sv.replay.job") ?: System.getenv("SV_REPLAY_JOB")
        Assume.assumeTrue("Skipping replay harness (no sv.replay.job / SV_REPLAY_JOB)", !jobPath.isNullOrBlank())

        val jobFile = File(jobPath!!)
        require(jobFile.exists()) { "Replay job file not found: $jobPath" }
        val job = JSONObject(jobFile.readText())
        val labelsFile = File(job.getString("labels_path"))
        require(labelsFile.exists()) { "coco_labels.txt not found: ${labelsFile.absolutePath}" }
        val labels = labelsFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }

        val runs = job.getJSONArray("runs")
        val context = ApplicationProvider.getApplicationContext<Context>()

        for (i in 0 until runs.length()) {
            val run = runs.getJSONObject(i)
            runSingleConfig(run, labels, context)
        }
    }

    private fun runSingleConfig(run: JSONObject, labels: List<String>, context: Context) {
        val configId = run.getString("config_id")
        val inputPath = File(run.getString("input_jsonl"))
        val outputPath = File(run.getString("output_jsonl"))
        val mode = run.getString("mode") // "VIDEO_ONLY" or "EXTERNAL_PROXY_DEPTH"
        val useProxyDepth = mode == "EXTERNAL_PROXY_DEPTH"
        val confThreshold = run.optDouble("conf_threshold", 0.45).toFloat()
        val trackerLow = run.optDouble("tracker_low", 0.20).toFloat()
        val trackerIou = run.optDouble("tracker_iou", 0.25).toFloat()
        val trackerMaxLost = run.optInt("tracker_max_lost", 10)
        val matchWindowMs = run.optLong("match_window_ms", 4_000L)
        val jitterBandMm = run.optInt("distance_jitter_band_mm", 350)
        val clearFramesReq = run.optInt("clear_frames_required", 3)
        val persistCritMs = run.optLong("persistent_critical_interval_ms", 3_000L)
        val alertCooldownMs = run.optLong("alert_cooldown_ms", 2_500L)
        val critCooldownMs = run.optLong("critical_cooldown_ms", 1_200L)
        val verbosity = if (run.optString("verbosity", "CONCISE") == "DETAILED") {
            WarningVerbosity.DETAILED
        } else {
            WarningVerbosity.CONCISE
        }
        val evalShadow = run.optBoolean("eval_shadow", true)

        outputPath.parentFile?.mkdirs()

        val postprocessor = DetectionPostprocessor()
        val btAudio = BluetoothAudioManager(context)
        val tts = TextToSpeechManager(context, btAudio)
        val audioMgr = AudioPriorityManager(tts).apply {
            defaultCooldownMs = alertCooldownMs
            criticalCooldownMs = critCooldownMs
            setSessionGeneration(1L)
        }

        val thresholds = DistanceThresholdsCm() // Exact production baseline defaults (50 / 100 / 200 cm)
        val calibration = CameraToTofCalibration() // Exact uncalibrated baseline

        var currentSessionId = ""
        var byteTracker = ByteTracker(
            highScoreThreshold = maxOf(0.45f, confThreshold),
            lowScoreThreshold = trackerLow,
            matchIouThreshold = trackerIou,
            maxLostFrames = trackerMaxLost
        )
        var tofProcessor = TofProcessor()
        var obstacleAnalyzer = ObstacleAnalyzer()
        var hazardSm = HazardStateMachine(
            matchWindowMs = matchWindowMs,
            distanceJitterBandMm = jitterBandMm,
            clearFramesRequired = clearFramesReq,
            persistentCriticalIntervalMs = persistCritMs
        )
        var frameSeq = 0L
        var totalFrames = 0

        val writer = outputPath.bufferedWriter()
        try {
            inputPath.forEachLine { line ->
                if (line.isBlank()) return@forEachLine
                val rec = JSONObject(line)
                val sid = rec.getString("session_id")
                val officialSplit = rec.optString("official_split", "train")
                require(officialSplit != "test" && officialSplit != "sealed") {
                    "Split isolation violated for session $sid (split=$officialSplit)"
                }

                if (sid != currentSessionId) {
                    currentSessionId = sid
                    byteTracker = ByteTracker(
                        highScoreThreshold = maxOf(0.45f, confThreshold),
                        lowScoreThreshold = trackerLow,
                        matchIouThreshold = trackerIou,
                        maxLostFrames = trackerMaxLost
                    )
                    tofProcessor = TofProcessor()
                    obstacleAnalyzer = ObstacleAnalyzer()
                    hazardSm = HazardStateMachine(
                        matchWindowMs = matchWindowMs,
                        distanceJitterBandMm = jitterBandMm,
                        clearFramesRequired = clearFramesReq,
                        persistentCriticalIntervalMs = persistCritMs
                    )
                    audioMgr.clearAll()
                    frameSeq = 0L
                }

                frameSeq++
                totalFrames++
                val tsMs = rec.getLong("timestamp_ms")
                val tfObj = rec.getJSONObject("transform")
                val transform = LetterboxTransform(
                    inputSize = tfObj.getInt("input_size"),
                    scale = tfObj.getDouble("scale").toFloat(),
                    padX = tfObj.getDouble("pad_x").toFloat(),
                    padY = tfObj.getDouble("pad_y").toFloat(),
                    sourceWidth = tfObj.getInt("source_width"),
                    sourceHeight = tfObj.getInt("source_height")
                )

                val rawArr = rec.getJSONArray("raw_rows")
                val tensorRows = Array(rawArr.length()) { r ->
                    val row = rawArr.getJSONArray(r)
                    FloatArray(6) { c -> row.getDouble(c).toFloat() }
                }

                val t0Ns = System.nanoTime()

                // 1. REAL DetectionPostprocessor (matching SensorFusionEngine trackerFloor)
                val trackerFloor = minOf(0.22f, confThreshold)
                val decoded = postprocessor.decodeYoloOutput(
                    outputTensor = tensorRows,
                    transposedChannelsFirst = false,
                    labels = labels,
                    transform = transform,
                    confidenceThreshold = trackerFloor,
                    maxDetections = 30,
                    timestampElapsedMs = tsMs,
                    horizontalOffsetFraction = calibration.horizontalOffsetFraction
                )

                // 2. REAL ByteTracker (matching SensorFusionEngine filter rule)
                val tracked = byteTracker.update(decoded, tsMs)
                    .filter { it.confidence >= confThreshold || it.trackId != null }

                // 3. REAL TofProcessor (strictly ONLY in EXTERNAL_PROXY_DEPTH mode)
                var tofFrame: TofFrame? = null
                val tofSummary = if (useProxyDepth) {
                    val zonesJson = rec.getJSONArray("tof_8x8_mm_proxy")
                    val dists = IntArray(64) { idx -> zonesJson.getInt(idx) }
                    val flags = IntArray(64) { idx ->
                        if (dists[idx] in TofFrame.MIN_VALID_MM..TofFrame.MAX_VALID_MM) {
                            TofFrame.VALIDITY_UNKNOWN
                        } else {
                            0
                        }
                    }
                    tofFrame = TofFrame(
                        sequence = frameSeq,
                        deviceTimestampMs = tsMs,
                        receivedAtElapsedMs = tsMs,
                        distancesMm = dists,
                        validityFlags = flags,
                        provenance = DataProvenance.UNAVAILABLE, // Tagged explicitly as proxy in JSONL
                        hasPerZoneStatus = false,
                        acquisitionFreshness = AcquisitionFreshness.CONFIRMED_FRESH
                    )
                    tofProcessor.summarize(
                        frame = tofFrame,
                        mapping = calibration.zoneMapping,
                        nowElapsedMs = tsMs
                    )
                } else {
                    null
                }

                val imuSample = if (useProxyDepth) {
                    ImuSample(
                        sequence = frameSeq,
                        deviceTimestampMs = tsMs,
                        receivedAtElapsedMs = tsMs,
                        accelX = 0f, accelY = 0f, accelZ = 9.81f,
                        gyroX = 0f, gyroY = 0f,
                        gyroZ = rec.optDouble("gyro_z_proxy_dps", 0.0).toFloat(),
                        provenance = DataProvenance.UNAVAILABLE
                    )
                } else {
                    null
                }

                // 4. REAL ObstacleAnalyzer
                val (associated, hazard) = obstacleAnalyzer.associateAndAnalyze(
                    detections = tracked,
                    tofSummary = tofSummary,
                    imuSample = imuSample,
                    thresholdsCm = thresholds,
                    cameraProvenance = DataProvenance.UNAVAILABLE,
                    verbosity = verbosity,
                    calibration = calibration,
                    frameTimestampElapsedMs = tsMs,
                    nowElapsedMs = tsMs
                )

                val shadowRes = if (evalShadow && useProxyDepth) {
                    obstacleAnalyzer.evaluateCalibratedShadow(tracked, tofFrame, calibration, tsMs)
                } else null

                // 5. REAL HazardStateMachine
                val tofFresh = tofSummary?.isFresh == true
                val outcome = hazardSm.evaluate(hazard, tsMs, tofIsFresh = tofFresh)

                // 6. REAL AudioPriorityManager
                var audioEmitted = false
                var audioStatus = "NONE"
                var audioMessage: String? = null
                if (outcome != null && hazard != null) {
                    if (outcome.shouldSpeak) {
                        val evt = GuidanceEvent(
                            id = UUID.randomUUID().toString(),
                            dedupKey = "hazard_${outcome.hazardId}_${hazard.riskLevel.name}",
                            message = outcome.spokenMessage,
                            priority = outcome.priority,
                            createdAtElapsedMs = tsMs,
                            expiresAfterMs = if (outcome.priority == AudioPriority.P0_CRITICAL) 2_500L else 3_500L,
                            interruptLowerPriority = outcome.priority.level <= AudioPriority.P1_OBSTACLE_WARNING.level,
                            sessionGeneration = 1L,
                            hazardId = outcome.hazardId,
                            validityCheck = { outcome.hazardId in hazardSm.activeHazardIds() }
                        )
                        audioEmitted = audioMgr.submit(evt, nowElapsedMs = tsMs)
                        audioStatus = if (audioEmitted) "DISPATCHED" else "COOLDOWN_OR_DEDUP"
                        if (audioEmitted) audioMessage = outcome.spokenMessage
                    } else {
                        audioStatus = "SUPPRESSED:${outcome.suppressionReason ?: "policy"}"
                    }
                }

                val pipeMs = (System.nanoTime() - t0Ns) / 1_000_000.0

                // Serialize frame trace
                val detArr = JSONArray()
                for (d in associated) {
                    val b = d.boundingBoxNormalized
                    detArr.put(
                        JSONObject()
                            .put("label", d.label)
                            .put("conf", round4(d.confidence))
                            .put("box", JSONArray(listOf(round4(b.left), round4(b.top), round4(b.right), round4(b.bottom))))
                            .put("direction", d.direction.name)
                            .put("track_id", d.trackId ?: JSONObject.NULL)
                            .put("expansion_rate", round4(d.boxExpansionRatePerSec))
                            .put("dist_mm", d.associatedDistanceMm ?: JSONObject.NULL)
                            .put("dist_certain", d.distanceCertain)
                            .put("range_conf", round4(d.rangeConfidence))
                            .put("range_quality", d.rangeQualityLabel)
                            .put("ttc_sec", d.timeToCollisionSec?.let { round4(it) } ?: JSONObject.NULL)
                    )
                }

                val outObj = JSONObject()
                    .put("config_id", configId)
                    .put("session_id", sid)
                    .put("dev_partition", rec.optString("dev_partition", "dev_tune"))
                    .put("official_split", officialSplit)
                    .put("mode", mode)
                    .put("frame_idx", rec.getInt("frame_idx"))
                    .put("frame_file", rec.getString("frame_file"))
                    .put("timestamp_ms", tsMs)
                    .put("resolution", rec.getInt("resolution"))
                    .put("low_light_mode", rec.optString("low_light_mode", "none"))
                    .put("mean_luma", rec.optDouble("mean_luma", 0.0))
                    .put("inference_ms_desktop", rec.optDouble("inference_ms_desktop", 0.0))
                    .put("pipeline_ms_jvm", Math.round(pipeMs * 100.0) / 100.0)
                    .put("detections", detArr)
                    .put("active_track_count", byteTracker.activeTrackCount())

                if (tofSummary != null) {
                    outObj.put(
                        "tof_summary",
                        JSONObject()
                            .put("min_mm", tofSummary.minDistanceMm ?: JSONObject.NULL)
                            .put("left_mm", tofSummary.leftMinMm ?: JSONObject.NULL)
                            .put("centre_mm", tofSummary.centreMinMm ?: JSONObject.NULL)
                            .put("right_mm", tofSummary.rightMinMm ?: JSONObject.NULL)
                            .put("valid_zones", tofSummary.validZoneCount)
                            .put("spike_rejected", tofSummary.spikeRejected)
                            .put("max_closing_mps", round4(tofSummary.maxClosingSpeedMps))
                            .put("min_ttc_sec", tofSummary.minTimeToCollisionSec?.let { round4(it) } ?: JSONObject.NULL)
                            .put("source", "EXTERNAL_PROXY_STEREO_DEPTH")
                    )
                } else {
                    outObj.put("tof_summary", JSONObject.NULL)
                }

                if (shadowRes != null) {
                    outObj.put("shadow_matched", shadowRes.first.count { it.distanceCertain })
                    outObj.put("shadow_note", shadowRes.second)
                }

                if (hazard != null) {
                    outObj.put(
                        "hazard",
                        JSONObject()
                            .put("risk_level", hazard.riskLevel.name)
                            .put("direction", hazard.direction?.name ?: JSONObject.NULL)
                            .put("object_label", hazard.objectLabel ?: JSONObject.NULL)
                            .put("distance_mm", hazard.distanceMm ?: JSONObject.NULL)
                            .put("distance_reliable", hazard.distanceReliable)
                            .put("spoken_message", hazard.spokenMessage)
                            .put("priority", hazard.priority.name)
                            .put("association_reason", hazard.associationReason)
                            .put("corridor_relevant", hazard.isCorridorRelevant)
                            .put("suppressed_candidates", JSONArray(hazard.suppressedCandidates))
                    )
                } else {
                    outObj.put("hazard", JSONObject.NULL)
                }

                if (outcome != null) {
                    outObj.put(
                        "decision",
                        JSONObject()
                            .put("hazard_id", outcome.hazardId)
                            .put("lifecycle", outcome.lifecycle.name)
                            .put("should_speak", outcome.shouldSpeak)
                            .put("suppression_reason", outcome.suppressionReason ?: JSONObject.NULL)
                            .put("spoken_message", outcome.spokenMessage)
                            .put("priority", outcome.priority.name)
                    )
                } else {
                    outObj.put("decision", JSONObject.NULL)
                }

                outObj.put("audio_emitted", audioEmitted)
                outObj.put("audio_status", audioStatus)
                outObj.put("audio_message", audioMessage ?: JSONObject.NULL)

                writer.write(outObj.toString())
                writer.newLine()
            }
        } finally {
            writer.close()
        }
        println("[REPLAY OK] $configId ($mode): $totalFrames frames -> ${outputPath.absolutePath}")
    }

    private fun round4(v: Float): Double = Math.round(v * 10000.0) / 10000.0
}
