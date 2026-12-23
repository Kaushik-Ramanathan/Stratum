package com.stratum.ml

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Pure-Kotlin tensor/matrix operations for the model adapter.
 * No TFLite, no external ML library — just math.
 */
object Tensor {

    /**
     * Matrix multiply: A(m×k) × B(k×n) → C(m×n)
     * A and B are stored as flat row-major arrays.
     */
    fun matMul(a: FloatArray, b: FloatArray, m: Int, k: Int, n: Int): FloatArray {
        val c = FloatArray(m * n)
        for (i in 0 until m) {
            for (j in 0 until n) {
                var sum = 0f
                for (p in 0 until k) {
                    sum += a[i * k + p] * b[p * n + j]
                }
                c[i * n + j] = sum
            }
        }
        return c
    }

    /** Add bias vector to each row of a batch. x: (batch×n), bias: (n) */
    fun addBias(x: FloatArray, bias: FloatArray, batch: Int, n: Int): FloatArray {
        val result = x.copyOf()
        for (i in 0 until batch) {
            for (j in 0 until n) {
                result[i * n + j] += bias[j]
            }
        }
        return result
    }

    /** Add bias to a single vector */
    fun addBias(x: FloatArray, bias: FloatArray): FloatArray {
        return FloatArray(x.size) { x[it] + bias[it] }
    }

    /** ReLU activation (element-wise) */
    fun relu(x: FloatArray): FloatArray {
        return FloatArray(x.size) { max(0f, x[it]) }
    }

    /** ReLU derivative: 1 if x > 0, else 0 */
    fun reluDerivative(x: FloatArray): FloatArray {
        return FloatArray(x.size) { if (x[it] > 0f) 1f else 0f }
    }

    /** Softmax activation */
    fun softmax(x: FloatArray): FloatArray {
        val maxVal = x.max()
        val exps = FloatArray(x.size) { exp((x[it] - maxVal).toDouble()).toFloat() }
        val sum = exps.sum()
        return FloatArray(x.size) { exps[it] / sum }
    }

    /** Cross-entropy loss for a single sample */
    fun crossEntropyLoss(predictions: FloatArray, targetIndex: Int): Float {
        val clipped = max(predictions[targetIndex], 1e-7f)
        return -ln(clipped.toDouble()).toFloat()
    }

    /** Element-wise multiply */
    fun elementMul(a: FloatArray, b: FloatArray): FloatArray {
        return FloatArray(a.size) { a[it] * b[it] }
    }

    /** Outer product: a(m) ⊗ b(n) → C(m×n), stored row-major */
    fun outerProduct(a: FloatArray, b: FloatArray): FloatArray {
        val result = FloatArray(a.size * b.size)
        for (i in a.indices) {
            for (j in b.indices) {
                result[i * b.size + j] = a[i] * b[j]
            }
        }
        return result
    }

    /** Transpose matrix: A(m×n) → A^T(n×m) */
    fun transpose(a: FloatArray, m: Int, n: Int): FloatArray {
        val result = FloatArray(m * n)
        for (i in 0 until m) {
            for (j in 0 until n) {
                result[j * m + i] = a[i * n + j]
            }
        }
        return result
    }

    /** Matrix-vector multiply: A(m×n) × v(n) → result(m) */
    fun matVecMul(a: FloatArray, v: FloatArray, m: Int, n: Int): FloatArray {
        val result = FloatArray(m)
        for (i in 0 until m) {
            var sum = 0f
            for (j in 0 until n) {
                sum += a[i * n + j] * v[j]
            }
            result[i] = sum
        }
        return result
    }

    /** He initialization for a weight matrix */
    fun heInit(fanIn: Int, fanOut: Int, rng: Random = Random): FloatArray {
        val std = sqrt(2.0 / fanIn).toFloat()
        return FloatArray(fanIn * fanOut) { (rng.nextGaussian() * std).toFloat() }
    }

    /** Zero-initialized array */
    fun zeros(size: Int): FloatArray = FloatArray(size)

    /** Global average pooling on spatial features: (H×W×C) → (C) */
    fun globalAvgPool(spatial: FloatArray, h: Int, w: Int, c: Int): FloatArray {
        val result = FloatArray(c)
        val hw = h * w
        for (ch in 0 until c) {
            var sum = 0f
            for (pos in 0 until hw) {
                sum += spatial[pos * c + ch]
            }
            result[ch] = sum / hw
        }
        return result
    }

    /** Bilinear upscale a 2D map (h×w) to (outH×outW) */
    fun bilinearUpscale(map: FloatArray, h: Int, w: Int, outH: Int, outW: Int): FloatArray {
        val result = FloatArray(outH * outW)
        for (y in 0 until outH) {
            for (x in 0 until outW) {
                val srcY = y.toFloat() * (h - 1) / (outH - 1).coerceAtLeast(1)
                val srcX = x.toFloat() * (w - 1) / (outW - 1).coerceAtLeast(1)

                val y0 = srcY.toInt().coerceIn(0, h - 1)
                val y1 = (y0 + 1).coerceIn(0, h - 1)
                val x0 = srcX.toInt().coerceIn(0, w - 1)
                val x1 = (x0 + 1).coerceIn(0, w - 1)

                val fy = srcY - y0
                val fx = srcX - x0

                val v00 = map[y0 * w + x0]
                val v01 = map[y0 * w + x1]
                val v10 = map[y1 * w + x0]
                val v11 = map[y1 * w + x1]

                result[y * outW + x] = (1 - fy) * (1 - fx) * v00 +
                        (1 - fy) * fx * v01 +
                        fy * (1 - fx) * v10 +
                        fy * fx * v11
            }
        }
        return result
    }

    /** Normalize array to [0, 1] range */
    fun normalize01(x: FloatArray): FloatArray {
        val min = x.min()
        val max = x.max()
        val range = (max - min).coerceAtLeast(1e-7f)
        return FloatArray(x.size) { (x[it] - min) / range }
    }

    private fun Random.nextGaussian(): Double {
        // Box-Muller transform
        val u1 = nextDouble()
        val u2 = nextDouble()
        return sqrt(-2.0 * ln(u1.coerceAtLeast(1e-10))) * kotlin.math.cos(2.0 * Math.PI * u2)
    }
}
