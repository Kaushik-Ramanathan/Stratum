package com.stratum.transport

/**
 * Pluggable Physical/Logical Transport Channel Interface.
 *
 * Decouples the application domain and store-and-forward engine
 * from any concrete networking medium (Wi-Fi, Ethernet, VSAT, UHF Radio).
 */
interface TransportChannel {
    val transportType: TransportType
    
    /** Returns true if this physical channel is currently active and reachable */
    suspend fun isAvailable(): Boolean
    
    /** Transmits a batch of message envelopes over this transport */
    suspend fun transmitBatch(envelopes: List<MessageEnvelope>): TransmissionResult
    
    /** Polls the gateway for incoming broadcasts or messages targeted to this device */
    suspend fun pollIncoming(workerId: String, sinceEpochMs: Long): List<MessageEnvelope>
}
