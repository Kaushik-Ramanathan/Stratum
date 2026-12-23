package com.stratum.transport

import android.content.Context
import android.util.Log
import com.stratum.data.db.StratumDatabase
import com.stratum.data.db.OutboxMessageDao
import com.stratum.data.model.OutboxMessageEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

/**
 * Delay-Tolerant Store-and-Forward Messaging Engine.
 *
 * Implements:
 * 1. Durable Room/SQLCipher-backed Outbox Queue (survives app restarts and Wi-Fi drops)
 * 2. Strict Priority Queueing (CRITICAL_SOS preempts HIGH, NORMAL, LOW)
 * 3. Exponential Backoff with Jitter for Failed Transmissions
 * 4. Bounded Retry Ceilings without silently deleting queued data
 * 5. Idempotent Deduplication (UUID + SHA-256 Hash Matching)
 * 6. Explicit Delivery Acknowledgment (ACK) Tracking & Immediate Flush on Reconnect
 */
class StoreAndForwardEngine private constructor(
    private val outboxDao: OutboxMessageDao?,
    val router: TransportRouter,
    private val autoStartWorker: Boolean = true
) {
    companion object {
        const val TAG = "StoreAndForwardEngine"
        const val BASE_BACKOFF_MS = 2000L      // 2 seconds
        const val MAX_BACKOFF_MS = 300000L     // 5 minutes
        const val DEFAULT_MAX_RETRIES = 15
        const val SYNC_INTERVAL_MS = 4000L

        @Volatile
        private var INSTANCE: StoreAndForwardEngine? = null

        fun getInstance(context: Context): StoreAndForwardEngine {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: run {
                    val appCtx = context.applicationContext
                    val dao = runCatching {
                        StratumDatabase.getInstance(appCtx).outboxMessageDao()
                    }.getOrNull()
                    val router = TransportRouter(appCtx)
                    StoreAndForwardEngine(dao, router, autoStartWorker = true)
                }.also { INSTANCE = it }
            }
        }

        /** Pure JVM test factory (no Android Context / Room required). */
        fun createForTesting(router: TransportRouter): StoreAndForwardEngine {
            return StoreAndForwardEngine(outboxDao = null, router = router, autoStartWorker = false)
        }
    }

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val queueMutex = Mutex()

    // In-memory active cache synchronized with Room/SQLCipher OutboxMessageDao
    private val outbox = ConcurrentHashMap<String, MessageEnvelope>()
    private val deliveredStore = ConcurrentHashMap<String, MessageEnvelope>()
    private val nextAttemptSchedule = ConcurrentHashMap<String, Long>()
    private val seenHashes = ConcurrentHashMap.newKeySet<String>()

    private val _pendingCount = MutableStateFlow(0)
    val pendingCount: StateFlow<Int> = _pendingCount.asStateFlow()

    private val _lastDeliveredId = MutableStateFlow<String?>(null)
    val lastDeliveredId: StateFlow<String?> = _lastDeliveredId.asStateFlow()

    private val _lastSuccessfulSyncEpochMs = MutableStateFlow<Long?>(null)
    val lastSuccessfulSyncEpochMs: StateFlow<Long?> = _lastSuccessfulSyncEpochMs.asStateFlow()

    private val _deliveryStatusMap = MutableStateFlow<Map<String, DeliveryStatus>>(emptyMap())
    val deliveryStatusMap: StateFlow<Map<String, DeliveryStatus>> = _deliveryStatusMap.asStateFlow()

    /** Optional hook invoked when gateway returns HTTP 401 so SyncManager can re-register transparently. */
    @Volatile
    var onAuthRequired: (suspend () -> Boolean)? = null

    init {
        if (autoStartWorker) {
            scope.launch {
                restorePersistedOutbox()
                observeReconnects()
                startSyncWorker()
            }
        }
    }

    private suspend fun restorePersistedOutbox() {
        val dao = outboxDao ?: return
        try {
            queueMutex.withLock {
                val pending = dao.getPendingMessages()
                for (entity in pending) {
                    val env = entity.toEnvelope()
                    outbox[env.id] = env
                    seenHashes.add(env.contentHash)
                    nextAttemptSchedule[env.id] = entity.nextAttemptEpochMs
                }
                val delivered = dao.getDeliveredMessages()
                for (entity in delivered) {
                    val env = entity.toEnvelope()
                    deliveredStore[env.id] = env
                    seenHashes.add(env.contentHash)
                }
                _pendingCount.value = outbox.size
                publishStatusSnapshot()
            }
            Log.i(TAG, "Restored ${outbox.size} pending DTN messages from encrypted SQLCipher DB")
        } catch (e: Exception) {
            Log.w(TAG, "Could not restore persisted outbox: ${e.message}")
        }
    }

    private fun observeReconnects() {
        scope.launch {
            var previousState = router.connectivityState.value
            router.connectivityState.collect { newState ->
                if (previousState != ConnectivityState.CONNECTED && newState == ConnectivityState.CONNECTED) {
                    Log.i(TAG, "Connectivity restored -> resetting retry timers and flushing DTN queue")
                    resetRetryTimersForReconnect()
                    processOutboxQueue()
                }
                previousState = newState
            }
        }
    }

    /** Resets backoff timers for retryable offline items when Wi-Fi reconnects. */
    suspend fun resetRetryTimersForReconnect() = queueMutex.withLock {
        val now = System.currentTimeMillis()
        for ((id, env) in outbox) {
            if (env.retryCount < env.maxRetries) {
                nextAttemptSchedule[id] = now
                try {
                    outboxDao?.updateRetry(id, DeliveryStatus.STORED_OFFLINE.name, env.retryCount, now)
                } catch (_: Exception) {}
            }
        }
    }

    /** Manually re-queues messages that previously reached maxRetries (never deleted silently). */
    suspend fun retryFailedMessages() = queueMutex.withLock {
        val now = System.currentTimeMillis()
        for ((id, env) in outbox) {
            val reset = env.copy(retryCount = 0, deliveryStatus = DeliveryStatus.STORED_OFFLINE)
            outbox[id] = reset
            nextAttemptSchedule[id] = now
            try {
                outboxDao?.updateRetry(id, DeliveryStatus.STORED_OFFLINE.name, 0, now)
            } catch (_: Exception) {}
        }
        publishStatusSnapshot()
    }

    /**
     * Enqueue a new message or defect report into the local durable outbox.
     * Prevents duplicates and persists locally first (offline-first).
     */
    suspend fun enqueue(envelope: MessageEnvelope): Boolean = queueMutex.withLock {
        if (outbox.containsKey(envelope.id) ||
            deliveredStore.containsKey(envelope.id) ||
            seenHashes.contains(envelope.contentHash)
        ) {
            Log.w(TAG, "Duplicate message detected (ID: ${envelope.id}). Skipping.")
            return false
        }

        val existsInDb = try {
            outboxDao?.existsByIdOrHash(envelope.id, envelope.contentHash) == true
        } catch (_: Exception) {
            false
        }
        if (existsInDb) {
            Log.w(TAG, "Duplicate message already persisted (ID: ${envelope.id}). Skipping.")
            return false
        }

        val now = System.currentTimeMillis()
        envelope.deliveryStatus = DeliveryStatus.STORED_OFFLINE
        outbox[envelope.id] = envelope
        seenHashes.add(envelope.contentHash)
        nextAttemptSchedule[envelope.id] = now
        _pendingCount.value = outbox.size
        publishStatusSnapshot()

        try {
            outboxDao?.upsert(envelope.toEntity(nextAttemptEpochMs = now))
        } catch (e: Exception) {
            Log.w(TAG, "Failed persisting outbox message ${envelope.id}: ${e.message}")
        }

        Log.i(TAG, "Message enqueued locally: [${envelope.priority}] ${envelope.messageType} (ID: ${envelope.id})")

        if (autoStartWorker && (envelope.priority == MessagePriority.CRITICAL_SOS || router.connectivityState.value == ConnectivityState.CONNECTED)) {
            scope.launch { processOutboxQueue() }
        }

        return true
    }

    private fun startSyncWorker() {
        scope.launch {
            while (isActive) {
                try {
                    processOutboxQueue()
                } catch (e: Exception) {
                    Log.e(TAG, "Error in store-and-forward worker loop: ${e.message}")
                }
                delay(SYNC_INTERVAL_MS)
            }
        }
    }

    /**
     * Core store-and-forward dispatch cycle.
     * Can be called directly by tests or manual "Sync Now" triggers.
     */
    suspend fun processOutboxQueue(nowMs: Long = System.currentTimeMillis()): Int = queueMutex.withLock {
        if (outbox.isEmpty()) {
            return 0
        }

        val activeTransport = router.activeTransport.value
        if (activeTransport == null) {
            Log.d(TAG, "Sync paused: All transports currently OFFLINE (${outbox.size} pending).")
            return 0
        }

        // 1. Filter items whose scheduled backoff has elapsed
        val eligibleEnvelopes = outbox.values.filter { env ->
            val scheduledAt = nextAttemptSchedule[env.id] ?: 0L
            nowMs >= scheduledAt
        }

        if (eligibleEnvelopes.isEmpty()) {
            return 0
        }

        // 2. Sort strictly by Priority weight (CRITICAL_SOS first), then oldest timestamp
        val sortedBatch = eligibleEnvelopes.sortedWith(
            compareByDescending<MessageEnvelope> { it.priority.weight }
                .thenBy { it.timestampEpochMs }
        ).take(10)

        sortedBatch.forEach { it.deliveryStatus = DeliveryStatus.TRANSMITTING }
        publishStatusSnapshot()

        Log.i(TAG, "Transmitting batch of ${sortedBatch.size} items over ${activeTransport.transportType.displayName}")

        // 3. Transmit batch over active transport (retry once if HTTP 401 re-auth succeeds)
        var result = activeTransport.transmitBatch(sortedBatch)
        if (result is TransmissionResult.ServerError && result.code == 401) {
            val reauthed = try {
                onAuthRequired?.invoke() == true
            } catch (_: Exception) {
                false
            }
            if (reauthed) {
                result = activeTransport.transmitBatch(sortedBatch)
            }
        }

        return when (val finalResult = result) {
            is TransmissionResult.Success -> {
                val ackMap = finalResult.acks.associateBy { it.messageId }
                var deliveredThisCycle = 0

                for (env in sortedBatch) {
                    val ack = ackMap[env.id]
                    if (ack != null && (ack.status == "ACCEPTED" || ack.status == "DUPLICATE_ACCEPTED")) {
                        env.deliveryStatus = DeliveryStatus.DELIVERED
                        env.ackReceivedAt = ack.receivedAtEpochMs
                        outbox.remove(env.id)
                        nextAttemptSchedule.remove(env.id)
                        deliveredStore[env.id] = env
                        _lastDeliveredId.value = env.id
                        _lastSuccessfulSyncEpochMs.value = ack.receivedAtEpochMs
                        deliveredThisCycle++
                        try {
                            outboxDao?.markDelivered(
                                id = env.id,
                                status = DeliveryStatus.DELIVERED.name,
                                ackReceivedAt = ack.receivedAtEpochMs,
                                attachmentId = env.attachmentId
                            )
                        } catch (_: Exception) {}
                        Log.i(TAG, "✓ Message ${env.id} DELIVERED & ACKNOWLEDGED by ${ack.gatewayId}")
                    } else {
                        handleRetry(env, nowMs)
                    }
                }
                _pendingCount.value = outbox.size
                publishStatusSnapshot()
                deliveredThisCycle
            }
            is TransmissionResult.ChannelUnavailable,
            is TransmissionResult.ServerError,
            is TransmissionResult.NetworkTimeout -> {
                Log.w(TAG, "Transmission failed (${finalResult::class.simpleName}). Scheduling backoff.")
                for (env in sortedBatch) {
                    handleRetry(env, nowMs)
                }
                _pendingCount.value = outbox.size
                publishStatusSnapshot()
                0
            }
        }
    }

    /**
     * Applies bounded exponential backoff with jitter.
     * Failed items are retained in the outbox (never silently deleted).
     */
    private suspend fun handleRetry(env: MessageEnvelope, now: Long) {
        val newRetries = env.retryCount + 1
        val updatedEnv = env.copy(retryCount = newRetries)

        if (newRetries >= env.maxRetries) {
            Log.e(TAG, "Message ${env.id} exceeded max retries (${env.maxRetries}). Halting auto-retry (data retained).")
            updatedEnv.deliveryStatus = DeliveryStatus.FAILED
            outbox[env.id] = updatedEnv
            nextAttemptSchedule[env.id] = Long.MAX_VALUE
            try {
                outboxDao?.updateRetry(env.id, DeliveryStatus.FAILED.name, newRetries, Long.MAX_VALUE)
            } catch (_: Exception) {}
            return
        }

        val baseDelay = (BASE_BACKOFF_MS * (2.0.pow(min(newRetries, 8)))).toLong()
        val cappedDelay = min(MAX_BACKOFF_MS, baseDelay)
        val jitter = Random.nextLong(0, (cappedDelay * 0.3).toLong().coerceAtLeast(100L))
        val nextAttempt = now + cappedDelay + jitter

        updatedEnv.deliveryStatus = DeliveryStatus.FAILED
        outbox[env.id] = updatedEnv
        nextAttemptSchedule[env.id] = nextAttempt

        try {
            outboxDao?.updateRetry(env.id, DeliveryStatus.FAILED.name, newRetries, nextAttempt)
        } catch (_: Exception) {}

        Log.d(TAG, "Retry #$newRetries for message ${env.id} scheduled in ${(cappedDelay + jitter) / 1000}s")
    }

    private fun publishStatusSnapshot() {
        val snapshot = HashMap<String, DeliveryStatus>(outbox.size + deliveredStore.size)
        deliveredStore.forEach { (id, env) -> snapshot[id] = env.deliveryStatus }
        outbox.forEach { (id, env) -> snapshot[id] = env.deliveryStatus }
        _deliveryStatusMap.value = snapshot
    }

    fun markExternalSyncSuccess(epochMs: Long = System.currentTimeMillis()) {
        _lastSuccessfulSyncEpochMs.value = epochMs
    }

    fun getAllPending(): List<MessageEnvelope> = outbox.values.toList()
    fun getAllDelivered(): List<MessageEnvelope> = deliveredStore.values.toList()
    fun getMessage(id: String): MessageEnvelope? = outbox[id] ?: deliveredStore[id]
    fun getNextAttemptTime(id: String): Long? = nextAttemptSchedule[id]

    private fun MessageEnvelope.toEntity(nextAttemptEpochMs: Long): OutboxMessageEntity {
        return OutboxMessageEntity(
            id = id,
            senderId = senderId,
            senderName = senderName,
            recipientId = recipientId,
            timestampEpochMs = timestampEpochMs,
            messageType = messageType,
            priority = priority.name,
            payloadJson = payloadJson,
            gpsLat = gpsLat,
            gpsLon = gpsLon,
            isLastKnownGps = isLastKnownGps,
            attachmentPath = attachmentPath,
            attachmentId = attachmentId,
            attachmentSha256 = attachmentSha256,
            attachmentContentType = attachmentContentType,
            retryCount = retryCount,
            maxRetries = maxRetries,
            deliveryStatus = deliveryStatus.name,
            ackReceivedAt = ackReceivedAt,
            contentHash = contentHash,
            nextAttemptEpochMs = nextAttemptEpochMs
        )
    }

    private fun OutboxMessageEntity.toEnvelope(): MessageEnvelope {
        val parsedPriority = runCatching { MessagePriority.valueOf(priority) }.getOrDefault(MessagePriority.NORMAL)
        val parsedStatus = runCatching { DeliveryStatus.valueOf(deliveryStatus) }.getOrDefault(DeliveryStatus.STORED_OFFLINE)
        return MessageEnvelope(
            id = id,
            senderId = senderId,
            senderName = senderName,
            recipientId = recipientId,
            timestampEpochMs = timestampEpochMs,
            messageType = messageType,
            priority = parsedPriority,
            payloadJson = payloadJson,
            gpsLat = gpsLat,
            gpsLon = gpsLon,
            isLastKnownGps = isLastKnownGps,
            attachmentPath = attachmentPath,
            attachmentSha256 = attachmentSha256,
            retryCount = retryCount,
            maxRetries = maxRetries,
            deliveryStatus = parsedStatus,
            ackReceivedAt = ackReceivedAt,
            contentHash = contentHash,
            attachmentId = attachmentId,
            attachmentContentType = attachmentContentType
        )
    }
}
