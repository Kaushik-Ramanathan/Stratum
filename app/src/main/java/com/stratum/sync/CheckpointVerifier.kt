package com.stratum.sync

import com.stratum.ml.ModelAdapter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

enum class ConflictDecision {
    LOCAL_NEWER,
    REMOTE_NEWER,
    EQUAL
}

sealed class CheckpointVerificationResult {
    data class Valid(
        val adapter: ModelAdapter,
        val sha256: String,
        val sizeBytes: Int,
        val paramCount: Int
    ) : CheckpointVerificationResult()

    data class Invalid(val reason: String) : CheckpointVerificationResult()
}

/**
 * Pure Kotlin verifier and conflict resolver for model adapter checkpoints
 * transferred through the local Wi-Fi gateway.
 *
 * Guarantees transferred weight payloads are intact, dimension-compatible,
 * finite (no NaN/Inf), and checksum-matched BEFORE loading into ModelManager.
 */
object CheckpointVerifier {

    const val CHECKPOINT_MAGIC = 0x4C4F5241
    const val CHECKPOINT_FORMAT_VERSION = 1
    const val MAX_CHECKPOINT_BYTES = 5 * 1024 * 1024

    fun resolveConflict(
        localVersion: Int,
        localTimestamp: Long,
        remoteVersion: Int,
        remoteTimestamp: Long
    ): ConflictDecision {
        val isRemoteNewer = (remoteVersion > localVersion) ||
            (remoteVersion == localVersion && remoteTimestamp > localTimestamp)
        val isLocalNewer = (localVersion > remoteVersion) ||
            (localVersion == remoteVersion && localTimestamp > remoteTimestamp)
        return when {
            isRemoteNewer -> ConflictDecision.REMOTE_NEWER
            isLocalNewer -> ConflictDecision.LOCAL_NEWER
            else -> ConflictDecision.EQUAL
        }
    }

    fun sha256Hex(data: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(data)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun verify(weights: ByteArray, expectedSha256: String? = null): CheckpointVerificationResult {
        if (weights.size < 32) {
            return CheckpointVerificationResult.Invalid("Checkpoint payload too small (${weights.size} bytes)")
        }
        if (weights.size > MAX_CHECKPOINT_BYTES) {
            return CheckpointVerificationResult.Invalid("Checkpoint payload exceeds max limit (${weights.size} bytes)")
        }

        val actualSha = sha256Hex(weights)
        if (!expectedSha256.isNullOrBlank() && actualSha != expectedSha256.trim().lowercase()) {
            return CheckpointVerificationResult.Invalid("Checkpoint SHA-256 checksum mismatch")
        }

        return try {
            val buf = ByteBuffer.wrap(weights).order(ByteOrder.LITTLE_ENDIAN)
            val magic = buf.int
            if (magic != CHECKPOINT_MAGIC) {
                return CheckpointVerificationResult.Invalid("Invalid checkpoint header magic: 0x${magic.toString(16)}")
            }
            val fmtVersion = buf.int
            if (fmtVersion != CHECKPOINT_FORMAT_VERSION) {
                return CheckpointVerificationResult.Invalid("Unsupported checkpoint format version: $fmtVersion")
            }

            val dim0 = buf.int
            val dim1 = buf.int
            val dim2 = buf.int
            val dim3 = buf.int
            val totalFloats = buf.int
            buf.int // reserved

            if (dim0 != ModelAdapter.FEATURE_DIM || dim1 != 128 || dim2 != 32 || dim3 != 4) {
                return CheckpointVerificationResult.Invalid(
                    "Checkpoint dimension mismatch: got ($dim0, $dim1, $dim2, $dim3)"
                )
            }

            val expectedByteSize = 32 + totalFloats * 4
            if (totalFloats <= 0 || weights.size != expectedByteSize) {
                return CheckpointVerificationResult.Invalid(
                    "Checkpoint size mismatch: expected $expectedByteSize bytes for $totalFloats floats, got ${weights.size}"
                )
            }

            // Stage-deserialize into a fresh ModelAdapter instance (validates dimensions)
            val staged = ModelAdapter()
            if (totalFloats != staged.paramCount()) {
                return CheckpointVerificationResult.Invalid(
                    "Checkpoint parameter count mismatch: got $totalFloats, expected ${staged.paramCount()}"
                )
            }
            staged.deserialize(weights)

            // Reject any NaN or Infinite weights before touching active inference state
            val allArrays = listOf(staged.w1, staged.b1, staged.w2, staged.b2, staged.w3, staged.b3)
            for (arr in allArrays) {
                for (v in arr) {
                    if (!v.isFinite()) {
                        return CheckpointVerificationResult.Invalid("Checkpoint contains non-finite (NaN/Inf) weights")
                    }
                }
            }

            CheckpointVerificationResult.Valid(
                adapter = staged,
                sha256 = actualSha,
                sizeBytes = weights.size,
                paramCount = totalFloats
            )
        } catch (e: Exception) {
            CheckpointVerificationResult.Invalid("Checkpoint verification failed: ${e.message}")
        }
    }
}
