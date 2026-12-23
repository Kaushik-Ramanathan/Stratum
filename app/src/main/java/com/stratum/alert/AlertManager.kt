package com.stratum.alert

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.CombinedVibration
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import com.stratum.StratumApp
import com.stratum.chat.ChatManager
import com.stratum.data.model.Detection
import com.stratum.location.LocationTracker
import com.stratum.transport.DeliveryStatus
import com.stratum.transport.GatewayConfig
import com.stratum.transport.MessageEnvelope
import com.stratum.transport.MessagePriority
import com.stratum.transport.StoreAndForwardEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class SosCountdownState(
    val secondsRemaining: Int = 5,
    val triggerReason: String = "Heavy movement detected",
    val locationDetail: String = "Site Inspection"
)

data class HazardAlert(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val message: String,
    val severity: AlertSeverity,
    val timestamp: Long = System.currentTimeMillis(),
    val detection: Detection? = null,
    val defectClass: String = "",
    val confidence: Float = 0f,
    val senderWorkerId: String = "",
    val isRemote: Boolean = false,
    val location: String = "Site Inspection"
)

enum class AlertSeverity {
    INFO, WARNING, CRITICAL_HAZARD
}

/**
 * Alert Manager — coordinates Safety Intelligence (Payload 3).
 * Broadcasts priority Emergency SOS and critical defect alerts through the
 * StoreAndForwardEngine and local Wi-Fi laptop gateway to all connected devices,
 * retaining highest priority (CRITICAL_SOS) even across offline interruptions.
 */
class AlertManager private constructor(private val context: Context) {
    companion object {
        const val TAG = "AlertManager"
        const val DEFAULT_HAZARD_THRESHOLD = 0.70f
        private const val BROADCAST_THROTTLE_MS = 10_000L

        @Volatile
        private var instance: AlertManager? = null

        fun getInstance(context: Context): AlertManager {
            return instance ?: synchronized(this) {
                instance ?: AlertManager(context.applicationContext).also { instance = it }
            }
        }
    }

    private val app = context.applicationContext as StratumApp
    private val storeAndForwardEngine = StoreAndForwardEngine.getInstance(context)
    private val gatewayConfig = GatewayConfig.getInstance(context)
    private val locationTracker = LocationTracker.getInstance(context)

    var severityThreshold: Float = DEFAULT_HAZARD_THRESHOLD

    private val _activeAlert = MutableStateFlow<HazardAlert?>(null)
    val activeAlert: StateFlow<HazardAlert?> = _activeAlert.asStateFlow()

    private val _sosCountdown = MutableStateFlow<SosCountdownState?>(null)
    val sosCountdown: StateFlow<SosCountdownState?> = _sosCountdown.asStateFlow()

    private var countdownJob: Job? = null
    private val alertScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val seenRemoteAlertIds = ConcurrentHashMap.newKeySet<String>()

    /** Optional legacy transport hook (Wi-Fi gateway alerts route through StoreAndForwardEngine). */
    var alertTransmitter: ((String) -> Unit)? = null

    private var lastBroadcastTime = 0L
    private var lastBroadcastClass = ""

    private var toneGenerator: ToneGenerator? = try {
        ToneGenerator(AudioManager.STREAM_ALARM, 95)
    } catch (e: Exception) {
        null
    }

    private fun currentWorkerLabel(): String {
        return gatewayConfig.settings.value.workerDisplayName.ifBlank {
            "Worker ${app.workerId.takeLast(4)}"
        }
    }

    /**
     * Starts a 5-second emergency SOS countdown with audio/haptic ticks.
     * If not canceled within 5 seconds, dispatches a CRITICAL_SOS broadcast via gateway DTN.
     */
    fun startSosCountdown(
        reason: String = "Heavy movement detected",
        locationDetail: String = "Site Inspection"
    ) {
        if (_sosCountdown.value != null || _activeAlert.value != null) return

        Log.w(TAG, "Starting 5-second Emergency SOS Countdown: $reason")
        _sosCountdown.value = SosCountdownState(
            secondsRemaining = 5,
            triggerReason = reason,
            locationDetail = locationDetail
        )

        countdownJob?.cancel()
        countdownJob = alertScope.launch {
            for (sec in 5 downTo 1) {
                _sosCountdown.value = SosCountdownState(
                    secondsRemaining = sec,
                    triggerReason = reason,
                    locationDetail = locationDetail
                )
                triggerCountdownPulse()
                delay(1000L)
            }
            _sosCountdown.value = null
            Log.w(TAG, "5-second SOS Countdown elapsed! Dispatching CRITICAL_SOS broadcast.")
            locationTracker.refreshLocation()
            val gpsLabel = locationTracker.currentSnapshot().formattedLabel(locationDetail)
            broadcastWorkerInDangerAlert(
                location = "$gpsLabel ($locationDetail)",
                workerName = currentWorkerLabel(),
                notes = "EMERGENCY: $reason! Worker is in danger. Immediate assistance & backup required."
            )
        }
    }

    fun cancelSosCountdown() {
        if (_sosCountdown.value == null) return
        Log.i(TAG, "Emergency SOS Countdown canceled by user (False Alarm)")
        countdownJob?.cancel()
        countdownJob = null
        _sosCountdown.value = null

        try {
            toneGenerator?.stopTone()
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createOneShot(80, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(80)
            }
        } catch (_: Exception) {}

        android.widget.Toast.makeText(
            context,
            "🚨 Emergency SOS canceled — False alarm",
            android.widget.Toast.LENGTH_SHORT
        ).show()
    }

    private fun triggerCountdownPulse() {
        try {
            toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createOneShot(100, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(100)
            }
        } catch (_: Exception) {}
    }

    /**
     * AI-initiated check: analyzes on-device frame detections and automatically
     * queues a HIGH-priority safety alert broadcast when crossing severity threshold.
     */
    fun checkAndAlert(detections: List<Detection>) {
        val criticalDetection = detections.firstOrNull {
            it.className != "No Defect" &&
                !it.className.equals("Sound Equipment", ignoreCase = true) &&
                it.confidence >= severityThreshold
        } ?: return

        val now = System.currentTimeMillis()
        val isNewDefectOrThrottled = (criticalDetection.className != lastBroadcastClass) ||
            (now - lastBroadcastTime > BROADCAST_THROTTLE_MS)

        locationTracker.refreshLocation()
        val loc = locationTracker.currentSnapshot()
        val alert = HazardAlert(
            title = "⚠️ CRITICAL DEFECT DETECTED",
            message = "${criticalDetection.className.uppercase()} detected with ${(criticalDetection.confidence * 100).toInt()}% confidence! Immediate inspection required.",
            severity = AlertSeverity.CRITICAL_HAZARD,
            detection = criticalDetection,
            defectClass = criticalDetection.className,
            confidence = criticalDetection.confidence,
            senderWorkerId = currentWorkerLabel(),
            isRemote = false,
            location = loc.formattedLabel("GPS unavailable")
        )
        _activeAlert.value = alert
        triggerHapticsAndAudio()

        if (isNewDefectOrThrottled) {
            lastBroadcastTime = now
            lastBroadcastClass = criticalDetection.className
            broadcastSafetyAlert(alert)
        }
    }

    fun seedCriticalDefect(defectClass: String = "Severe Crack", confidence: Float = 0.94f) {
        val alert = HazardAlert(
            title = "⚠️ CRITICAL STRUCTURAL DEFECT",
            message = "CRITICAL: ${defectClass.uppercase()} detected with ${(confidence * 100).toInt()}% confidence! Team notification dispatched.",
            severity = AlertSeverity.CRITICAL_HAZARD,
            defectClass = defectClass,
            confidence = confidence,
            senderWorkerId = currentWorkerLabel(),
            isRemote = false,
            location = "Inspection Sector 1"
        )
        _activeAlert.value = alert
        triggerHapticsAndAudio()
        broadcastSafetyAlert(alert)
    }

    /**
     * Broadcast an emergency SOS distress alert (CRITICAL_SOS priority, preempts all DTN queues).
     * Relayed through the laptop gateway to all connected Android phones and Supervisor Dashboard.
     */
    fun broadcastWorkerInDangerAlert(
        location: String = "",
        workerName: String = currentWorkerLabel(),
        notes: String = "WORKER IN DANGER: Immediate emergency rescue and evacuation required!"
    ) {
        locationTracker.refreshLocation()
        val loc = locationTracker.currentSnapshot()
        val effectiveLocation = location.trim().ifBlank { loc.formattedLabel("GPS unavailable") }
        val alert = HazardAlert(
            title = "🚨 EMERGENCY // WORKER IN DANGER",
            message = "DISTRESS SIGNAL: $workerName reported IN DANGER at $effectiveLocation! $notes",
            severity = AlertSeverity.CRITICAL_HAZARD,
            defectClass = "WORKER IN DANGER",
            confidence = 1.0f,
            senderWorkerId = workerName,
            isRemote = false,
            location = effectiveLocation
        )
        _activeAlert.value = alert
        triggerHapticsAndAudio()

        NotificationHelper.showEmergencyNotification(
            context = context,
            title = alert.title,
            message = alert.message,
            isDanger = true
        )

        try {
            val payloadObj = JSONObject().apply {
                put("type", "WORKER_IN_DANGER")
                put("alertId", alert.id)
                put("title", alert.title)
                put("message", alert.message)
                put("text", alert.message)
                put("defectClass", alert.defectClass)
                put("confidence", 1.0)
                put("senderWorkerId", workerName)
                put("senderDeviceId", app.deviceId)
                put("timestamp", alert.timestamp)
                put("location", alert.location)
                put("notes", notes)
            }

            // Enqueue ONE canonical CRITICAL_SOS envelope to DTN StoreAndForwardEngine
            val envelope = MessageEnvelope(
                id = alert.id,
                senderId = app.workerId,
                senderName = workerName,
                recipientId = ChatManager.BROADCAST_RECIPIENT,
                timestampEpochMs = alert.timestamp,
                messageType = "EMERGENCY_SOS",
                priority = MessagePriority.CRITICAL_SOS,
                payloadJson = payloadObj.toString(),
                gpsLat = loc.latitude,
                gpsLon = loc.longitude,
                isLastKnownGps = loc.isLastKnown,
                deliveryStatus = DeliveryStatus.STORED_OFFLINE
            )
            alertScope.launch {
                storeAndForwardEngine.enqueue(envelope)
            }
            alertTransmitter?.invoke(payloadObj.toString())

            // Record into local Field Chat (without duplicating DTN enqueue)
            ChatManager.getInstance(context).recordWorkerInDangerAlert(
                workerName = workerName,
                location = effectiveLocation,
                message = notes,
                isRemote = false,
                alertId = alert.id,
                enqueueToTransport = false
            )
            Log.i(TAG, "CRITICAL_SOS enqueued for local Wi-Fi gateway relay: $workerName at $effectiveLocation")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to enqueue worker in danger alert: ${e.message}", e)
        }
    }

    private fun broadcastSafetyAlert(alert: HazardAlert) {
        NotificationHelper.showEmergencyNotification(
            context = context,
            title = alert.title,
            message = alert.message,
            isDanger = false
        )

        try {
            val payloadObj = JSONObject().apply {
                put("type", "CRITICAL_ALERT")
                put("alertId", alert.id)
                put("title", alert.title)
                put("message", alert.message)
                put("text", alert.message)
                put("defectClass", alert.defectClass)
                put("confidence", alert.confidence.toDouble())
                put("senderWorkerId", alert.senderWorkerId)
                put("senderDeviceId", app.deviceId)
                put("timestamp", alert.timestamp)
                put("location", alert.location)
            }

            val loc = locationTracker.currentSnapshot()
            val envelope = MessageEnvelope(
                id = alert.id,
                senderId = app.workerId,
                senderName = alert.senderWorkerId,
                recipientId = ChatManager.BROADCAST_RECIPIENT,
                timestampEpochMs = alert.timestamp,
                messageType = "CRITICAL_ALERT",
                priority = MessagePriority.HIGH,
                payloadJson = payloadObj.toString(),
                gpsLat = loc.latitude,
                gpsLon = loc.longitude,
                isLastKnownGps = loc.isLastKnown,
                deliveryStatus = DeliveryStatus.STORED_OFFLINE
            )
            alertScope.launch {
                storeAndForwardEngine.enqueue(envelope)
            }
            alertTransmitter?.invoke(payloadObj.toString())

            ChatManager.getInstance(context).recordSafetyBroadcast(
                defectClass = alert.defectClass,
                confidence = alert.confidence,
                senderWorker = alert.senderWorkerId,
                isRemote = false,
                alertId = alert.id
            )
            Log.i(TAG, "Critical defect alert enqueued for gateway relay: ${alert.defectClass}")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to enqueue critical defect alert: ${e.message}", e)
        }
    }

    /** Handle incoming safety alert envelope pulled from the local Wi-Fi gateway. */
    fun onRemoteAlertEnvelope(envelope: MessageEnvelope) {
        try {
            val json = JSONObject(envelope.payloadJson)
            if (!json.has("alertId")) json.put("alertId", envelope.id)
            if (!json.has("senderWorkerId")) json.put("senderWorkerId", envelope.senderName)
            if (!json.has("type")) {
                json.put("type", if (envelope.messageType == "EMERGENCY_SOS") "WORKER_IN_DANGER" else "CRITICAL_ALERT")
            }
            onRemoteAlertReceived(json.toString())
        } catch (e: Exception) {
            Log.e(TAG, "Failed to process remote alert envelope ${envelope.id}: ${e.message}", e)
        }
    }

    /**
     * Handle incoming priority safety alert relayed from another device through the gateway.
     * Deduplicates by alertId and triggers local alarm, haptics, notification, and chat log.
     */
    fun onRemoteAlertReceived(jsonString: String) {
        try {
            val json = JSONObject(jsonString)
            val alertId = json.optString("alertId", UUID.randomUUID().toString())
            if (!seenRemoteAlertIds.add(alertId)) {
                Log.d(TAG, "Duplicate remote safety alert ignored: $alertId")
                return
            }

            val type = json.optString("type", "CRITICAL_ALERT")
            val defectClass = json.optString("defectClass", "Hazard")
            val confidence = json.optDouble("confidence", 0.9).toFloat()
            val senderWorkerId = json.optString("senderWorkerId", "Nearby Inspector")
            val location = json.optString("location", "Field Site")
            val isWorkerInDanger = type == "WORKER_IN_DANGER" ||
                defectClass.contains("WORKER", ignoreCase = true) ||
                defectClass.contains("DANGER", ignoreCase = true)

            val remoteTitle = if (isWorkerInDanger) {
                "🚨 EMERGENCY // WORKER IN DANGER ($senderWorkerId)"
            } else {
                "🚨 CRITICAL GATEWAY ALERT (From $senderWorkerId)"
            }

            val remoteMessage = if (isWorkerInDanger) {
                json.optString("message", "DISTRESS SIGNAL: Worker in danger at $location! Immediate emergency evacuation & rescue required.")
            } else {
                "${defectClass.uppercase()} detected by $senderWorkerId with ${(confidence * 100).toInt()}% confidence! Inspect perimeter immediately."
            }

            val remoteAlert = HazardAlert(
                id = alertId,
                title = remoteTitle,
                message = remoteMessage,
                severity = AlertSeverity.CRITICAL_HAZARD,
                defectClass = defectClass,
                confidence = confidence,
                senderWorkerId = senderWorkerId,
                isRemote = true,
                location = location
            )

            _activeAlert.value = remoteAlert
            triggerHapticsAndAudio()

            NotificationHelper.showEmergencyNotification(
                context = context,
                title = remoteTitle,
                message = remoteMessage,
                isDanger = isWorkerInDanger
            )

            if (isWorkerInDanger) {
                ChatManager.getInstance(context).recordWorkerInDangerAlert(
                    workerName = senderWorkerId,
                    location = location,
                    message = json.optString("notes", remoteMessage),
                    isRemote = true,
                    alertId = alertId,
                    enqueueToTransport = false
                )
            } else {
                ChatManager.getInstance(context).recordSafetyBroadcast(
                    defectClass = defectClass,
                    confidence = confidence,
                    senderWorker = senderWorkerId,
                    isRemote = true,
                    alertId = alertId
                )
            }
            Log.i(TAG, "Remote critical broadcast received via Wi-Fi gateway from $senderWorkerId (isWorkerInDanger=$isWorkerInDanger)")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse remote safety alert: ${e.message}", e)
        }
    }

    fun dismissAlert() {
        _activeAlert.value = null
    }

    private fun triggerHapticsAndAudio() {
        try {
            toneGenerator?.startTone(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK, 500)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vibratorManager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                val vibration = CombinedVibration.createParallel(
                    VibrationEffect.createWaveform(longArrayOf(0, 250, 100, 350, 100, 500), -1)
                )
                vibratorManager?.vibrate(vibration)
            } else {
                @Suppress("DEPRECATION")
                val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 250, 100, 350, 100, 500), -1))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator?.vibrate(longArrayOf(0, 250, 100, 350, 100, 500), -1)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to trigger alert signals: ${e.message}")
        }
    }
}
