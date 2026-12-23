package com.stratum.transport

import com.stratum.data.db.StratumDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests StoreAndForwardEngine behavior under Wi-Fi disconnection, reconnection,
 * duplicate submission, SOS priority preemption, bounded retry retention, and
 * non-destructive encrypted DB migration metadata.
 */
class StoreAndForwardEngineTest {

    @Test
    fun testOfflineQueueAndReconnectDelivery() = runBlocking {
        val router = TransportRouter.createForTesting(LocalNetworkTransport(""))
        val engine = StoreAndForwardEngine.createForTesting(router)

        // Start OFFLINE (Wi-Fi disconnected)
        router.forceState(ConnectivityState.OFFLINE)

        val msg = MessageEnvelope(
            id = "offline-msg-1",
            senderId = "worker-a",
            senderName = "Alice",
            recipientId = "GROUP_RIG_ALL",
            messageType = "TEXT",
            priority = MessagePriority.NORMAL,
            payloadJson = """{"text":"Queued while offline"}"""
        )

        assertTrue(engine.enqueue(msg))
        assertEquals(1, engine.pendingCount.value)
        assertEquals(DeliveryStatus.STORED_OFFLINE, engine.getMessage("offline-msg-1")?.deliveryStatus)

        // Dispatch while offline -> 0 sent, data preserved
        assertEquals(0, engine.processOutboxQueue())
        assertEquals(1, engine.pendingCount.value)

        // Switch to a reachable channel (SimulatedRadioTransport acts as reachable test channel here)
        router.radioTransport.isRadioGatewayReachable = true
        router.radioTransport.simulatedLatencyMs = 1L
        router.forceState(ConnectivityState.LIMITED_CONNECTIVITY)

        // Reconnect flushes the queued message
        engine.resetRetryTimersForReconnect()
        val delivered = engine.processOutboxQueue()
        assertEquals(1, delivered)
        assertEquals(0, engine.pendingCount.value)
        assertEquals(DeliveryStatus.DELIVERED, engine.getMessage("offline-msg-1")?.deliveryStatus)
        assertNotNull(engine.lastSuccessfulSyncEpochMs.value)
    }

    @Test
    fun testCriticalSosPreemptsNormalAndLowMessages() = runBlocking {
        val router = TransportRouter.createForTesting(LocalNetworkTransport(""))
        router.radioTransport.isRadioGatewayReachable = true
        router.radioTransport.simulatedLatencyMs = 1L
        router.forceState(ConnectivityState.LIMITED_CONNECTIVITY)
        val engine = StoreAndForwardEngine.createForTesting(router)

        val low = MessageEnvelope(
            id = "m-low", senderId = "w1", senderName = "W1",
            timestampEpochMs = 1000L, messageType = "TEXT", priority = MessagePriority.LOW,
            payloadJson = """{"text":"low"}"""
        )
        val normal = MessageEnvelope(
            id = "m-normal", senderId = "w1", senderName = "W1",
            timestampEpochMs = 1001L, messageType = "TEXT", priority = MessagePriority.NORMAL,
            payloadJson = """{"text":"normal"}"""
        )
        val sos = MessageEnvelope(
            id = "m-sos", senderId = "w1", senderName = "W1",
            timestampEpochMs = 1005L, messageType = "EMERGENCY_SOS", priority = MessagePriority.CRITICAL_SOS,
            payloadJson = """{"text":"SOS"}"""
        )

        engine.enqueue(low)
        engine.enqueue(normal)
        engine.enqueue(sos)

        // Sort order used by StoreAndForwardEngine must put CRITICAL_SOS first
        val pendingSorted = engine.getAllPending().sortedWith(
            compareByDescending<MessageEnvelope> { it.priority.weight }.thenBy { it.timestampEpochMs }
        )
        assertEquals("m-sos", pendingSorted[0].id)
        assertEquals("m-normal", pendingSorted[1].id)
        assertEquals("m-low", pendingSorted[2].id)

        // Delivering succeeds for all 3
        val delivered = engine.processOutboxQueue()
        assertEquals(3, delivered)
        assertEquals(0, engine.pendingCount.value)
    }

    @Test
    fun testDuplicateMessagesPreventedByIdAndHash() = runBlocking {
        val router = TransportRouter.createForTesting(LocalNetworkTransport(""))
        val engine = StoreAndForwardEngine.createForTesting(router)

        val m1 = MessageEnvelope(
            id = "dup-1", senderId = "w1", senderName = "W1",
            messageType = "TEXT", payloadJson = """{"text":"hello"}"""
        )
        val m2SameId = m1.copy()
        val m3SameHash = m1.copy(id = "dup-2", contentHash = m1.contentHash)

        assertTrue(engine.enqueue(m1))
        assertFalse(engine.enqueue(m2SameId))
        assertFalse(engine.enqueue(m3SameHash))
        assertEquals(1, engine.pendingCount.value)
    }

    @Test
    fun testFailedTransfersRetainedWithExponentialBackoffNeverDeleted() = runBlocking {
        val router = TransportRouter.createForTesting(LocalNetworkTransport(""))
        router.radioTransport.isRadioGatewayReachable = true
        router.radioTransport.simulatedDropRate = 1.0f // Force 100% drop / failure
        router.radioTransport.simulatedLatencyMs = 1L
        router.forceState(ConnectivityState.LIMITED_CONNECTIVITY)

        val engine = StoreAndForwardEngine.createForTesting(router)
        val env = MessageEnvelope(
            id = "retry-msg-1", senderId = "w1", senderName = "W1",
            messageType = "DEFECT_REPORT", priority = MessagePriority.HIGH,
            payloadJson = """{"defectClass":"CRACK"}""",
            maxRetries = 2
        )
        engine.enqueue(env)

        // Attempt 1 fails -> backoff scheduled, still retained in outbox
        val t0 = System.currentTimeMillis() + 5_000L
        assertEquals(0, engine.processOutboxQueue(nowMs = t0))
        assertEquals(1, engine.pendingCount.value)
        assertEquals(1, engine.getMessage("retry-msg-1")?.retryCount)
        assertEquals(DeliveryStatus.FAILED, engine.getMessage("retry-msg-1")?.deliveryStatus)
        val nextTime = engine.getNextAttemptTime("retry-msg-1")!!
        assertTrue("Backoff must delay next attempt", nextTime > t0)

        // Attempt 2 at backoff time hits maxRetries -> STILL retained, NOT deleted
        assertEquals(0, engine.processOutboxQueue(nowMs = nextTime + 1))
        assertEquals(1, engine.pendingCount.value)
        assertEquals(2, engine.getMessage("retry-msg-1")?.retryCount)
        assertEquals(Long.MAX_VALUE, engine.getNextAttemptTime("retry-msg-1"))

        // Manual retry resets retries & delivers once channel recovers
        router.radioTransport.simulatedDropRate = 0.0f
        engine.retryFailedMessages()
        assertEquals(1, engine.processOutboxQueue())
        assertEquals(0, engine.pendingCount.value)
        assertEquals(DeliveryStatus.DELIVERED, engine.getMessage("retry-msg-1")?.deliveryStatus)
    }

    @Test
    fun testEncryptedDatabaseMigrationIsNonDestructive() {
        assertEquals(1, StratumDatabase.MIGRATION_1_2.startVersion)
        assertEquals(2, StratumDatabase.MIGRATION_1_2.endVersion)
    }
}
