package com.stratum.ml

import com.stratum.data.model.DefectClass
import com.stratum.severity.EquipmentCriticality
import com.stratum.severity.SeverityEngine
import com.stratum.severity.SeverityLevel
import com.stratum.transport.DeliveryStatus
import com.stratum.transport.MessageEnvelope
import com.stratum.transport.MessagePriority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * Android Unit & Regression Verification Test Suite for Stratum ML & Severity Engine.
 * Tests taxonomy consistency, severity risk scoring, confidence threshold fallback,
 * and DTN offline queuing behavior.
 */
class ModelVerificationRegressionTest {

    @Test
    fun testCanonicalTaxonomyAlignment() {
        val expectedTaxonomy = listOf(
            "CORROSION_RUST",
            "STRUCTURAL_CRACK",
            "WELD_DEFECT",
            "SURFACE_DAMAGE",
            "SOUND_EQUIPMENT"
        )
        assertEquals(5, InferenceEngine.CANONICAL_TAXONOMY.size)
        assertEquals(expectedTaxonomy, InferenceEngine.CANONICAL_TAXONOMY)
        assertEquals(expectedTaxonomy, File("src/main/assets/labels.txt").readLines())
        assertEquals(5, InferenceEngine.CLASS_LABELS.size)
    }

    @Test
    fun testDefectKeyNormalization() {
        assertEquals("CORROSION_RUST", SeverityEngine.normalizeDefectKey("Corrosion & Rust"))
        assertEquals("CORROSION_RUST", SeverityEngine.normalizeDefectKey("CORROSION_RUST"))
        assertEquals("STRUCTURAL_CRACK", SeverityEngine.normalizeDefectKey("Structural Crack"))
        assertEquals("WELD_DEFECT", SeverityEngine.normalizeDefectKey("Weld Anomaly"))
        assertEquals("SURFACE_DAMAGE", SeverityEngine.normalizeDefectKey("Surface Damage"))
        assertEquals("SOUND_EQUIPMENT", SeverityEngine.normalizeDefectKey("Sound Equipment"))
        assertEquals("SOUND_EQUIPMENT", SeverityEngine.normalizeDefectKey("No Defect"))
    }

    @Test
    fun testSeverityCalculationsAndEquipmentTiers() {
        // Tier 1 Critical: Wellhead (weight = 1.0) with High-Confidence Crack (weight = 1.0)
        // Score = 0.95 * 1.0 * 1.0 = 0.95 >= 0.65 -> CRITICAL
        val criticalRec = SeverityEngine.evaluate(
            defectClass = "STRUCTURAL_CRACK",
            confidence = 0.95f,
            machineId = "WELLHEAD-X02"
        )
        assertEquals(SeverityLevel.CRITICAL, criticalRec.level)
        assertTrue(criticalRec.riskScore >= 0.65f)

        // Tier 2 Essential: Pump (weight = 0.65) with Corrosion (weight = 0.75)
        // Score = 0.90 * 0.75 * 0.65 = 0.43875 >= 0.42 -> HIGH
        val highRec = SeverityEngine.evaluate(
            defectClass = "CORROSION_RUST",
            confidence = 0.90f,
            machineId = "PUMP-SEAWATER-04"
        )
        assertEquals(SeverityLevel.HIGH, highRec.level)
        assertTrue(highRec.riskScore in 0.42f..0.65f)

        // Tier 3 Utility: Deck Walkway (weight = 0.35) with Surface Damage (weight = 0.40)
        // Score = 0.80 * 0.40 * 0.35 = 0.112 < 0.20 -> LOW
        val lowRec = SeverityEngine.evaluate(
            defectClass = "SURFACE_DAMAGE",
            confidence = 0.80f,
            machineId = "WALKWAY-DECK3"
        )
        assertEquals(SeverityLevel.LOW, lowRec.level)
        assertTrue(lowRec.riskScore < 0.20f)

        // Sound Equipment -> SOUND level, risk = 0.0
        val soundRec = SeverityEngine.evaluate(
            defectClass = "SOUND_EQUIPMENT",
            confidence = 0.96f,
            machineId = "PUMP-SEAWATER-04"
        )
        assertEquals(SeverityLevel.SOUND, soundRec.level)
        assertEquals(0.0f, soundRec.riskScore, 0.001f)
    }

    @Test
    fun testConfidenceThresholdBehaviorRequiresInspection() {
        val defaultThreshold = 0.65f

        // High confidence (0.90 >= 0.65) -> Confirmed action level HIGH
        val confirmedRec = SeverityEngine.evaluate(
            defectClass = "CORROSION_RUST",
            confidence = 0.90f,
            machineId = "PUMP-SEAWATER-04",
            confidenceThreshold = defaultThreshold
        )
        assertEquals(SeverityLevel.HIGH, confirmedRec.level)
        assertFalse(confirmedRec.rationale.contains("REQUIRES_INSPECTION"))

        // Uncertain confidence (< 0.65) -> Routed to REQUIRES_INSPECTION fallback
        val uncertainRec = SeverityEngine.evaluate(
            defectClass = "CORROSION_RUST",
            confidence = 0.52f,
            machineId = "PUMP-SEAWATER-04",
            confidenceThreshold = defaultThreshold
        )
        assertEquals(SeverityLevel.REQUIRES_INSPECTION, uncertainRec.level)
        assertTrue(uncertainRec.rationale.contains("REQUIRES_INSPECTION"))
        assertTrue(uncertainRec.protocolGuidance.contains("MANUAL INSPECTION REQUIRED"))
    }

    @Test
    fun testDtnOfflinePriorityOrdering() {
        val sosEnv = MessageEnvelope(
            id = UUID.randomUUID().toString(),
            senderId = "WORKER-1",
            senderName = "Inspector Alice",
            recipientId = "SUPERVISOR",
            timestampEpochMs = 1000L,
            priority = MessagePriority.CRITICAL_SOS,
            messageType = "SOS_ALERT",
            payloadJson = """{"text": "Gas leak detected"}"""
        )

        val routineEnv = MessageEnvelope(
            id = UUID.randomUUID().toString(),
            senderId = "WORKER-1",
            senderName = "Inspector Alice",
            recipientId = "SUPERVISOR",
            timestampEpochMs = 900L, // Arrived earlier
            priority = MessagePriority.NORMAL,
            messageType = "INSPECTION_REPORT",
            payloadJson = """{"text": "Deck inspection normal"}"""
        )

        val batch = listOf(routineEnv, sosEnv)
        val sorted = batch.sortedWith(
            compareByDescending<MessageEnvelope> { it.priority.weight }
                .thenBy { it.timestampEpochMs }
        )

        // CRITICAL_SOS must preempt routine messages regardless of arrival time
        assertEquals(sosEnv.id, sorted[0].id)
        assertEquals(MessagePriority.CRITICAL_SOS, sorted[0].priority)
        assertEquals(DeliveryStatus.STORED_OFFLINE, sosEnv.deliveryStatus)
    }
}
