package com.stratum.chat

import android.content.Context
import android.util.Log
import com.stratum.StratumApp
import com.stratum.alert.NotificationHelper
import com.stratum.location.LocationTracker
import com.stratum.transport.ConnectivityState
import com.stratum.transport.DeliveryStatus
import com.stratum.transport.GatewayConfig
import com.stratum.transport.LocalNetworkTransport
import com.stratum.transport.MessageEnvelope
import com.stratum.transport.MessagePriority
import com.stratum.transport.StoreAndForwardEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val senderId: String,
    val senderName: String,
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    val isMine: Boolean = false,
    val isAlert: Boolean = false,
    val sessionId: String? = null,
    val defectReference: String? = null,
    val isVoiceNote: Boolean = false,
    val voiceDurationSec: Int = 0,
    val audioFilePath: String? = null,
    val isWorkerInDanger: Boolean = false,
    val distance: String? = null,
    val isAcknowledged: Boolean = false,
    val deliveryStatus: String = "✓ Delivered",
    val gpsCoordinates: String? = null,
    val priority: String = "NORMAL",
    val recipientId: String = "GROUP_RIG_ALL",
    val isPrivate: Boolean = false
)

/**
 * Stratum Offline-First Communication Manager:
 * Coordinates worker chat messages, voice notes with audio attachments,
 * defect inspection reports, and emergency SOS logs over the Delay-Tolerant
 * Store-and-Forward Engine backed by the local Wi-Fi laptop gateway.
 */
class ChatManager private constructor(private val context: Context) {
    companion object {
        const val TAG = "ChatManager"
        const val BROADCAST_RECIPIENT = "GROUP_RIG_ALL"

        @Volatile
        private var instance: ChatManager? = null

        fun getInstance(context: Context): ChatManager {
            return instance ?: synchronized(this) {
                instance ?: ChatManager(context.applicationContext).also { instance = it }
            }
        }
    }

    private val app = context.applicationContext as StratumApp
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    val storeAndForwardEngine = StoreAndForwardEngine.getInstance(context)
    private val gatewayConfig = GatewayConfig.getInstance(context)
    private val locationTracker = LocationTracker.getInstance(context)

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val seenMessageIds = ConcurrentHashMap.newKeySet<String>()

    init {
        // Observe live delivery status transitions (STORED_OFFLINE -> TRANSMITTING -> DELIVERED / FAILED)
        scope.launch {
            storeAndForwardEngine.deliveryStatusMap.collect { statusMap ->
                if (statusMap.isEmpty()) return@collect
                _messages.value = _messages.value.map { msg ->
                    val updated = statusMap[msg.id]
                    if (msg.isMine && updated != null && msg.deliveryStatus != updated.displayStatus) {
                        msg.copy(deliveryStatus = updated.displayStatus)
                    } else {
                        msg
                    }
                }
            }
        }
    }

    private fun currentWorkerDisplayName(): String {
        return gatewayConfig.settings.value.workerDisplayName.ifBlank {
            "Worker ${app.workerId.takeLast(4)}"
        }
    }

    fun clearAllMessages() {
        _messages.value = emptyList()
    }

    fun deleteMessage(messageId: String) {
        _messages.value = _messages.value.filter { it.id != messageId }
    }

    /** Optional legacy broadcast hook (unused under Wi-Fi gateway transport). */
    var transmitter: ((String) -> Unit)? = null

    /** Send a text or voice message (offline-first store-and-forward via local Wi-Fi gateway). */
    fun sendMessage(
        text: String,
        isAlert: Boolean = false,
        sessionId: String? = null,
        defectReference: String? = null,
        isVoiceNote: Boolean = false,
        voiceDurationSec: Int = 0,
        audioFilePath: String? = null,
        recipientId: String = BROADCAST_RECIPIENT
    ) {
        if (text.isBlank() && !isVoiceNote) return

        val effectiveRecipient = recipientId.trim().ifBlank { BROADCAST_RECIPIENT }
        val isPrivate = effectiveRecipient != BROADCAST_RECIPIENT && effectiveRecipient != "SUPERVISOR_CONSOLE"
        val initialStatus = if (storeAndForwardEngine.router.connectivityState.value == ConnectivityState.CONNECTED) {
            DeliveryStatus.TRANSMITTING.displayStatus
        } else {
            DeliveryStatus.STORED_OFFLINE.displayStatus
        }

        locationTracker.refreshLocation()
        val loc = locationTracker.currentSnapshot()
        val senderDisplay = currentWorkerDisplayName()
        val msg = ChatMessage(
            senderId = app.workerId,
            senderName = senderDisplay,
            text = text,
            isMine = true,
            isAlert = isAlert,
            sessionId = sessionId,
            defectReference = defectReference,
            isVoiceNote = isVoiceNote,
            voiceDurationSec = voiceDurationSec,
            audioFilePath = audioFilePath,
            deliveryStatus = initialStatus,
            gpsCoordinates = loc.formattedLabel("GPS unavailable"),
            priority = if (isAlert) "CRITICAL_SOS" else "NORMAL",
            recipientId = effectiveRecipient,
            isPrivate = isPrivate
        )
        appendUniqueMessage(msg)

        val audioFile = audioFilePath?.let { File(it) }?.takeIf { it.exists() && it.isFile }
        val audioSha256 = audioFile?.let {
            runCatching { LocalNetworkTransport.sha256Hex(it) }.getOrNull()
        }

        val payload = JSONObject().apply {
            put("id", msg.id)
            put("senderId", msg.senderId)
            put("senderName", msg.senderName)
            put("recipientId", effectiveRecipient)
            put("text", msg.text)
            put("timestamp", msg.timestamp)
            put("isAlert", msg.isAlert)
            put("sessionId", msg.sessionId ?: "")
            put("defectReference", msg.defectReference ?: "")
            put("isVoiceNote", msg.isVoiceNote)
            put("voiceDurationSec", msg.voiceDurationSec)
            put("isPrivate", isPrivate)
        }

        if (isAlert) {
            NotificationHelper.showEmergencyNotification(
                context = context,
                title = "Stratum · Team broadcast",
                message = text,
                isDanger = true
            )
        }

        val msgType = when {
            isAlert -> "EMERGENCY_SOS"
            isVoiceNote -> "VOICE_NOTE"
            else -> "TEXT"
        }

        val envelope = MessageEnvelope(
            id = msg.id,
            senderId = app.workerId,
            senderName = senderDisplay,
            recipientId = effectiveRecipient,
            timestampEpochMs = msg.timestamp,
            messageType = msgType,
            priority = if (isAlert) MessagePriority.CRITICAL_SOS else MessagePriority.NORMAL,
            payloadJson = payload.toString(),
            gpsLat = loc.latitude,
            gpsLon = loc.longitude,
            isLastKnownGps = loc.isLastKnown,
            attachmentPath = audioFile?.absolutePath,
            attachmentSha256 = audioSha256,
            attachmentContentType = if (audioFile != null) "audio/mp4" else null,
            deliveryStatus = DeliveryStatus.STORED_OFFLINE
        )

        scope.launch {
            storeAndForwardEngine.enqueue(envelope)
        }

        transmitter?.invoke(payload.toString())
        Log.i(TAG, "Enqueued $msgType message -> $effectiveRecipient (priority=${envelope.priority})")
    }

    /** Send a structured defect inspection report to gateway Defect Registry & team feed. */
    fun sendDefectReport(
        machineId: String,
        defectClass: String,
        confidence: Float,
        severity: String,
        notes: String,
        imageUri: String? = null,
        equipmentCriticality: String = "TIER_1_CRITICAL",
        locationTag: String? = null,
        recipientId: String = BROADCAST_RECIPIENT
    ) {
        locationTracker.refreshLocation()
        val loc = locationTracker.currentSnapshot()
        val resolvedLocation = locationTag?.takeIf { it.isNotBlank() }
            ?: loc.formattedLabel("GPS unavailable")

        val initialStatus = if (storeAndForwardEngine.router.connectivityState.value == ConnectivityState.CONNECTED) {
            DeliveryStatus.TRANSMITTING.displayStatus
        } else {
            DeliveryStatus.STORED_OFFLINE.displayStatus
        }

        val senderDisplay = currentWorkerDisplayName()
        val reportId = "REP-${UUID.randomUUID().toString().take(8).uppercase()}"
        val finding = defectClass.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }
        val level = severity.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }
        val reference = "$finding · $reportId"
        val reportSummary = buildString {
            appendLine("$machineId · $level severity")
            append("$finding · ${"%.1f".format(confidence * 100)}% confidence")
            // Keep the full rationale in the structured report. Avoid repeating its inputs in chat.
            if (notes.startsWith("Risk Score: ") && notes.endsWith("]") && " [Defect:" in notes) {
                append(" · Risk ${notes.removePrefix("Risk Score: ").substringBefore(" [Defect:")}")
            } else if (notes.isNotBlank()) append("\n$notes")
        }
        val isCritical = severity.equals("CRITICAL", ignoreCase = true)
        val isHigh = severity.equals("HIGH", ignoreCase = true)

        val msg = ChatMessage(
            senderId = app.workerId,
            senderName = senderDisplay,
            text = reportSummary,
            isMine = true,
            isAlert = isCritical,
            defectReference = reference,
            deliveryStatus = initialStatus,
            gpsCoordinates = resolvedLocation,
            priority = if (isCritical || isHigh) "HIGH" else "NORMAL",
            recipientId = recipientId
        )
        appendUniqueMessage(msg)

        val payload = JSONObject().apply {
            put("id", msg.id)
            put("report_id", reportId)
            put("senderId", app.workerId)
            put("senderName", senderDisplay)
            put("text", reportSummary)
            put("machineId", machineId)
            put("defectClass", defectClass)
            put("confidence", confidence.toDouble())
            put("severity", severity)
            put("equipmentCriticality", equipmentCriticality)
            put("locationTag", resolvedLocation)
            put("notes", notes)
            put("imageUri", imageUri ?: "")
            put("defectReference", reference)
            put("timestamp", msg.timestamp)
        }

        val envelope = MessageEnvelope(
            id = msg.id,
            senderId = app.workerId,
            senderName = senderDisplay,
            recipientId = recipientId,
            timestampEpochMs = msg.timestamp,
            messageType = "DEFECT_REPORT",
            priority = if (isCritical || isHigh) MessagePriority.HIGH else MessagePriority.NORMAL,
            payloadJson = payload.toString(),
            gpsLat = loc.latitude,
            gpsLon = loc.longitude,
            isLastKnownGps = loc.isLastKnown,
            deliveryStatus = DeliveryStatus.STORED_OFFLINE
        )

        scope.launch {
            storeAndForwardEngine.enqueue(envelope)
        }

        transmitter?.invoke(payload.toString())
        Log.i(TAG, "Defect report enqueued for gateway sync: $reportId ($defectClass / $severity)")
    }

    /** Send a recorded voice memo with optional audio attachment file. */
    fun sendVoiceNote(
        durationSec: Int = 3,
        transcript: String = "Voice note: Check structural support beam near east joint",
        audioFilePath: String? = null,
        sessionId: String? = null,
        defectReference: String? = null,
        recipientId: String = BROADCAST_RECIPIENT
    ) {
        sendMessage(
            text = if (transcript.startsWith("🎙️")) transcript else "🎙️ $transcript",
            isAlert = false,
            sessionId = sessionId,
            defectReference = defectReference,
            isVoiceNote = true,
            voiceDurationSec = durationSec,
            audioFilePath = audioFilePath,
            recipientId = recipientId
        )
    }

    /** Log an AI-initiated safety broadcast into chat (deduplicated by alertId). */
    fun recordSafetyBroadcast(
        defectClass: String,
        confidence: Float,
        senderWorker: String,
        isRemote: Boolean,
        defectRef: String? = null,
        sessionId: String? = null,
        alertId: String = UUID.randomUUID().toString()
    ) {
        val initialStatus = if (isRemote) {
            "✓ Received via Wi-Fi"
        } else if (storeAndForwardEngine.router.connectivityState.value == ConnectivityState.CONNECTED) {
            DeliveryStatus.TRANSMITTING.displayStatus
        } else {
            DeliveryStatus.STORED_OFFLINE.displayStatus
        }

        val alertMsg = ChatMessage(
            id = alertId,
            senderId = if (isRemote) senderWorker else app.workerId,
            senderName = if (isRemote) "Safety alert · $senderWorker" else "Safety alert · You",
            text = "Safety alert · $defectClass flagged at ${"%.1f".format(confidence * 100)}% confidence by $senderWorker.",
            timestamp = System.currentTimeMillis(),
            isMine = !isRemote,
            isAlert = true,
            sessionId = sessionId,
            defectReference = defectRef ?: "$defectClass · ${alertId.take(8)}",
            deliveryStatus = initialStatus,
            priority = "HIGH"
        )
        appendUniqueMessage(alertMsg)
    }

    /** Handle an incoming gateway envelope (chat, voice note, or defect report) with deduplication. */
    fun receiveIncomingEnvelope(envelope: MessageEnvelope, downloadedAudioPath: String? = null) {
        try {
            val json = JSONObject(envelope.payloadJson)
            val isVoice = envelope.messageType == "VOICE_NOTE" || json.optBoolean("isVoiceNote", false)
            val isPrivate = envelope.recipientId != BROADCAST_RECIPIENT && envelope.recipientId != "SUPERVISOR_CONSOLE"
            val text = when {
                json.optString("text", "").isNotBlank() -> json.optString("text")
                envelope.messageType == "DEFECT_REPORT" -> {
                    val m = json.optString("machineId", "Equipment")
                    val d = json.optString("defectClass", "Defect")
                    val s = json.optString("severity", "Severity unavailable")
                    val n = json.optString("notes", "")
                    "$m · $s\n${d.replace('_', ' ')}\n$n".trim()
                }
                else -> json.optString("message", json.optString("notes", ""))
            }

            val msg = ChatMessage(
                id = envelope.id,
                senderId = envelope.senderId,
                senderName = envelope.senderName.ifBlank { json.optString("senderName", "Inspector") },
                text = text,
                timestamp = envelope.timestampEpochMs,
                isMine = false,
                isAlert = json.optBoolean("isAlert", false) || envelope.messageType == "EMERGENCY_SOS",
                sessionId = json.optString("sessionId", "").takeIf { it.isNotEmpty() },
                defectReference = json.optString("defectReference", "").takeIf { it.isNotEmpty() },
                isVoiceNote = isVoice,
                voiceDurationSec = json.optInt("voiceDurationSec", 0),
                audioFilePath = downloadedAudioPath,
                isWorkerInDanger = envelope.messageType == "EMERGENCY_SOS",
                distance = if (isPrivate) "DIRECT · WI-FI" else "WI-FI GW",
                deliveryStatus = "✓ Received",
                priority = envelope.priority.name,
                recipientId = envelope.recipientId,
                isPrivate = isPrivate
            )
            if (appendUniqueMessage(msg) && (msg.isAlert || msg.isWorkerInDanger)) {
                NotificationHelper.showEmergencyNotification(
                    context = context,
                    title = if (msg.isWorkerInDanger) "Emergency SOS · ${msg.senderName}" else "Team broadcast · ${msg.senderName}",
                    message = msg.text,
                    isDanger = msg.isWorkerInDanger
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to handle incoming envelope ${envelope.id}: ${e.message}", e)
        }
    }

    /** Legacy JSON receive entry point (kept with deduplication for compatibility). */
    fun receiveMessage(jsonPayload: String) {
        try {
            val json = JSONObject(jsonPayload)
            val msgId = json.optString("id", UUID.randomUUID().toString())
            val msg = ChatMessage(
                id = msgId,
                senderId = json.optString("senderId", "Peer"),
                senderName = json.optString("senderName", "Inspector"),
                text = json.optString("text", ""),
                timestamp = json.optLong("timestamp", System.currentTimeMillis()),
                isMine = false,
                isAlert = json.optBoolean("isAlert", false),
                sessionId = json.optString("sessionId", "").takeIf { it.isNotEmpty() },
                defectReference = json.optString("defectReference", "").takeIf { it.isNotEmpty() },
                isVoiceNote = json.optBoolean("isVoiceNote", false),
                voiceDurationSec = json.optInt("voiceDurationSec", 0),
                distance = "WI-FI GW",
                deliveryStatus = "✓ Received"
            )
            if (appendUniqueMessage(msg) && (msg.isAlert || msg.isWorkerInDanger)) {
                NotificationHelper.showEmergencyNotification(
                    context = context,
                    title = if (msg.isWorkerInDanger) "Emergency SOS · ${msg.senderName}" else "Team broadcast · ${msg.senderName}",
                    message = msg.text,
                    isDanger = msg.isWorkerInDanger
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse incoming chat message: ${e.message}", e)
        }
    }

    /**
     * Record a worker-in-danger distress broadcast into the chat stream.
     * Note: AlertManager owns enqueuing the canonical CRITICAL_SOS envelope so remote
     * alerts are NEVER re-enqueued or duplicated.
     */
    fun recordWorkerInDangerAlert(
        workerName: String,
        location: String,
        message: String,
        isRemote: Boolean,
        alertId: String = UUID.randomUUID().toString(),
        enqueueToTransport: Boolean = false
    ) {
        val initialStatus = if (isRemote) {
            "✓ Received via Wi-Fi"
        } else if (storeAndForwardEngine.router.connectivityState.value == ConnectivityState.CONNECTED) {
            DeliveryStatus.TRANSMITTING.displayStatus
        } else {
            DeliveryStatus.STORED_OFFLINE.displayStatus
        }

        val alertMsg = ChatMessage(
            id = alertId,
            senderId = if (isRemote) workerName else app.workerId,
            senderName = if (isRemote) "PRIORITY // WORKER IN DANGER ($workerName)" else "PRIORITY // WORKER IN DANGER (You)",
            text = "DISTRESS SIGNAL: $workerName reported IN DANGER at $location! $message Immediate emergency backup required.",
            timestamp = System.currentTimeMillis(),
            isMine = !isRemote,
            isAlert = true,
            isWorkerInDanger = true,
            defectReference = "SOS // $location",
            deliveryStatus = initialStatus,
            priority = "CRITICAL_SOS"
        )
        appendUniqueMessage(alertMsg)

        if (!isRemote && enqueueToTransport) {
            val envelope = MessageEnvelope(
                id = alertMsg.id,
                senderId = app.workerId,
                senderName = workerName,
                recipientId = BROADCAST_RECIPIENT,
                timestampEpochMs = alertMsg.timestamp,
                messageType = "EMERGENCY_SOS",
                priority = MessagePriority.CRITICAL_SOS,
                payloadJson = JSONObject().apply {
                    put("type", "WORKER_IN_DANGER")
                    put("alertId", alertMsg.id)
                    put("location", location)
                    put("message", alertMsg.text)
                    put("notes", message)
                    put("workerName", workerName)
                    put("senderWorkerId", workerName)
                }.toString(),
                deliveryStatus = DeliveryStatus.STORED_OFFLINE
            )
            scope.launch {
                storeAndForwardEngine.enqueue(envelope)
            }
        }
    }

    private fun appendUniqueMessage(msg: ChatMessage): Boolean {
        if (!seenMessageIds.add(msg.id)) return false
        if (_messages.value.any { it.id == msg.id }) return false
        _messages.value = (_messages.value + msg).sortedBy { it.timestamp }
        return true
    }

    /** Acknowledge an alert message in chat UI */
    fun acknowledgeAlert(messageId: String) {
        _messages.value = _messages.value.map { msg ->
            if (msg.id == messageId) msg.copy(isAcknowledged = true) else msg
        }
    }

    fun broadcastHazardAlert(defectClass: String, confidence: Float, defectRef: String? = null, sessionId: String? = null) {
        sendMessage(
            text = "🚨 EMERGENCY // WORKER IN DANGER: Distress beacon activated at current sector! Structural hazard detected: $defectClass (${(confidence * 100).toInt()}%). Immediate assistance required.",
            isAlert = true,
            sessionId = sessionId,
            defectReference = defectRef ?: "$defectClass (${(confidence * 100).toInt()}%)"
        )
    }
}
