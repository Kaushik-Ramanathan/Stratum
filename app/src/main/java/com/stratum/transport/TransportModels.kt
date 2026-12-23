package com.stratum.transport

import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

/** Physical/Logical Transport Channel Types */
enum class TransportType(val displayName: String) {
    LOCAL_NETWORK("Local Wi-Fi Gateway"),
    INTERNET_GATEWAY("Satellite VSAT / WAN Uplink"),
    SIMULATED_RADIO("Industrial UHF Radio Gateway"),
    OFFLINE("No Physical Channel")
}

/** Operational Connectivity States for UI */
enum class ConnectivityState(val label: String, val badgeColorHex: String) {
    CONNECTED("CONNECTED", "#22C55E"),                      // Green
    LIMITED_CONNECTIVITY("LIMITED CONNECTIVITY", "#F59E0B"), // Yellow
    OFFLINE("OFFLINE", "#EF4444")                           // Red
}

/** Standard Message Priority Levels */
enum class MessagePriority(val weight: Int) {
    CRITICAL_SOS(100),   // Preempts all queues; transmitted immediately
    HIGH(75),           // Critical defect alerts
    NORMAL(50),         // Routine inspection reports & chat
    LOW(25)             // Bulk historical sync, high-res image attachments
}

/** Message Delivery Lifecycle States */
enum class DeliveryStatus(val displayStatus: String) {
    COMPOSED("Composed"),
    STORED_OFFLINE("Queued offline"),
    TRANSMITTING("Syncing..."),
    DELIVERED("✓ Delivered"),
    FAILED("⚠ Sync pending (retrying)")
}

/** Wire-Format Message Envelope for Store-and-Forward DTN */
data class MessageEnvelope(
    val id: String = UUID.randomUUID().toString(),
    val senderId: String,
    val senderName: String,
    val recipientId: String = "GROUP_RIG_ALL",
    val timestampEpochMs: Long = System.currentTimeMillis(),
    val messageType: String, // "TEXT", "VOICE_NOTE", "EMERGENCY_SOS", "CRITICAL_ALERT", "DEFECT_REPORT", "IMAGE", "HEARTBEAT"
    val priority: MessagePriority = MessagePriority.NORMAL,
    val payloadJson: String,
    val gpsLat: Double? = null,
    val gpsLon: Double? = null,
    val isLastKnownGps: Boolean = false,
    val attachmentPath: String? = null,
    val attachmentSha256: String? = null,
    val retryCount: Int = 0,
    val maxRetries: Int = 15,
    var deliveryStatus: DeliveryStatus = DeliveryStatus.STORED_OFFLINE,
    var ackReceivedAt: Long? = null,
    val contentHash: String = computeHash(id, senderId, messageType, payloadJson),
    var attachmentId: String? = null,
    val attachmentContentType: String? = null
) {
    companion object {
        fun computeHash(id: String, senderId: String, type: String, payload: String): String {
            val input = "$id:$senderId:$type:$payload"
            val digest = MessageDigest.getInstance("SHA-256")
            val hash = digest.digest(input.toByteArray(Charsets.UTF_8))
            return hash.joinToString("") { "%02x".format(it) }
        }
    }

    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("version", "1.0")
            put("message_id", id)
            put("sender_id", senderId)
            put("sender_name", senderName)
            put("recipient_id", recipientId)
            put("timestamp_epoch_ms", timestampEpochMs)
            put("message_type", messageType)
            put("priority", priority.name)
            put("payload", JSONObject(payloadJson))
            if (gpsLat != null && gpsLon != null) {
                put("gps", JSONObject().apply {
                    put("latitude", gpsLat)
                    put("longitude", gpsLon)
                    put("is_last_known", isLastKnownGps)
                })
            }
            if (attachmentPath != null || attachmentId != null) {
                put("attachment", JSONObject().apply {
                    if (attachmentId != null) put("attachment_id", attachmentId)
                    if (attachmentPath != null) put("path", attachmentPath)
                    if (attachmentContentType != null) put("content_type", attachmentContentType)
                    put("sha256", attachmentSha256 ?: "")
                })
            }
            put("retry_count", retryCount)
            put("content_hash", contentHash)
        }
    }
}

/** Delivery Acknowledgment Receipt */
data class AckReceipt(
    val messageId: String,
    val status: String, // "ACCEPTED", "DUPLICATE_ACCEPTED", "REJECTED"
    val receivedAtEpochMs: Long,
    val gatewayId: String
)

/** Transmission Outcome */
sealed class TransmissionResult {
    data class Success(val acks: List<AckReceipt>) : TransmissionResult()
    data class ChannelUnavailable(val reason: String) : TransmissionResult()
    data class ServerError(val code: Int, val message: String) : TransmissionResult()
    data class NetworkTimeout(val exception: Throwable) : TransmissionResult()
}

/** Result of /api/health probe against the laptop-hosted local Wi-Fi gateway */
data class GatewayHealthResult(
    val reachable: Boolean,
    val gatewayId: String = "",
    val protocolVersion: String = "",
    val connectedDevices: Int = 0,
    val registeredDevices: Int = 0,
    val latestCheckpointVersion: Int = 0,
    val latencyMs: Long = 0L,
    val errorMessage: String? = null
)

/** Connected Android device reported by the laptop gateway */
data class ConnectedGatewayDevice(
    val deviceId: String,
    val workerId: String,
    val workerName: String,
    val deviceName: String,
    val adapterVersion: Int,
    val adapterTimestamp: Long,
    val lastSeenEpochMs: Long,
    val status: String // "LIVE", "RECENT_SYNC", "OFFLINE"
)

data class DeviceRegistrationResult(
    val success: Boolean,
    val deviceToken: String? = null,
    val gatewayId: String = "",
    val errorMessage: String? = null
)

data class UploadedAttachmentInfo(
    val attachmentId: String,
    val filename: String,
    val contentType: String,
    val sizeBytes: Long,
    val sha256: String
)

data class RemoteCheckpointMetadata(
    val checkpointId: String,
    val version: Int,
    val timestampEpochMs: Long,
    val sourceDeviceId: String,
    val sourceWorkerId: String,
    val correctionCount: Int,
    val accuracyEstimate: Float?,
    val sizeBytes: Long,
    val sha256: String,
    val signatureBase64: String?
)

data class CheckpointUploadResponse(
    val accepted: Boolean,
    val status: String,
    val reason: String? = null,
    val checkpoint: RemoteCheckpointMetadata? = null,
    val latestCheckpoint: RemoteCheckpointMetadata? = null
)
