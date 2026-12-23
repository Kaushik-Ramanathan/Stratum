package com.stratum.sync

import com.stratum.ml.ModelAdapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CheckpointVerifierTest {

    @Test
    fun testValidCheckpointPassesVerification() {
        val adapter = ModelAdapter()
        val bytes = adapter.serialize()
        val expectedSha = CheckpointVerifier.sha256Hex(bytes)

        val result = CheckpointVerifier.verify(bytes, expectedSha)
        assertTrue("Expected valid verification result, got $result", result is CheckpointVerificationResult.Valid)

        val valid = result as CheckpointVerificationResult.Valid
        assertEquals(expectedSha, valid.sha256)
        assertEquals(bytes.size, valid.sizeBytes)

        // Ensure deserialized adapter produces identical predictions
        val probe = FloatArray(ModelAdapter.FEATURE_DIM) { 0.15f }
        val orig = adapter.forward(probe)
        val restored = valid.adapter.forward(probe)
        for (i in orig.indices) {
            assertEquals(orig[i], restored[i], 0.0001f)
        }
    }

    @Test
    fun testSha256MismatchRejected() {
        val bytes = ModelAdapter().serialize()
        val result = CheckpointVerifier.verify(bytes, "0".repeat(64))
        assertTrue(result is CheckpointVerificationResult.Invalid)
        assertTrue((result as CheckpointVerificationResult.Invalid).reason.contains("SHA-256"))
    }

    @Test
    fun testCorruptedMagicHeaderRejected() {
        val bytes = ModelAdapter().serialize()
        bytes[0] = 0x00
        bytes[1] = 0x00
        val result = CheckpointVerifier.verify(bytes)
        assertTrue(result is CheckpointVerificationResult.Invalid)
        assertTrue((result as CheckpointVerificationResult.Invalid).reason.contains("magic", ignoreCase = true))
    }

    @Test
    fun testTruncatedPayloadRejected() {
        val bytes = ModelAdapter().serialize().copyOf(1024)
        val result = CheckpointVerifier.verify(bytes)
        assertTrue(result is CheckpointVerificationResult.Invalid)
    }

    @Test
    fun testNanWeightInjectionRejected() {
        val bytes = ModelAdapter().serialize()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.putFloat(32, Float.NaN)
        val result = CheckpointVerifier.verify(bytes)
        assertTrue(result is CheckpointVerificationResult.Invalid)
        assertTrue((result as CheckpointVerificationResult.Invalid).reason.contains("non-finite"))
    }

    @Test
    fun testInfinityWeightInjectionRejected() {
        val bytes = ModelAdapter().serialize()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.putFloat(40, Float.POSITIVE_INFINITY)
        val result = CheckpointVerifier.verify(bytes)
        assertTrue(result is CheckpointVerificationResult.Invalid)
        assertTrue((result as CheckpointVerificationResult.Invalid).reason.contains("non-finite"))
    }

    @Test
    fun testOutdatedFormatVersionRejected() {
        val bytes = ModelAdapter().serialize()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(4, 99) // incompatible format version
        val result = CheckpointVerifier.verify(bytes)
        assertTrue(result is CheckpointVerificationResult.Invalid)
        assertTrue((result as CheckpointVerificationResult.Invalid).reason.contains("version", ignoreCase = true))
    }

    @Test
    fun testIncompatibleClassDimensionsRejected() {
        val bytes = ModelAdapter().serialize()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(20, 5) // incompatible numClasses (expected 4)
        val result = CheckpointVerifier.verify(bytes)
        assertTrue(result is CheckpointVerificationResult.Invalid)
        assertTrue((result as CheckpointVerificationResult.Invalid).reason.contains("dimension", ignoreCase = true))
    }

    @Test
    fun testConflictResolutionMatrix() {
        assertEquals(
            ConflictDecision.REMOTE_NEWER,
            CheckpointVerifier.resolveConflict(localVersion = 1, localTimestamp = 5000L, remoteVersion = 2, remoteTimestamp = 1000L)
        )
        assertEquals(
            ConflictDecision.LOCAL_NEWER,
            CheckpointVerifier.resolveConflict(localVersion = 3, localTimestamp = 1000L, remoteVersion = 2, remoteTimestamp = 9000L)
        )
        assertEquals(
            ConflictDecision.REMOTE_NEWER,
            CheckpointVerifier.resolveConflict(localVersion = 2, localTimestamp = 1000L, remoteVersion = 2, remoteTimestamp = 2000L)
        )
        assertEquals(
            ConflictDecision.LOCAL_NEWER,
            CheckpointVerifier.resolveConflict(localVersion = 2, localTimestamp = 3000L, remoteVersion = 2, remoteTimestamp = 2000L)
        )
        assertEquals(
            ConflictDecision.EQUAL,
            CheckpointVerifier.resolveConflict(localVersion = 2, localTimestamp = 2000L, remoteVersion = 2, remoteTimestamp = 2000L)
        )
    }
}
