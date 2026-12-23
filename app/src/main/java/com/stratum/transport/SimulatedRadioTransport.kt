package com.stratum.transport

import kotlinx.coroutines.delay
import java.util.Random

/**
 * Realistic Software Abstraction for Future Industrial Edge Transports (UHF Industrial Packet Radio).
 *
 * Simulates:
 * - Low baud-rate throughput (delay injection)
 * - Configurable packet loss rates (BER simulation)
 * - Message fragmentation & ACK returns
 *
 * Allows developers and evaluators to test delay-tolerant communication
 * without requiring physical external hardware modules.
 */
class SimulatedRadioTransport(
    var simulatedDropRate: Float = 0.0f,  // 0.0 = perfect, 0.5 = 50% packet drop
    var simulatedLatencyMs: Long = 150L,
    var isRadioGatewayReachable: Boolean = false
) : TransportChannel {

    override val transportType: TransportType = TransportType.SIMULATED_RADIO

    private val random = Random(42)

    override suspend fun isAvailable(): Boolean {
        return isRadioGatewayReachable
    }

    override suspend fun transmitBatch(envelopes: List<MessageEnvelope>): TransmissionResult {
        if (!isRadioGatewayReachable) {
            return TransmissionResult.ChannelUnavailable("Radio gateway out of range / signal obstructed")
        }

        // Simulate transmission latency over low-bandwidth link
        delay(simulatedLatencyMs * envelopes.size)

        val acks = mutableListOf<AckReceipt>()
        for (env in envelopes) {
            // Check for simulated packet drop
            if (random.nextFloat() < simulatedDropRate) {
                // Drop packet
                continue
            }
            acks.add(
                AckReceipt(
                    messageId = env.id,
                    status = "ACCEPTED",
                    receivedAtEpochMs = System.currentTimeMillis(),
                    gatewayId = "RADIO_RELAY_SUBSEA"
                )
            )
        }

        return if (acks.isNotEmpty()) {
            TransmissionResult.Success(acks)
        } else {
            TransmissionResult.NetworkTimeout(Exception("All packets dropped due to RF interference"))
        }
    }

    override suspend fun pollIncoming(workerId: String, sinceEpochMs: Long): List<MessageEnvelope> {
        return emptyList()
    }
}
