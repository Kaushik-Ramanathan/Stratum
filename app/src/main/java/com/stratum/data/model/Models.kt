package com.stratum.data.model

import android.graphics.RectF
import androidx.room.Entity
import androidx.room.PrimaryKey
import org.json.JSONObject
import java.util.UUID

// =============================================================================
// Plain data classes (in-memory, not persisted)
// =============================================================================

/** A single detection result from the inference engine */
data class Detection(
    val id: String = UUID.randomUUID().toString(),
    val boundingBox: RectF,
    val className: String,
    val classIndex: Int,
    val confidence: Float,
    val featureVector: FloatArray? = null,
    val spatialFeatures: FloatArray? = null, // Flattened 7x7xC spatial feature map
    val severityLevel: String = "LOW",
    val riskScore: Float = 0f,
    val severityRationale: String = "",
    val machineId: String = "PUMP-SEAWATER-04",
    val timestamp: Long = System.currentTimeMillis(),
    val requiresInspection: Boolean = false,
    val predictionStatus: String = "CONFIRMED",
    val canonicalCategory: String = ""
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Detection) return false
        return id == other.id
    }
    override fun hashCode() = id.hashCode()
}

/** Defect class definitions */
enum class DefectClass(val label: String, val index: Int) {
    CRACK("Crack", 0),
    CORROSION("Corrosion", 1),
    MISALIGNMENT("Misalignment", 2),
    NONE("No Defect", 3);

    companion object {
        fun fromIndex(index: Int) = entries.firstOrNull { it.index == index } ?: CRACK
        fun fromLabel(label: String): DefectClass {
            val lower = label.trim().lowercase()
            return when {
                lower == "none" || lower == "no defect" || lower.contains("sound") || lower.contains("normal") -> NONE
                lower.contains("corro") || lower.contains("rust") || lower.contains("oxida") || lower.contains("efflor") || lower.contains("leak") || lower.contains("stain") -> CORROSION
                lower.contains("align") || lower.contains("dent") || lower.contains("surface") || lower.contains("damage") || lower.contains("scratch") || lower.contains("rebar") || lower.contains("bend") || lower.contains("tilt") || lower.contains("shift") || lower.contains("deform") -> MISALIGNMENT
                lower.contains("crack") || lower.contains("weld") || lower.contains("spall") || lower.contains("void") || lower.contains("delam") || lower.contains("fracture") || lower.contains("gap") || lower.contains("honeycomb") -> CRACK
                else -> entries.firstOrNull { it.label.equals(label, ignoreCase = true) } ?: CRACK
            }
        }
        val defectClasses = entries.filter { it != NONE }
        val numClasses = entries.size
    }
}

/** Defect categories found in real-life structural/industrial visual inspections */
object RealLifeDefects {
    val ALL_CATEGORIES = listOf(
        "Crack",
        "Corrosion",
        "Misalignment",
        "Spalling",
        "Efflorescence",
        "Exposed Rebar",
        "Void / Honeycomb",
        "Leak / Dampness",
        "Dent / Impact",
        "No Defect"
    )
}

/** Training metrics for a single retraining run */
data class TrainingMetrics(
    val epoch: Int,
    val loss: Float,
    val accuracy: Float,
    val correctionCount: Int,
    val durationMs: Long
)

/** Adapter checkpoint info (lightweight, for UI display) */
data class CheckpointInfo(
    val id: String,
    val version: Int,
    val timestamp: Long,
    val sourceDeviceId: String,
    val correctionCount: Int,
    val accuracyEstimate: Float?,
    val isActive: Boolean
)

/** Peer device info for BLE sync */
data class PeerDevice(
    val deviceId: String,
    val deviceName: String?,
    val rssi: Int,
    val lastSeen: Long,
    val isStratumPeer: Boolean = false,
    val distanceMeters: Float = 0f
)

/** Sync status */
enum class SyncStatus {
    IDLE, SCANNING, CONNECTING, TRANSFERRING, COMPLETE, FAILED
}

/** Sync result */
data class SyncResult(
    val success: Boolean,
    val peerDeviceId: String,
    val direction: SyncDirection,
    val checkpointVersion: Int,
    val bytesTransferred: Long,
    val durationMs: Long,
    val errorMessage: String? = null
)

enum class SyncDirection { SENT, RECEIVED }

// =============================================================================
// Room Entities (persisted to SQLite/SQLCipher)
// =============================================================================

@Entity(tableName = "corrections")
data class CorrectionEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val sessionId: String,
    val imageUri: String,
    val originalBboxJson: String,
    val correctedBboxJson: String? = null,
    val correctionType: String, // "FP" or "FN"
    val originalClass: String,
    val correctedClass: String? = null,
    val originalConfidence: Float,
    val timestamp: Long = System.currentTimeMillis(),
    val workerId: String,
    val featureVector: ByteArray? = null,
    val spatialFeatures: ByteArray? = null,
    val usedInTraining: Boolean = false,
    val latitude: Double? = null,
    val longitude: Double? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CorrectionEntity) return false
        return id == other.id
    }
    override fun hashCode() = id.hashCode()
}

@Entity(tableName = "sessions")
data class SessionEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val workerId: String,
    val startTime: Long = System.currentTimeMillis(),
    val endTime: Long? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val locationName: String? = null,
    val imageCount: Int = 0,
    val detectionCount: Int = 0,
    val correctionCount: Int = 0,
    val notes: String? = null,
    val adapterVersion: Int = 0,
    val exported: Boolean = false
)

@Entity(tableName = "checkpoints")
data class CheckpointEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val version: Int,
    val timestamp: Long = System.currentTimeMillis(),
    val sourceDeviceId: String,
    val correctionCount: Int,
    val accuracyEstimate: Float? = null,
    val adapterWeights: ByteArray,
    val isActive: Boolean = false,
    val parentCheckpointId: String? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CheckpointEntity) return false
        return id == other.id
    }
    override fun hashCode() = id.hashCode()
}

@Entity(tableName = "sync_records")
data class SyncRecordEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val peerDeviceId: String,
    val peerDeviceName: String? = null,
    val direction: String, // "SENT" or "RECEIVED"
    val checkpointId: String,
    val checkpointVersion: Int,
    val timestamp: Long = System.currentTimeMillis(),
    val success: Boolean,
    val bytesTransferred: Long
)

@Entity(tableName = "outbox_messages")
data class OutboxMessageEntity(
    @PrimaryKey val id: String,
    val senderId: String,
    val senderName: String,
    val recipientId: String,
    val timestampEpochMs: Long,
    val messageType: String,
    val priority: String,
    val payloadJson: String,
    val gpsLat: Double? = null,
    val gpsLon: Double? = null,
    val isLastKnownGps: Boolean = false,
    val attachmentPath: String? = null,
    val attachmentId: String? = null,
    val attachmentSha256: String? = null,
    val attachmentContentType: String? = null,
    val retryCount: Int = 0,
    val maxRetries: Int = 15,
    val deliveryStatus: String = "STORED_OFFLINE",
    val ackReceivedAt: Long? = null,
    val contentHash: String,
    val nextAttemptEpochMs: Long = 0L
)

// =============================================================================
// Utility: BoundingBox JSON serialization
// =============================================================================

fun RectF.toJson(): String = JSONObject().apply {
    put("left", left.toDouble())
    put("top", top.toDouble())
    put("right", right.toDouble())
    put("bottom", bottom.toDouble())
}.toString()

fun String.toRectF(): RectF {
    val json = JSONObject(this)
    return RectF(
        json.getDouble("left").toFloat(),
        json.getDouble("top").toFloat(),
        json.getDouble("right").toFloat(),
        json.getDouble("bottom").toFloat()
    )
}

// =============================================================================
// Utility: FloatArray <-> ByteArray serialization
// =============================================================================

fun FloatArray.toByteArray(): ByteArray {
    val buffer = java.nio.ByteBuffer.allocate(size * 4)
    buffer.asFloatBuffer().put(this)
    return buffer.array()
}

fun ByteArray.toFloatArray(): FloatArray {
    val buffer = java.nio.ByteBuffer.wrap(this)
    val floats = FloatArray(size / 4)
    buffer.asFloatBuffer().get(floats)
    return floats
}
