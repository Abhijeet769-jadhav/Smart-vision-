package com.smartvision.app.guidance

import android.os.SystemClock
import com.smartvision.fusion.ContextReview
import com.smartvision.fusion.ContextReview.Action
import com.smartvision.fusion.ContextReview.Frame
import com.smartvision.fusion.ContextReview.Limits
import com.smartvision.fusion.ContextReview.Path
import com.smartvision.fusion.ContextReview.Review
import com.smartvision.fusion.ContextReview.Track
import com.smartvision.fusion.ContextReview.Trend
import com.smartvision.fusion.WalkingFusion
import com.smartvision.fusion.WalkingFusion.Config
import com.smartvision.fusion.WalkingFusion.Decision
import com.smartvision.fusion.WalkingFusion.Imu
import com.smartvision.fusion.WalkingFusion.Policy
import com.smartvision.fusion.WalkingFusion.Risk
import com.smartvision.fusion.WalkingFusion.Scan
import com.smartvision.fusion.WalkingFusion.Side
import com.smartvision.fusion.WalkingFusion.State
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.ArrayDeque

/**
 * Immutable snapshot of one [ContextReview.Finding] with non-finite speeds normalized to null
 * so diagnostic JSON export never emits NaN/Infinity.
 */
data class ContextFindingSnapshot(
    val trackId: Long,
    val zone: Int,
    val samples: Int,
    val trend: String,
    val path: String,
    val action: String,
    val reason: String,
    val closingMmPerSecond: Double?
) {
    fun closingSpeedDisplay(): String =
        closingMmPerSecond?.let { "%.0f mm/s".format(it) } ?: "UNKNOWN"
}

/**
 * Immutable history record of a single silent [ContextReview] evaluation.
 */
data class ContextReviewEntry(
    val timestampElapsedMs: Long,
    val proposal: String,
    val reason: String,
    val trackId: Long?,
    val zone: Int?,
    val samples: Int?,
    val trend: String?,
    val path: String?,
    val closingMmPerSecond: Double?,
    val sourceFreshness: String,
    val liveBaselineRisk: String,
    val liveAudioEventId: String?,
    val queueAgeMs: Long,
    val processingMs: Long,
    val isSyntheticReplay: Boolean,
    val findings: List<ContextFindingSnapshot> = emptyList()
)

/**
 * Read-only engineering view of the silent contextual decision engine exposed in the Test tab
 * and diagnostic export. Contains zero audio dispatch or steering hooks.
 */
data class ContextReviewSnapshot(
    val mode: String = MODE_SILENT_COMPARISON,
    val status: String = STATUS_STOPPED,
    val calibrationVerified: Boolean = false,
    val missingFields: List<String> = ContextReviewCoordinator.MISSING_CALIBRATION_FIELDS,
    val proposal: String = Action.KEEP.name,
    val reason: String = "STOPPED",
    val trackId: Long? = null,
    val zone: Int? = null,
    val samples: Int? = null,
    val trend: String? = null,
    val path: String? = null,
    val closingMmPerSecond: Double? = null,
    val sourceFreshness: String = "UNAVAILABLE",
    val liveBaselineRisk: String = Risk.NONE.name,
    val liveAudioEventId: String? = null,
    val queueDrops: Long = 0L,
    val queueAgeMs: Long = 0L,
    val processingMs: Long = 0L,
    val episodeCount: Int = 0,
    val isSyntheticReplay: Boolean = false,
    val timestampSource: String = "ANDROID_RECEIVE_ONLY",
    val confidenceLevel: String = "UNAVAILABLE",
    val androidResponseSequence: Long = 0L,
    val lastError: String? = null,
    val findings: List<ContextFindingSnapshot> = emptyList(),
    val recentEntries: List<ContextReviewEntry> = emptyList(),
    val syntheticCheckSummary: String? = null,
    val syntheticCheckEntries: List<ContextReviewEntry> = emptyList()
) {
    fun closingSpeedDisplay(): String =
        closingMmPerSecond?.let { "%.0f mm/s".format(it) } ?: "UNKNOWN"

    companion object {
        const val MODE_SILENT_COMPARISON = "SILENT_COMPARISON"
        const val STATUS_STOPPED = "STOPPED"
        const val STATUS_CALIBRATION_REQUIRED = "CALIBRATION_REQUIRED"
        const val STATUS_ACTIVE_SHADOW = "ACTIVE_SHADOW"
        const val STATUS_ERROR = "ERROR"
    }
}

/**
 * Serial, bounded, silent companion coordinator around [ContextReview].
 *
 * Guarantees:
 * - Strictly downstream of [WalkingFusion]; NEVER calls TTS, suppresses live warnings, or steers.
 * - Bounded queue ([MAX_QUEUE_DEPTH]) drops oldest items on overflow, increments [ContextReviewSnapshot.queueDrops],
 *   and calls [ContextReview.reset] before the next accepted pair so stale history never leaks forward.
 * - One [ContextReview] per walking session; calling [stop] permanently retires that instance.
 * - Without traceable physical [Limits] and a calibrated [Frame], live mode reports
 *   [ContextReviewSnapshot.STATUS_CALIBRATION_REQUIRED] with [MISSING_CALIBRATION_FIELDS] and never
 *   invents distances, velocities, or path relevance.
 * - All exceptions are contained so failures never interrupt live sensors, detector, or audio.
 */
class ContextReviewCoordinator(
    private val parentScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val limitsProvider: () -> Limits? = { null },
    private val frameProvider: (Decision, Scan?, Long, Long) -> Frame? = { _, _, _, _ -> null },
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val maxQueueDepth: Int = MAX_QUEUE_DEPTH,
    private val onEntryRecorded: ((ContextReviewEntry) -> Unit)? = null
) {
    private data class QueuedObservation(
        val sessionGen: Long,
        val decision: Decision,
        val scan: Scan?,
        val requestMs: Long,
        val readyMs: Long,
        val enqueuedAtMs: Long,
        val liveAudioEventId: String?,
        val androidSeq: Long
    )

    private val lock = Any()
    private val queue = ArrayDeque<QueuedObservation>()
    private var wakeSignal: Channel<Unit>? = null
    private var consumerJob: Job? = null

    private var activeSessionGen: Long = -1L
    private var sessionStopped: Boolean = true
    private var reviewer: ContextReview? = null
    private var needsResetBeforeNext: Boolean = false
    private var queueDrops: Long = 0L
    private var episodeCount: Int = 0
    private var localAndroidSeq: Long = 0L
    private var lastProposal: String = Action.KEEP.name
    private val recentEntries = ArrayDeque<ContextReviewEntry>()

    private val _snapshot = MutableStateFlow(ContextReviewSnapshot())
    val snapshot: StateFlow<ContextReviewSnapshot> = _snapshot.asStateFlow()

    init {
        require(maxQueueDepth >= 1) { "maxQueueDepth must be >= 1" }
    }

    /**
     * Begins a brand-new silent review session. Never revives a previously stopped [ContextReview].
     */
    fun startSession(sessionGen: Long) {
        val limits = runCatching { limitsProvider() }.getOrNull()
        val newSignal = Channel<Unit>(Channel.CONFLATED)
        synchronized(lock) {
            stopLocked(emitStoppedSnapshot = false)
            activeSessionGen = sessionGen
            sessionStopped = false
            reviewer = limits?.let { runCatching { ContextReview(it) }.getOrNull() }
            needsResetBeforeNext = false
            queueDrops = 0L
            episodeCount = 0
            localAndroidSeq = 0L
            lastProposal = Action.KEEP.name
            recentEntries.clear()
            queue.clear()
            wakeSignal = newSignal
        }

        val initialStatus = if (limits != null && reviewer != null) {
            ContextReviewSnapshot.STATUS_ACTIVE_SHADOW
        } else {
            ContextReviewSnapshot.STATUS_CALIBRATION_REQUIRED
        }
        val initialReason = if (initialStatus == ContextReviewSnapshot.STATUS_ACTIVE_SHADOW) {
            "WAITING_FOR_PAIRED_SAMPLE"
        } else {
            "CALIBRATION_REQUIRED"
        }

        _snapshot.update { prev ->
            ContextReviewSnapshot(
                status = initialStatus,
                calibrationVerified = initialStatus == ContextReviewSnapshot.STATUS_ACTIVE_SHADOW,
                missingFields = if (initialStatus == ContextReviewSnapshot.STATUS_ACTIVE_SHADOW) {
                    emptyList()
                } else {
                    MISSING_CALIBRATION_FIELDS
                },
                proposal = Action.KEEP.name,
                reason = initialReason,
                sourceFreshness = "WAITING",
                liveBaselineRisk = Risk.NONE.name,
                syntheticCheckSummary = prev.syntheticCheckSummary,
                syntheticCheckEntries = prev.syntheticCheckEntries
            )
        }

        val job = parentScope.launch(Dispatchers.Default) {
            try {
                for (@Suppress("UNUSED_VARIABLE") tick in newSignal) {
                    drainQueue(sessionGen)
                }
            } finally {
                newSignal.close()
            }
        }
        synchronized(lock) {
            if (activeSessionGen == sessionGen && !sessionStopped) {
                consumerJob = job
            } else {
                job.cancel()
            }
        }
    }

    /**
     * Non-blocking enqueue called strictly AFTER the live [WalkingFusion] sink has executed.
     * Drops oldest queued item on overflow and schedules [ContextReview.reset] before the next pair.
     */
    fun enqueue(
        sessionGen: Long,
        decision: Decision,
        scan: Scan?,
        requestMs: Long,
        readyMs: Long,
        liveAudioEventId: String? = null
    ) {
        val enqueuedAt = runCatching { clockMs() }.getOrDefault(0L)
        val signal: Channel<Unit>?
        synchronized(lock) {
            if (sessionStopped || sessionGen != activeSessionGen) return
            while (queue.size >= maxQueueDepth) {
                queue.pollFirst()
                queueDrops++
                needsResetBeforeNext = true
            }
            val nextSeq = ++localAndroidSeq
            queue.addLast(
                QueuedObservation(
                    sessionGen = sessionGen,
                    decision = decision,
                    scan = scan,
                    requestMs = requestMs,
                    readyMs = readyMs,
                    enqueuedAtMs = enqueuedAt,
                    liveAudioEventId = liveAudioEventId,
                    androidSeq = nextSeq
                )
            )
            signal = wakeSignal
        }
        signal?.trySend(Unit)
    }

    /**
     * Invalidates any accumulated track history (e.g., camera disconnect, tracker reset, or pose uncertainty).
     */
    fun invalidateHistory(reason: String = "HISTORY_INVALIDATED") {
        synchronized(lock) {
            if (sessionStopped) return
            needsResetBeforeNext = true
            runCatching { reviewer?.reset() }
        }
        _snapshot.update { prev ->
            if (prev.status == ContextReviewSnapshot.STATUS_STOPPED) prev
            else prev.copy(
                proposal = Action.KEEP.name,
                reason = reason,
                trend = Trend.UNKNOWN.name,
                path = Path.UNKNOWN.name,
                closingMmPerSecond = null,
                findings = emptyList()
            )
        }
    }

    /**
     * Permanently stops and retires the current session's [ContextReview].
     */
    fun stop() {
        synchronized(lock) {
            stopLocked(emitStoppedSnapshot = true)
        }
    }

    /**
     * Synchronously drains any queued observations (intended for deterministic unit tests).
     */
    internal fun drainNowForTest() {
        val gen = synchronized(lock) { activeSessionGen }
        if (gen >= 0L) drainQueue(gen)
    }

    private fun stopLocked(emitStoppedSnapshot: Boolean) {
        sessionStopped = true
        queue.clear()
        needsResetBeforeNext = false
        runCatching { reviewer?.stop() }
        reviewer = null
        wakeSignal?.close()
        wakeSignal = null
        consumerJob?.cancel()
        consumerJob = null
        if (emitStoppedSnapshot) {
            val drops = queueDrops
            val episodes = episodeCount
            val recent = recentEntries.toList()
            _snapshot.update { prev ->
                prev.copy(
                    status = ContextReviewSnapshot.STATUS_STOPPED,
                    proposal = Action.KEEP.name,
                    reason = "STOPPED",
                    sourceFreshness = "STOPPED",
                    closingMmPerSecond = null,
                    queueDrops = drops,
                    episodeCount = episodes,
                    findings = emptyList(),
                    recentEntries = recent
                )
            }
        }
    }

    private fun drainQueue(sessionGen: Long) {
        while (true) {
            val item: QueuedObservation
            val shouldReset: Boolean
            val localReviewer: ContextReview?
            synchronized(lock) {
                if (sessionStopped || sessionGen != activeSessionGen) return
                item = queue.pollFirst() ?: return
                shouldReset = needsResetBeforeNext
                needsResetBeforeNext = false
                localReviewer = reviewer
            }
            processObservation(item, shouldReset, localReviewer)
        }
    }

    private fun processObservation(
        item: QueuedObservation,
        resetBeforeObserve: Boolean,
        localReviewer: ContextReview?
    ) {
        val startMs = runCatching { clockMs() }.getOrDefault(item.enqueuedAtMs)
        val queueAgeMs = (startMs - item.enqueuedAtMs).coerceAtLeast(0L)
        val freshness = sourceFreshnessLabel(item.decision, item.scan)

        try {
            if (resetBeforeObserve && localReviewer != null) {
                localReviewer.reset()
            }

            if (item.decision.state == State.STOPPED) {
                localReviewer?.stop()
                synchronized(lock) {
                    if (item.sessionGen == activeSessionGen) {
                        sessionStopped = true
                    }
                }
            }

            val review: Review?
            val status: String
            val missing: List<String>

            val isLegacy = item.scan?.legacy == true || item.decision.state == State.LEGACY_UNVERIFIED
            val tsSource = if (isLegacy) "ANDROID_RECEIVE_ONLY" else "FIRMWARE_V2"
            val confidenceLevel = when {
                item.decision.state == State.STOPPED || item.decision.state == State.UNAVAILABLE -> "UNAVAILABLE"
                isLegacy -> "LOW_LEGACY_ANDROID_TIMED"
                localReviewer != null -> "VERIFIED_V2"
                else -> "UNAVAILABLE"
            }

            if (localReviewer != null) {
                val frame = runCatching {
                    frameProvider(item.decision, item.scan, item.requestMs, item.readyMs)
                }.getOrNull()
                val safeReadyMs = if (item.requestMs >= 0L && item.readyMs >= item.requestMs) item.readyMs else 0L
                val safeNowMs = maxOf(startMs, safeReadyMs)
                review = if (isLegacy && item.scan != null) {
                    localReviewer.observeLegacy(
                        item.decision,
                        item.scan,
                        item.requestMs,
                        item.readyMs,
                        safeNowMs,
                        frame
                    )
                } else {
                    localReviewer.observe(
                        item.decision,
                        item.scan,
                        item.requestMs,
                        item.readyMs,
                        safeNowMs,
                        frame
                    )
                }
                status = if (item.decision.state == State.STOPPED) {
                    ContextReviewSnapshot.STATUS_STOPPED
                } else if (isLegacy) {
                    "ACTIVE_LEGACY_SHADOW"
                } else {
                    ContextReviewSnapshot.STATUS_ACTIVE_SHADOW
                }
                missing = if (isLegacy) listOf("hardware_timestamps(optional)", "target_status[64](optional)") else emptyList()
            } else {
                // Uncalibrated production path: never fabricate Limits or Frame.
                val (proposal, reason) = uncalibratedOutcome(item.decision, isLegacy)
                review = null
                status = if (item.decision.state == State.STOPPED) {
                    ContextReviewSnapshot.STATUS_STOPPED
                } else {
                    ContextReviewSnapshot.STATUS_CALIBRATION_REQUIRED
                }
                missing = MISSING_CALIBRATION_FIELDS
                val processingMs = (runCatching { clockMs() }.getOrDefault(startMs) - startMs).coerceAtLeast(0L)
                publishResult(
                    item = item,
                    status = status,
                    calibrationVerified = false,
                    missing = missing,
                    proposal = proposal.name,
                    reason = reason,
                    findings = emptyList(),
                    sourceFreshness = freshness,
                    queueAgeMs = queueAgeMs,
                    processingMs = processingMs,
                    timestampMs = startMs,
                    timestampSource = tsSource,
                    confidenceLevel = confidenceLevel
                )
                return
            }

            val findingSnapshots = review.findings.map { f ->
                ContextFindingSnapshot(
                    trackId = f.trackId,
                    zone = f.zone,
                    samples = f.samples,
                    trend = f.trend.name,
                    path = f.path.name,
                    action = f.action.name,
                    reason = f.reason,
                    closingMmPerSecond = finiteOrNull(f.closingMmPerSecond)
                )
            }
            val processingMs = (runCatching { clockMs() }.getOrDefault(startMs) - startMs).coerceAtLeast(0L)
            publishResult(
                item = item,
                status = status,
                calibrationVerified = true,
                missing = missing,
                proposal = review.proposal.name,
                reason = review.reason,
                findings = findingSnapshots,
                sourceFreshness = freshness,
                queueAgeMs = queueAgeMs,
                processingMs = processingMs,
                timestampMs = startMs,
                timestampSource = tsSource,
                confidenceLevel = confidenceLevel
            )
        } catch (err: Throwable) {
            // Never propagate failures from silent context review into live assistance.
            val msg = "${err.javaClass.simpleName}: ${err.message ?: "unknown error"}"
            _snapshot.update { prev ->
                prev.copy(
                    status = ContextReviewSnapshot.STATUS_ERROR,
                    proposal = Action.KEEP.name,
                    reason = "REVIEW_EXCEPTION",
                    lastError = msg,
                    closingMmPerSecond = null,
                    sourceFreshness = freshness,
                    liveBaselineRisk = item.decision.risk.name,
                    liveAudioEventId = item.liveAudioEventId,
                    queueAgeMs = queueAgeMs
                )
            }
        }
    }

    private fun publishResult(
        item: QueuedObservation,
        status: String,
        calibrationVerified: Boolean,
        missing: List<String>,
        proposal: String,
        reason: String,
        findings: List<ContextFindingSnapshot>,
        sourceFreshness: String,
        queueAgeMs: Long,
        processingMs: Long,
        timestampMs: Long,
        timestampSource: String,
        confidenceLevel: String
    ) {
        val primary = findings.firstOrNull { it.action == proposal } ?: findings.firstOrNull()
        val entry = ContextReviewEntry(
            timestampElapsedMs = timestampMs,
            proposal = proposal,
            reason = reason,
            trackId = primary?.trackId,
            zone = primary?.zone ?: item.decision.zone.takeIf { it >= 0 },
            samples = primary?.samples,
            trend = primary?.trend,
            path = primary?.path,
            closingMmPerSecond = primary?.closingMmPerSecond,
            sourceFreshness = sourceFreshness,
            liveBaselineRisk = item.decision.risk.name,
            liveAudioEventId = item.liveAudioEventId,
            queueAgeMs = queueAgeMs,
            processingMs = processingMs,
            isSyntheticReplay = false,
            findings = findings
        )

        val dropsSnapshot: Long
        val episodesSnapshot: Int
        val recentSnapshot: List<ContextReviewEntry>
        synchronized(lock) {
            if (item.sessionGen != activeSessionGen) return
            if (proposal != Action.KEEP.name && proposal != lastProposal) {
                episodeCount++
            }
            lastProposal = proposal
            while (recentEntries.size >= MAX_RECENT_ENTRIES) {
                recentEntries.pollFirst()
            }
            recentEntries.addLast(entry)
            dropsSnapshot = queueDrops
            episodesSnapshot = episodeCount
            recentSnapshot = recentEntries.toList()
        }

        _snapshot.update { prev ->
            prev.copy(
                status = status,
                calibrationVerified = calibrationVerified,
                missingFields = missing,
                proposal = proposal,
                reason = reason,
                trackId = entry.trackId,
                zone = entry.zone,
                samples = entry.samples,
                trend = entry.trend,
                path = entry.path,
                closingMmPerSecond = entry.closingMmPerSecond,
                sourceFreshness = sourceFreshness,
                liveBaselineRisk = item.decision.risk.name,
                liveAudioEventId = item.liveAudioEventId,
                queueDrops = dropsSnapshot,
                queueAgeMs = queueAgeMs,
                processingMs = processingMs,
                episodeCount = episodesSnapshot,
                isSyntheticReplay = false,
                timestampSource = timestampSource,
                confidenceLevel = confidenceLevel,
                androidResponseSequence = item.androidSeq,
                lastError = null,
                findings = findings,
                recentEntries = recentSnapshot
            )
        }
        runCatching { onEntryRecorded?.invoke(entry) }
    }

    /**
     * Strictly isolated synthetic fixture check for the Test tab.
     * Uses explicitly labeled synthetic limits and frames — NEVER hardware measurements,
     * NEVER touches live assistance state, and emits ZERO audio.
     */
    fun runSyntheticFixtureReplay(): ContextReviewSnapshot {
        val limits = syntheticTestLimits()
        val entries = mutableListOf<ContextReviewEntry>()
        val results = mutableListOf<String>()

        fun runCase(
            name: String,
            build: (WalkingFusion, ContextReview) -> Review
        ) {
            val wf = newSyntheticFusion()
            val cr = ContextReview(limits)
            val rev = build(wf, cr)
            val f = rev.findings.firstOrNull()
            val speed = f?.let { finiteOrNull(it.closingMmPerSecond) }
            results.add("$name=${rev.proposal.name}(${rev.reason})")
            entries.add(
                ContextReviewEntry(
                    timestampElapsedMs = runCatching { clockMs() }.getOrDefault(0L),
                    proposal = rev.proposal.name,
                    reason = "$name: ${rev.reason}",
                    trackId = f?.trackId,
                    zone = f?.zone,
                    samples = f?.samples,
                    trend = f?.trend?.name,
                    path = f?.path?.name,
                    closingMmPerSecond = speed,
                    sourceFreshness = "SYNTHETIC_FIXTURE",
                    liveBaselineRisk = if (rev.proposal == Action.CRITICAL_FIRST) Risk.CRITICAL.name else Risk.WARNING.name,
                    liveAudioEventId = null,
                    queueAgeMs = 0L,
                    processingMs = 0L,
                    isSyntheticReplay = true,
                    findings = rev.findings.map {
                        ContextFindingSnapshot(
                            trackId = it.trackId,
                            zone = it.zone,
                            samples = it.samples,
                            trend = it.trend.name,
                            path = it.path.name,
                            action = it.action.name,
                            reason = it.reason,
                            closingMmPerSecond = finiteOrNull(it.closingMmPerSecond)
                        )
                    }
                )
            )
        }

        // 1. Approaching in-path obstacle
        runCase("approach") { wf, cr ->
            var last = cr.observe(null, null, 0, 0, 0, null)
            for (i in 0 until 4) {
                val t = 1_000L + i * 200L
                val fwd = 2_400 - i * 200
                val s = syntheticV2Scan(boot = 1, seq = i.toLong(), zone = 27, mm = fwd)
                val d = wf.accept(s, t, t + 10, t + 10, null)
                val tr = Track(1, 27, fwd, -150, 150, true, false)
                last = cr.observe(d, s, t, t + 10, t + 15, Frame(1, i.toLong(), t + 5, 1, true, tr))
            }
            last
        }

        // 2. Receding obstacle
        runCase("recede") { wf, cr ->
            var last = cr.observe(null, null, 0, 0, 0, null)
            for (i in 0 until 4) {
                val t = 1_000L + i * 200L
                val fwd = 1_500 + i * 200
                val s = syntheticV2Scan(boot = 1, seq = i.toLong(), zone = 27, mm = fwd)
                val d = wf.accept(s, t, t + 10, t + 10, null)
                val tr = Track(2, 27, fwd, -150, 150, true, false)
                last = cr.observe(d, s, t, t + 10, t + 15, Frame(1, i.toLong(), t + 5, 1, true, tr))
            }
            last
        }

        // 3. Steady side optional awareness
        runCase("steady_side") { wf, cr ->
            var last = cr.observe(null, null, 0, 0, 0, null)
            for (i in 0 until 4) {
                val t = 1_000L + i * 200L
                val s = syntheticV2Scan(boot = 1, seq = i.toLong(), zone = 24, mm = 2_000)
                val d = wf.accept(s, t, t + 10, t + 10, null)
                val tr = Track(3, 24, 2_000, 900, 1_100, true, true)
                last = cr.observe(d, s, t, t + 10, t + 15, Frame(1, i.toLong(), t + 5, 1, true, tr))
            }
            last
        }

        // 4. Crossing obstacle entering path
        runCase("crossing") { wf, cr ->
            var last = cr.observe(null, null, 0, 0, 0, null)
            for (i in 0 until 4) {
                val t = 1_000L + i * 200L
                val left = 1_100 - i * 160
                val s = syntheticV2Scan(boot = 1, seq = i.toLong(), zone = 30, mm = 1_600)
                val d = wf.accept(s, t, t + 10, t + 10, null)
                val tr = Track(4, 30, 1_600, left, left + 180, true, false)
                last = cr.observe(d, s, t, t + 10, t + 15, Frame(1, i.toLong(), t + 5, 1, true, tr))
            }
            last
        }

        // 5. Critical range overrides context immediately
        runCase("critical_first") { wf, cr ->
            val s = syntheticV2Scan(boot = 1, seq = 0, zone = 27, mm = 400)
            val d = wf.accept(s, 1_000, 1_010, 1_010, null)
            cr.observe(d, s, 1_000, 1_010, 1_015, null)
        }

        // 6. Legacy fixed-firmware approaching observation (Android-timed, low confidence, no quiet)
        runCase("legacy_approach") { wf, cr ->
            var last = cr.observeLegacy(null, null, 0, 0, 0, null)
            for (i in 0 until 4) {
                val t = 1_000L + i * 200L
                val fwd = 2_400 - i * 200
                val grid = IntArray(WalkingFusion.ZONES) { 3_500 }.apply { this[27] = fwd }
                val s = Scan(true, -1, -1, -1, -1, -1, grid, null, Imu(0.0, 0.0, 9.81, 0.0, 0.0, 0.0))
                val d = wf.accept(s, t, t + 10, t + 10, null)
                val tr = Track(6, 27, fwd, -150, 150, true, false)
                last = cr.observeLegacy(d, s, t, t + 10, t + 15, Frame(-1, (i + 1).toLong(), t + 5, 1, true, tr))
            }
            last
        }

        val summary = "SYNTHETIC FIXTURE (NOT HARDWARE | 0 TTS): " + results.joinToString("; ")
        _snapshot.update { prev ->
            prev.copy(
                syntheticCheckSummary = summary,
                syntheticCheckEntries = entries
            )
        }
        return _snapshot.value
    }

    private fun uncalibratedOutcome(d: Decision, isLegacy: Boolean): Pair<Action, String> = when {
        d.state == State.STOPPED -> Action.KEEP to "STOPPED"
        d.state == State.UNAVAILABLE -> Action.KEEP to "NO_VERIFIED_RANGE"
        d.risk == Risk.CRITICAL -> Action.CRITICAL_FIRST to "EXISTING_CRITICAL"
        d.state == State.DUPLICATE -> Action.KEEP to "NO_NEW_SCAN"
        d.state == State.WAITING -> Action.KEEP to "NO_UPDATE"
        isLegacy -> Action.KEEP to "LEGACY_LOW_CONFIDENCE:CALIBRATION_REQUIRED"
        else -> Action.KEEP to "CALIBRATION_REQUIRED"
    }

    private fun sourceFreshnessLabel(d: Decision, scan: Scan?): String = when {
        d.state == State.STOPPED -> "STOPPED"
        d.state == State.UNAVAILABLE -> "UNAVAILABLE"
        d.state == State.LEGACY_UNVERIFIED -> "LEGACY_UNVERIFIED"
        d.state == State.WAITING -> "WAITING"
        scan == null -> "NO_SCAN"
        scan.legacy -> "LEGACY_UNVERIFIED"
        else -> "${d.state.name} (seq=${scan.sequence}, age=${scan.ageMs}ms)"
    }

    companion object {
        const val MAX_QUEUE_DEPTH = 4
        const val MAX_RECENT_ENTRIES = 10

        val MISSING_CALIBRATION_FIELDS: List<String> = listOf(
            "sv_version: 2",
            "boot_id",
            "tof_sequence",
            "tof_age_ms",
            "target_status[64]",
            "camera_intrinsics",
            "distortion",
            "tof_to_camera_extrinsics",
            "imu_units_and_axes",
            "travel_frame_axis",
            "traceable_Limits(maxAgeMs,maxSkewMs,maxGapMs,minSpanMs,horizonMs,halfPathMm,cautionMm,rangeNoiseMm,lateralNoiseMm)"
        )

        /** Converts non-finite values (`NaN`, `Infinity`) strictly to `null`. */
        fun finiteOrNull(value: Double): Double? = if (value.isFinite()) value else null

        internal fun syntheticTestLimits(): Limits = Limits(
            1_000L, // maxAgeMs
            100L,   // maxSkewMs
            350L,   // maxGapMs
            400L,   // minSpanMs
            2_500L, // horizonMs
            350,    // halfPathMm
            2_500,  // cautionMm
            80,     // rangeNoiseMm
            80      // lateralNoiseMm
        )

        private fun syntheticV2Scan(boot: Long, seq: Long, zone: Int, mm: Int): Scan {
            val grid = IntArray(WalkingFusion.ZONES) { 3_500 }
            val status = IntArray(WalkingFusion.ZONES) { 5 }
            grid[zone] = mm
            val imu = Imu(0.0, 0.0, 9.81, 0.0, 0.0, 0.0)
            return Scan(false, boot, seq, 5L, seq, 5L, grid, status, imu)
        }

        private fun newSyntheticFusion(): WalkingFusion {
            val cfg = Config(1_000L, 500L, 400L, 150L, 2, 100, 600, 1_500, 4_000, 1.5, 90.0)
            val policy = object : Policy {
                private val grid = IntArray(WalkingFusion.ZONES)
                override fun validLegacy(zone: Int, mm: Int): Boolean = mm in 100..4_000
                override fun update(filteredInputMm: IntArray, earliestReadMs: Long) {
                    System.arraycopy(filteredInputMm, 0, grid, 0, WalkingFusion.ZONES)
                }
                override fun risk(zone: Int): Risk {
                    val d = grid[zone]
                    return when {
                        d !in 100..4_000 -> Risk.NONE
                        d < 600 -> Risk.CRITICAL
                        d < 1_500 -> Risk.WARNING
                        d < 2_500 -> Risk.AWARENESS
                        else -> Risk.NONE
                    }
                }
                override fun reliableMetres(zone: Int, mm: Int): Boolean = true
                override fun mountedSide(zone: Int): Side = when (zone % 8) {
                    in 0..2 -> Side.LEFT
                    in 3..4 -> Side.CENTRE
                    else -> Side.RIGHT
                }
                override fun inPath(zone: Int): Boolean = (zone % 8) in 3..4
                override fun reset() {
                    grid.fill(0)
                }
            }
            return WalkingFusion(cfg, policy, false)
        }
    }
}
