package com.stratum.ml

import android.util.Log
import com.stratum.data.model.DefectClass
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * On-Device Model Adapter — a small trainable MLP classification head running in pure Kotlin.
 *
 * Architecture:
 *   Input(960) → Linear(960, 128) + ReLU → Linear(128, 32) + ReLU → Linear(32, 4) + Softmax
 *
 * Total trainable params: 960×128 + 128 + 128×32 + 32 + 32×4 + 4 = 127,268
 * Serialized size: ~497 KB
 */
class ModelAdapter(
    private val inputDim: Int = FEATURE_DIM,
    private val hidden1: Int = 128,
    private val hidden2: Int = 32,
    private val numClasses: Int = DefectClass.numClasses
) {
    companion object {
        const val TAG = "ModelAdapter"
        const val FEATURE_DIM = 960 // MobileNetV3-Large without top
        private const val MAGIC = 0x4C4F5241 // Binary checkpoint header magic
        private const val VERSION = 1
    }

    // Layer 1: inputDim → hidden1
    var w1 = Tensor.heInit(inputDim, hidden1)
    var b1 = Tensor.zeros(hidden1)

    // Layer 2: hidden1 → hidden2
    var w2 = Tensor.heInit(hidden1, hidden2)
    var b2 = Tensor.zeros(hidden2)

    // Layer 3: hidden2 → numClasses
    var w3 = Tensor.heInit(hidden2, numClasses)
    var b3 = Tensor.zeros(numClasses)

    // Cache for backprop (single sample)
    private var cacheInput = FloatArray(0)
    private var cacheZ1 = FloatArray(0)
    private var cacheA1 = FloatArray(0)
    private var cacheZ2 = FloatArray(0)
    private var cacheA2 = FloatArray(0)
    private var cacheOutput = FloatArray(0)

    /** Forward pass: features(inputDim) → probabilities(numClasses) */
    fun forward(features: FloatArray): FloatArray {
        require(features.size == inputDim) { "Expected $inputDim features, got ${features.size}" }

        cacheInput = features

        // Layer 1: inputDim -> hidden1
        val z1 = FloatArray(hidden1)
        for (j in 0 until hidden1) {
            var sum = b1[j]
            for (i in 0 until inputDim) {
                sum += w1[i * hidden1 + j] * features[i]
            }
            z1[j] = sum
        }
        cacheZ1 = z1
        cacheA1 = Tensor.relu(z1)

        // Layer 2
        val z2 = FloatArray(hidden2)
        for (j in 0 until hidden2) {
            var sum = b2[j]
            for (i in 0 until hidden1) {
                sum += w2[i * hidden2 + j] * cacheA1[i]
            }
            z2[j] = sum
        }
        cacheZ2 = z2
        cacheA2 = Tensor.relu(z2)

        // Layer 3
        val z3 = FloatArray(numClasses)
        for (j in 0 until numClasses) {
            var sum = b3[j]
            for (i in 0 until hidden2) {
                sum += w3[i * numClasses + j] * cacheA2[i]
            }
            z3[j] = sum
        }
        cacheOutput = Tensor.softmax(z3)
        return cacheOutput
    }

    /** Predict: returns (classIndex, confidence) */
    fun predict(features: FloatArray): Pair<Int, Float> {
        val probs = forward(features)
        val maxIdx = probs.indices.maxByOrNull { probs[it] } ?: 0
        return Pair(maxIdx, probs[maxIdx])
    }

    /**
     * Backward pass + SGD weight update for a single sample.
     * Returns the loss value.
     */
    fun backward(features: FloatArray, targetClassIndex: Int, learningRate: Float = 0.001f): Float {
        // Forward pass (populates caches)
        val probs = forward(features)
        val loss = Tensor.crossEntropyLoss(probs, targetClassIndex)

        // --- Gradient of softmax + cross-entropy ---
        val dz3 = probs.copyOf()
        dz3[targetClassIndex] -= 1f

        // --- Layer 3 gradients ---
        val da2 = FloatArray(hidden2)
        for (i in 0 until hidden2) {
            for (j in 0 until numClasses) {
                w3[i * numClasses + j] -= learningRate * cacheA2[i] * dz3[j]
                da2[i] += w3[i * numClasses + j] * dz3[j]
            }
        }
        for (j in 0 until numClasses) {
            b3[j] -= learningRate * dz3[j]
        }

        // --- Layer 2 gradients ---
        val dz2 = Tensor.elementMul(da2, Tensor.reluDerivative(cacheZ2))
        val da1 = FloatArray(hidden1)
        for (i in 0 until hidden1) {
            for (j in 0 until hidden2) {
                w2[i * hidden2 + j] -= learningRate * cacheA1[i] * dz2[j]
                da1[i] += w2[i * hidden2 + j] * dz2[j]
            }
        }
        for (j in 0 until hidden2) {
            b2[j] -= learningRate * dz2[j]
        }

        // --- Layer 1 gradients ---
        val dz1 = Tensor.elementMul(da1, Tensor.reluDerivative(cacheZ1))
        for (i in 0 until inputDim) {
            for (j in 0 until hidden1) {
                w1[i * hidden1 + j] -= learningRate * features[i] * dz1[j]
            }
        }
        for (j in 0 until hidden1) {
            b1[j] -= learningRate * dz1[j]
        }

        return loss
    }

    /**
     * Fast online few-shot adaptation step on a single or few training samples.
     * Runs multiple focused SGD steps on the sample with learning rate decay.
     */
    fun adaptFewShot(features: FloatArray, targetClassIndex: Int, steps: Int = 15, initialLr: Float = 0.025f): Float {
        var currentLr = initialLr
        var finalLoss = 0f
        for (step in 0 until steps) {
            finalLoss = backward(features, targetClassIndex, currentLr)
            currentLr *= 0.93f
        }
        return finalLoss
    }

    /**
     * Returns importance of each input feature channel for a given class.
     * Used for saliency map generation.
     */
    fun getClassWeightImportance(classIndex: Int): FloatArray {
        val importance = FloatArray(inputDim)
        for (i in 0 until inputDim) {
            var score = 0f
            for (h1 in 0 until hidden1) {
                for (h2 in 0 until hidden2) {
                    score += Math.abs(w1[i * hidden1 + h1]) *
                            Math.abs(w2[h1 * hidden2 + h2]) *
                            Math.abs(w3[h2 * numClasses + classIndex])
                }
            }
            importance[i] = score
        }
        return Tensor.normalize01(importance)
    }

    /** Serialize all weights to ByteArray for sync transfer and checkpoint storage */
    fun serialize(): ByteArray {
        val totalFloats = w1.size + b1.size + w2.size + b2.size + w3.size + b3.size
        val buffer = ByteBuffer.allocate(4 + 4 + 6 * 4 + totalFloats * 4)
        buffer.order(ByteOrder.LITTLE_ENDIAN)

        // Header
        buffer.putInt(MAGIC)
        buffer.putInt(VERSION)

        // Dimensions for validation
        buffer.putInt(inputDim)
        buffer.putInt(hidden1)
        buffer.putInt(hidden2)
        buffer.putInt(numClasses)
        buffer.putInt(totalFloats)
        buffer.putInt(0) // reserved

        // Weights
        w1.forEach { buffer.putFloat(it) }
        b1.forEach { buffer.putFloat(it) }
        w2.forEach { buffer.putFloat(it) }
        b2.forEach { buffer.putFloat(it) }
        w3.forEach { buffer.putFloat(it) }
        b3.forEach { buffer.putFloat(it) }

        return buffer.array()
    }

    /** Deserialize weights from ByteArray */
    fun deserialize(data: ByteArray) {
        val buffer = ByteBuffer.wrap(data)
        buffer.order(ByteOrder.LITTLE_ENDIAN)

        val magic = buffer.getInt()
        require(magic == MAGIC) { "Invalid adapter file magic: $magic" }
        val version = buffer.getInt()
        require(version == VERSION) { "Unsupported adapter version: $version" }

        val dim0 = buffer.getInt()
        val dim1 = buffer.getInt()
        val dim2 = buffer.getInt()
        val dim3 = buffer.getInt()
        val totalFloats = buffer.getInt()
        buffer.getInt() // reserved

        require(dim0 == inputDim && dim1 == hidden1 && dim2 == hidden2 && dim3 == numClasses) {
            "Dimension mismatch: expected ($inputDim, $hidden1, $hidden2, $numClasses), got ($dim0, $dim1, $dim2, $dim3)"
        }

        for (i in w1.indices) w1[i] = buffer.getFloat()
        for (i in b1.indices) b1[i] = buffer.getFloat()
        for (i in w2.indices) w2[i] = buffer.getFloat()
        for (i in b2.indices) b2[i] = buffer.getFloat()
        for (i in w3.indices) w3[i] = buffer.getFloat()
        for (i in b3.indices) b3[i] = buffer.getFloat()

        Log.i(TAG, "Deserialized adapter: ${data.size} bytes, $totalFloats floats")
    }

    /** Deep copy */
    fun clone(): ModelAdapter {
        val copy = ModelAdapter(inputDim, hidden1, hidden2, numClasses)
        copy.w1 = w1.copyOf()
        copy.b1 = b1.copyOf()
        copy.w2 = w2.copyOf()
        copy.b2 = b2.copyOf()
        copy.w3 = w3.copyOf()
        copy.b3 = b3.copyOf()
        return copy
    }

    /** Total number of trainable parameters */
    fun paramCount(): Int = w1.size + b1.size + w2.size + b2.size + w3.size + b3.size
}
