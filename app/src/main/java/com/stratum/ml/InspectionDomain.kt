package com.stratum.ml

import com.stratum.data.model.Detection
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** An unsupported photo is neither a defect nor a finding of sound equipment. */
sealed interface InspectionResult {
    val detections: List<Detection>

    data class Assessed(override val detections: List<Detection>) : InspectionResult

    /** An ambiguous inspection is never a clearance, finding, or automatic alert. */
    object Inconclusive : InspectionResult {
        override val detections = emptyList<Detection>()
    }

    object OutsideDomain : InspectionResult {
        override val detections = emptyList<Detection>()
    }
}

/** Measures the fraction of a pooled MobileNet embedding in the inspection subspace. */
internal class InspectionDomain private constructor(
    private val threshold: Float,
    private val axes: Array<FloatArray>
) {
    fun accepts(features: FloatArray): Boolean {
        require(features.size == InferenceEngine.CHANNELS)
        var total = 0f
        for (value in features) total += value * value
        check(total.isFinite()) { "Invalid backbone output" }
        if (total == 0f) return false
        var projected = 0f
        for (axis in axes) {
            var dot = 0f
            for (i in features.indices) dot += axis[i] * features[i]
            projected += dot * dot
        }
        return projected >= threshold * total
    }

    companion object {
        const val FILE = "inspection_domain.bin"
        private const val RANK = 32

        fun load(bytes: ByteArray): InspectionDomain {
            require(bytes.size == 8 + RANK * InferenceEngine.CHANNELS * Float.SIZE_BYTES)
            require(String(bytes, 0, 4, Charsets.US_ASCII) == "SID1")
            val data = ByteBuffer.wrap(bytes, 4, bytes.size - 4).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            val threshold = data.get()
            require(threshold > 0f && threshold < 1f)
            val axes = Array(RANK) {
                FloatArray(InferenceEngine.CHANNELS).also { row ->
                    data.get(row)
                    require(row.all { it.isFinite() })
                }
            }
            return InspectionDomain(threshold, axes)
        }
    }
}
