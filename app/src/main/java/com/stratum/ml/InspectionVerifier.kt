package com.stratum.ml

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/** A second opinion using spatial detail already available from the offline backbone. */
internal class InspectionVerifier private constructor(
    private val outsideCutoff: Float,
    private val weights: Array<FloatArray>
) {
    // Regression scores are support signals, not probabilities shown to the inspector.
    fun checkFrame(mean: FloatArray, spatial: FloatArray): Evidence {
        require(mean.size == CHANNELS && spatial.size == CELLS * CHANNELS)
        val deviation = FloatArray(CHANNELS)
        val peak = FloatArray(CHANNELS) { Float.NEGATIVE_INFINITY }
        for (cell in 0 until CELLS) {
            for (channel in 0 until CHANNELS) {
                val value = spatial[cell * CHANNELS + channel]
                val delta = value - mean[channel]
                deviation[channel] += delta * delta
                peak[channel] = maxOf(peak[channel], value)
            }
        }
        for (i in deviation.indices) deviation[i] = sqrt(deviation[i] / CELLS)
        val scores = FloatArray(weights.size) { weights[it].last() }
        for ((block, vector) in arrayOf(mean, deviation, peak).withIndex()) {
            var squaredNorm = 0f
            for (v in vector) squaredNorm += v * v
            val norm = sqrt(squaredNorm).coerceAtLeast(1e-8f)
            for (j in weights.indices) {
                var dot = 0f
                for (i in vector.indices) dot += weights[j][block * CHANNELS + i] * vector[i]
                scores[j] += dot / norm
            }
        }
        check(scores.all { it.isFinite() }) { "Invalid inspection features" }
        val bestDefect = (0 until SOUND).maxOf { scores[it] }
        return Evidence(scores.last() >= outsideCutoff, scores[SOUND] > bestDefect, scores[SOUND])
    }

    data class Evidence(val outside: Boolean, val favorsSound: Boolean, val soundSupport: Float) {
        fun decide(probabilities: FloatArray): Decision {
            check(probabilities.size == SOUND + 1 &&
                probabilities.all { it.isFinite() && it in 0f..1f } &&
                probabilities.sum() in 0.99f..1.01f) { "Invalid inspection probabilities" }
            if (outside) return Decision.OUTSIDE
            val best = probabilities.indices.maxBy { probabilities[it] }
            val confidence = probabilities[best]
            if (best == SOUND) {
                // Require agreement. Less decisive sound predictions also need strong
                // spatial support. Neither threshold is a certified safety guarantee.
                return if (favorsSound && confidence >= 0.75f &&
                    (confidence >= 0.95f || soundSupport >= 0.80f)
                ) Decision.SOUND else Decision.REVIEW
            }
            if (confidence < InferenceEngine.CONFIDENCE_THRESHOLD || favorsSound) return Decision.REVIEW
            return Decision.DEFECT
        }
    }

    enum class Decision { OUTSIDE, REVIEW, SOUND, DEFECT }

    companion object {
        const val FILE = "inspection_verifier.bin"
        private const val SOUND = 4
        private const val CHANNELS = InferenceEngine.CHANNELS
        private const val CELLS = InferenceEngine.SPATIAL_H * InferenceEngine.SPATIAL_W
        private const val ROW = 3 * CHANNELS + 1

        fun load(bytes: ByteArray): InspectionVerifier {
            require(bytes.size == 8 + (SOUND + 2) * ROW * Float.SIZE_BYTES)
            require(String(bytes, 0, 4, Charsets.US_ASCII) == "SIV1")
            val data = ByteBuffer.wrap(bytes, 4, bytes.size - 4).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            val cutoff = data.get()
            require(cutoff > 0f && cutoff <= 1f)
            val weights = Array(SOUND + 2) {
                FloatArray(ROW).also { row ->
                    data.get(row)
                    require(row.all { it.isFinite() })
                }
            }
            return InspectionVerifier(cutoff, weights)
        }
    }
}
