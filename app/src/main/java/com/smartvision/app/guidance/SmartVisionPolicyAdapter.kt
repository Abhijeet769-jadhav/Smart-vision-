package com.smartvision.app.guidance

import com.smartvision.app.connectivity.TofProcessor
import com.smartvision.app.core.config.CameraToTofCalibration
import com.smartvision.app.core.config.DistanceThresholdsCm
import com.smartvision.app.domain.models.AcquisitionFreshness
import com.smartvision.app.domain.models.DataProvenance
import com.smartvision.app.domain.models.TofFrame
import com.smartvision.fusion.FusionSession
import com.smartvision.fusion.ImuUnits
import com.smartvision.fusion.WalkingFusion
import com.smartvision.fusion.WalkingFusion.Config
import com.smartvision.fusion.WalkingFusion.Decision
import com.smartvision.fusion.WalkingFusion.Policy
import com.smartvision.fusion.WalkingFusion.Risk
import com.smartvision.fusion.WalkingFusion.Side
import com.smartvision.fusion.WalkingFusion.Vision
import kotlinx.coroutines.CoroutineScope
import org.json.JSONObject

/**
 * Policy adapter binding [WalkingFusion] to SmartVision's existing [TofProcessor],
 * [DistanceThresholdsCm], and [CameraToTofCalibration] rules without altering
 * baseline thresholds or inventing unverified mount geometry.
 *
 * - Treats 0 mm as unusable (matching WalkingFusion contract).
 * - Updates [TofProcessor] exactly ONCE per non-duplicate scan.
 * - Returns Side.UNKNOWN, reliableMetres=false, and inPath=false until
 *   `calibration.calibrationVerified == true`.
 */
class SmartVisionPolicyAdapter(
    private val thresholdsProvider: () -> DistanceThresholdsCm,
    private val calibrationProvider: () -> CameraToTofCalibration,
    private val tofProcessor: TofProcessor = TofProcessor()
) : Policy {

    private var lastGrid = IntArray(WalkingFusion.ZONES)
    private var lastSummary = tofProcessor.expireIfStale(0L)
    private var seq = 0L

    override fun validLegacy(zone: Int, mm: Int): Boolean {
        return mm in TofFrame.MIN_VALID_MM..TofFrame.MAX_VALID_MM
    }

    override fun update(filteredInputMm: IntArray, earliestReadMs: Long) {
        val cal = calibrationProvider()
        val copy = filteredInputMm.copyOf()
        lastGrid = copy
        val validity = IntArray(WalkingFusion.ZONES) { i ->
            if (copy[i] in TofFrame.MIN_VALID_MM..TofFrame.MAX_VALID_MM) {
                TofFrame.ST_STATUS_VALID
            } else {
                0
            }
        }
        val frame = TofFrame(
            sequence = ++seq,
            deviceTimestampMs = earliestReadMs,
            receivedAtElapsedMs = earliestReadMs,
            distancesMm = copy,
            validityFlags = validity,
            provenance = DataProvenance.REAL_HARDWARE,
            hasPerZoneStatus = true,
            acquisitionFreshness = AcquisitionFreshness.CONFIRMED_FRESH
        )
        lastSummary = tofProcessor.summarize(
            frame = frame,
            mapping = cal.zoneMapping,
            nowElapsedMs = earliestReadMs
        )
    }

    override fun risk(zone: Int): Risk {
        val d = lastGrid.getOrElse(zone) { 0 }
        if (d !in TofFrame.MIN_VALID_MM..TofFrame.MAX_VALID_MM) return Risk.NONE
        val th = thresholdsProvider()
        val critMm = th.criticalCm * 10
        val warnMm = th.warningCm * 10
        val awareMm = th.awarenessCm * 10
        val closingMps = closingSpeedForZone(zone)
        val ttcSec = if (closingMps >= 0.25f) ((d / 1000f) / closingMps).coerceIn(0.1f, 20f) else null
        val dynamicCritical = (ttcSec != null && ttcSec <= 1.2f && d <= warnMm + 300) ||
            (closingMps >= 1.6f && d <= warnMm)
        val dynamicWarning = ttcSec != null && ttcSec <= 2.2f && d <= awareMm
        return when {
            d < critMm || dynamicCritical -> Risk.CRITICAL
            d < warnMm || dynamicWarning -> Risk.WARNING
            d < awareMm -> Risk.AWARENESS
            else -> Risk.NONE
        }
    }

    override fun reliableMetres(zone: Int, mm: Int): Boolean {
        val cal = calibrationProvider()
        return cal.calibrationVerified && mm in TofFrame.MIN_VALID_MM..TofFrame.MAX_VALID_MM
    }

    override fun mountedSide(zone: Int): Side {
        val cal = calibrationProvider()
        if (!cal.calibrationVerified) return Side.UNKNOWN
        val row = zone / 8
        val col = zone % 8
        val mappedCol = if (cal.zoneMapping.flipHorizontal) 7 - col else col
        if (row !in 0..7) return Side.UNKNOWN
        return when (mappedCol) {
            in cal.zoneMapping.leftCols -> Side.LEFT
            in cal.zoneMapping.centreCols -> Side.CENTRE
            in cal.zoneMapping.rightCols -> Side.RIGHT
            else -> Side.UNKNOWN
        }
    }

    override fun inPath(zone: Int): Boolean {
        val cal = calibrationProvider()
        if (!cal.calibrationVerified) return false
        val col = zone % 8
        val mappedCol = if (cal.zoneMapping.flipHorizontal) 7 - col else col
        return mappedCol in cal.zoneMapping.centreCols
    }

    override fun reset() {
        lastGrid = IntArray(WalkingFusion.ZONES)
        lastSummary = null
        tofProcessor.reset()
    }

    private fun closingSpeedForZone(zone: Int): Float {
        val s = lastSummary ?: return 0f
        val cal = calibrationProvider()
        val col = zone % 8
        val mappedCol = if (cal.zoneMapping.flipHorizontal) 7 - col else col
        return when (mappedCol) {
            in cal.zoneMapping.leftCols -> s.leftClosingSpeedMps
            in cal.zoneMapping.centreCols -> s.centreClosingSpeedMps
            in cal.zoneMapping.rightCols -> s.rightClosingSpeedMps
            else -> 0f
        }.coerceAtLeast(0f)
    }

    companion object {
        /**
         * Builds baseline [WalkingFusion.Config] aligned to existing SmartVision defaults:
         * - 2000 ms range freshness (matching TofProcessor.staleThresholdMs)
         * - 500 ms IMU freshness, 350 ms skew (matching CameraToTofCalibration.timeSyncToleranceMs)
         * - NaN motion limits until firmware IMU units and mount are physically verified.
         */
        fun baselineConfig(
            thresholds: DistanceThresholdsCm,
            calibration: CameraToTofCalibration,
            verifiedMotionLimits: Boolean = false
        ): Config = Config(
            2_000L, // rangeMs
            500L,   // imuMs
            400L,   // cameraMs
            calibration.timeSyncToleranceMs.coerceAtLeast(0L),
            3,      // clearFrames (matches HazardStateMachine.clearFramesRequired)
            TofFrame.MIN_VALID_MM,
            thresholds.criticalCm * 10,
            thresholds.warningCm * 10,
            TofFrame.MAX_VALID_MM,
            if (verifiedMotionLimits) 1.5 else Double.NaN,
            if (verifiedMotionLimits) 120.0 else Double.NaN
        )
    }
}

/**
 * Coordinates one live [FusionSession] (`enableRawCandidates = false`, calm speech arbiter)
 * plus one independent silent shadow [FusionSession] (`enableRawCandidates = true`).
 *
 * Only the live session may dispatch audio. The shadow session only emits decisions to
 * [onShadowDecision] for engineering diagnostics and bench comparison.
 */
class SmartVisionFusionCoordinator(
    scope: CoroutineScope,
    thresholdsProvider: () -> DistanceThresholdsCm,
    calibrationProvider: () -> CameraToTofCalibration,
    imuUnits: ImuUnits? = null,
    watchdogMs: Long = 250L,
    onLiveDecision: (Decision) -> Unit,
    onShadowDecision: (Decision) -> Unit,
    onLiveObservation: ((Decision, WalkingFusion.Scan?, Long, Long) -> Unit)? = null
) {
    private val cfg = SmartVisionPolicyAdapter.baselineConfig(
        thresholds = thresholdsProvider(),
        calibration = calibrationProvider(),
        verifiedMotionLimits = imuUnits != null
    )
    private val livePolicy = SmartVisionPolicyAdapter(thresholdsProvider, calibrationProvider)
    private val shadowPolicy = SmartVisionPolicyAdapter(thresholdsProvider, calibrationProvider)

    val liveSession = FusionSession(
        scope = scope,
        config = cfg,
        policy = livePolicy,
        watchdogMs = watchdogMs,
        units = imuUnits,
        enableRawCandidates = false,
        sink = onLiveDecision,
        onObservation = onLiveObservation
    )

    val shadowSession = FusionSession(
        scope = scope,
        config = cfg,
        policy = shadowPolicy,
        watchdogMs = watchdogMs,
        units = imuUnits,
        enableRawCandidates = true,
        sink = onShadowDecision
    )

    fun onSensors(packet: JSONObject, requestMs: Long, receivedMs: Long) {
        liveSession.sensors(packet, requestMs, receivedMs)
        shadowSession.sensors(packet, requestMs, receivedMs)
    }

    fun onCamera(vision: Vision?) {
        liveSession.camera(vision)
        shadowSession.camera(vision)
    }

    fun canDispatchLive(alert: WalkingFusion.Alert): Boolean = liveSession.canDispatch(alert)

    fun reportLiveDelivery(alert: WalkingFusion.Alert, started: Boolean) =
        liveSession.delivery(alert, started)

    fun stop() {
        liveSession.stop()
        shadowSession.stop()
    }
}
