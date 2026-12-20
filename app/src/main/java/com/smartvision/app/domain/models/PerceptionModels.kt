package com.smartvision.app.domain.models

import android.graphics.Bitmap
import android.graphics.RectF

enum class RelativeDirection(val spokenLabel: String) {
    LEFT("on your left"),
    CENTRE("directly ahead"),
    RIGHT("on your right")
}

enum class ObstacleRiskLevel(val label: String) {
    NONE("Clear / Monitoring"),
    AWARENESS("Object Awareness"),
    WARNING("Proximity Warning"),
    CRITICAL("Critical Proximity")
}

data class CameraFrame(
    val bitmap: Bitmap,
    val timestampElapsedMs: Long,
    val width: Int,
    val height: Int,
    val sourceLabel: String,
    val provenance: DataProvenance,
    val sequence: Long = 0L
)

data class CameraMetrics(
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val fps: Float = 0f,
    val width: Int = 0,
    val height: Int = 0,
    val droppedFrames: Long = 0L,
    val throughputKbps: Float = 0f,
    val lastLatencyMs: Long = 0L,
    val errorMessage: String? = null,
    val provenance: DataProvenance = DataProvenance.UNAVAILABLE
)

data class DetectionResult(
    val id: Int,
    val label: String,
    val confidence: Float,
    val boundingBoxNormalized: RectF,
    val direction: RelativeDirection,
    val trackId: Int? = null,
    val boxExpansionRatePerSec: Float = 0f,
    val associatedDistanceMm: Int? = null,
    val distanceCertain: Boolean = false,
    val associatedZones: List<Int> = emptyList(),
    val rangeConfidence: Float = 0f,
    val rangeQualityLabel: String = "Unknown",
    val closingSpeedMps: Float? = null,
    val timeToCollisionSec: Float? = null,
    val timestampElapsedMs: Long = 0L
)

data class ObstacleHazard(
    val riskLevel: ObstacleRiskLevel,
    val direction: RelativeDirection?,
    val objectLabel: String?,
    val distanceMm: Int?,
    val distanceReliable: Boolean,
    val closingSpeedMps: Float? = null,
    val timeToCollisionSec: Float? = null,
    val spokenMessage: String,
    val priority: AudioPriority,
    val sourceProvenance: DataProvenance,
    val timestampElapsedMs: Long,
    val hazardId: String? = null,
    val trackId: Int? = null,
    val associationReason: String = "",
    val suppressedCandidates: List<String> = emptyList(),
    val isCorridorRelevant: Boolean = true,
    val rangeConfidence: Float = 0f
)

data class SensorFusionSnapshot(
    val detections: List<DetectionResult> = emptyList(),
    val shadowDetections: List<DetectionResult> = emptyList(),
    val shadowComparisonNote: String? = null,
    val activeTrackCount: Int = 0,
    val activeResolution: Int = 416,
    val accelerationBackend: String = "CPU",
    val tofSummary: TofRegionSummary? = null,
    val imuSample: ImuSample? = null,
    val activeHazard: ObstacleHazard? = null,
    val inferenceLatencyMs: Long = 0L,
    val aiFps: Float = 0f,
    val aiModelStatus: AiModelStatus = AiModelStatus.NOT_INITIALIZED,
    val degradedReasons: List<String> = emptyList()
)

enum class AiModelStatus(val label: String) {
    NOT_INITIALIZED("Not Initialized"),
    READY("Model Ready (LiteRT)"),
    MODEL_MISSING("Model File Missing (YOLO26n INT8)"),
    ERROR("Inference Error")
}
