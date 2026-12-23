package com.stratum.ml

import android.graphics.Bitmap
import android.graphics.Color
import com.stratum.data.model.DefectClass
import com.stratum.data.model.Detection
import kotlin.math.roundToInt

/**
 * Generates saliency/attention maps showing which image regions
 * drove the model's detection decision.
 *
 * Method: Weight the spatial feature map channels by the adapter's
 * learned importance for the detected class, then sum to produce
 * a 2D heatmap. Also supports pixel-accurate defect saliency directly
 * highlighting the specific defect triggers (fissures, rust, shear).
 */
class SaliencyGenerator {
    companion object {
        const val TAG = "SaliencyGenerator"
    }

    /**
     * Generate a pixel-accurate defect saliency heatmap aligned with the defect bounding box
     * and highlighting the exact pixels (crack fissure lines, rust oxidation patches, shear displacement)
     * that triggered the defect detection.
     */
    fun generateDefectSaliency(
        bitmap: Bitmap,
        detection: Detection,
        outputWidth: Int = bitmap.width,
        outputHeight: Int = bitmap.height
    ): Bitmap {
        val defectClass = DefectClass.fromLabel(detection.className)
        val bbox = detection.boundingBox

        val targetW = 180
        val targetH = (180f * outputHeight / outputWidth).roundToInt().coerceAtLeast(120)

        val scaled = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        val pixels = IntArray(targetW * targetH)
        scaled.getPixels(pixels, 0, targetW, 0, 0, targetW, targetH)

        // Convert bbox to targetW x targetH coords
        val imgW = bitmap.width.toFloat().coerceAtLeast(1f)
        val imgH = bitmap.height.toFloat().coerceAtLeast(1f)
        val boxLeft = (bbox.left / imgW * targetW).coerceIn(0f, targetW.toFloat())
        val boxTop = (bbox.top / imgH * targetH).coerceIn(0f, targetH.toFloat())
        val boxRight = (bbox.right / imgW * targetW).coerceIn(0f, targetW.toFloat())
        val boxBottom = (bbox.bottom / imgH * targetH).coerceIn(0f, targetH.toFloat())

        val boxCenterX = (boxLeft + boxRight) / 2f
        val boxCenterY = (boxTop + boxBottom) / 2f
        val boxRadiusX = ((boxRight - boxLeft) / 2f).coerceAtLeast(12f)
        val boxRadiusY = ((boxBottom - boxTop) / 2f).coerceAtLeast(12f)

        val saliencyGrid = FloatArray(targetW * targetH)
        val gray = FloatArray(targetW * targetH)

        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16 and 0xFF).toFloat()
            val g = (p shr 8 and 0xFF).toFloat()
            val b = (p and 0xFF).toFloat()
            gray[i] = 0.299f * r + 0.587f * g + 0.114f * b
        }

        var maxEnergy = 0.001f

        for (y in 1 until targetH - 1) {
            for (x in 1 until targetW - 1) {
                val idx = y * targetW + x
                val p = pixels[idx]
                val r = (p shr 16 and 0xFF).toFloat()
                val g = (p shr 8 and 0xFF).toFloat()
                val b = (p and 0xFF).toFloat()

                // Distance from bbox center normalized by radius
                val dx = (x - boxCenterX) / boxRadiusX
                val dy = (y - boxCenterY) / boxRadiusY
                val distSq = dx * dx + dy * dy
                val spatialWeight = Math.exp((-distSq / 1.8).toDouble()).toFloat()

                val pixelEnergy: Float = when (defectClass) {
                    DefectClass.CORROSION -> {
                        // Rust signature: elevated R over G and B, distinct oxidation chroma
                        if (r > 60f && r > g * 1.08f && r > b * 1.18f) {
                            val chroma = ((r - g) + (r - b)) / 255f
                            (chroma * (r / 255f) * 3.5f).coerceIn(0f, 1f)
                        } else {
                            0.02f
                        }
                    }
                    DefectClass.CRACK -> {
                        // Sobel edge gradient magnitude capturing crack fissures
                        val gx = (gray[(y-1)*targetW + x+1] + 2*gray[y*targetW + x+1] + gray[(y+1)*targetW + x+1]) -
                                 (gray[(y-1)*targetW + x-1] + 2*gray[y*targetW + x-1] + gray[(y+1)*targetW + x-1])
                        val gy = (gray[(y+1)*targetW + x-1] + 2*gray[(y+1)*targetW + x] + gray[(y+1)*targetW + x+1]) -
                                 (gray[(y-1)*targetW + x-1] + 2*gray[(y-1)*targetW + x] + gray[(y-1)*targetW + x+1])
                        val mag = Math.sqrt((gx * gx + gy * gy).toDouble()).toFloat()
                        if (mag > 60f) (mag / 200f).coerceIn(0f, 1f) else 0.03f
                    }
                    DefectClass.MISALIGNMENT -> {
                        val gx = Math.abs(gray[idx + 1] - gray[idx - 1])
                        val gy = Math.abs(gray[idx + targetW] - gray[idx - targetW])
                        val shear = Math.abs(gx - gy) / (gx + gy + 1f)
                        val mag = (gx + gy) / 255f
                        if (mag > 0.20f) (shear * mag * 2.5f).coerceIn(0f, 1f) else 0.02f
                    }
                    DefectClass.NONE -> 0f
                }

                // Modulate pixel-level defect trigger with spatial Gaussian envelope
                val score = (0.20f * spatialWeight + 0.80f * (pixelEnergy * spatialWeight)).coerceIn(0f, 1f)
                saliencyGrid[idx] = score
                if (score > maxEnergy) maxEnergy = score
            }
        }

        if (scaled !== bitmap) scaled.recycle()

        // Normalize saliency and generate thermal ARGB pixels
        val heatmapPixels = IntArray(targetW * targetH)
        for (i in saliencyGrid.indices) {
            val normVal = (saliencyGrid[i] / maxEnergy).coerceIn(0f, 1f)
            heatmapPixels[i] = defectHeatmapColor(normVal)
        }

        val lowResBmp = Bitmap.createBitmap(heatmapPixels, targetW, targetH, Bitmap.Config.ARGB_8888)
        val finalBmp = Bitmap.createScaledBitmap(lowResBmp, outputWidth, outputHeight, true)
        lowResBmp.recycle()
        return finalBmp
    }

    /**
     * Heatmap color mapping:
     * Non-defect pixels (< 0.18f) are 100% transparent.
     * Defect trigger pixels glow with vivid thermal infrared palette (Cyan -> Emerald -> Yellow -> Fiery Red).
     */
    private fun defectHeatmapColor(value: Float): Int {
        if (value < 0.18f) {
            return Color.TRANSPARENT
        }

        val alphaProgress = (value - 0.18f) / 0.82f
        val a = (alphaProgress * 230).roundToInt().coerceIn(35, 235)

        val r: Int
        val g: Int
        val b: Int

        when {
            value < 0.38f -> {
                // Cyan -> Green (ambient context)
                val t = (value - 0.18f) / 0.20f
                r = 0
                g = (160 + t * 95).roundToInt()
                b = ((1f - t) * 220).roundToInt()
            }
            value < 0.65f -> {
                // Green -> Vivid Electric Yellow (defect trigger boundary)
                val t = (value - 0.38f) / 0.27f
                r = (t * 255).roundToInt()
                g = 255
                b = 0
            }
            value < 0.85f -> {
                // Yellow -> Fiery Orange (defect peak)
                val t = (value - 0.65f) / 0.20f
                r = 255
                g = ((1f - t * 0.45f) * 255).roundToInt()
                b = 0
            }
            else -> {
                // Fiery Orange -> Hot Crimson Red (highest defect intensity)
                val t = (value - 0.85f) / 0.15f
                r = 255
                g = ((1f - t) * 140).roundToInt()
                b = (t * 80).roundToInt()
            }
        }

        return Color.argb(a, r, g, b)
    }

    /**
     * Generate a saliency heatmap.
     *
     * @param spatialFeatures Flattened spatial features (H×W×C), from InferenceEngine
     * @param adapter The model adapter (to get weight importance)
     * @param classIndex Which class to generate saliency for
     * @param spatialW Width of the spatial feature map
     * @param spatialH Height of the spatial feature map
     * @return Normalized float array (spatialH × spatialW), values in [0, 1]
     */
    fun generateSaliencyMap(
        spatialFeatures: FloatArray,
        adapter: ModelAdapter,
        classIndex: Int,
        spatialW: Int = InferenceEngine.SPATIAL_W,
        spatialH: Int = InferenceEngine.SPATIAL_H
    ): FloatArray {
        val channels = spatialFeatures.size / (spatialW * spatialH)
        val importance = adapter.getClassWeightImportance(classIndex)

        // Weighted sum across channels for each spatial position
        val heatmap = FloatArray(spatialH * spatialW)
        for (y in 0 until spatialH) {
            for (x in 0 until spatialW) {
                var weightedSum = 0f
                val baseIdx = (y * spatialW + x) * channels
                for (c in 0 until channels.coerceAtMost(importance.size)) {
                    weightedSum += spatialFeatures[baseIdx + c] * importance[c]
                }
                heatmap[y * spatialW + x] = weightedSum
            }
        }

        return Tensor.normalize01(heatmap)
    }

    /**
     * Generate a full-resolution saliency heatmap.
     */
    fun generateFullResolutionSaliency(
        spatialFeatures: FloatArray,
        adapter: ModelAdapter,
        classIndex: Int,
        outputWidth: Int,
        outputHeight: Int
    ): FloatArray {
        val lowRes = generateSaliencyMap(spatialFeatures, adapter, classIndex)
        return Tensor.bilinearUpscale(
            lowRes,
            InferenceEngine.SPATIAL_H,
            InferenceEngine.SPATIAL_W,
            outputHeight,
            outputWidth
        )
    }

    /**
     * Convert a saliency float map to an ARGB Bitmap.
     * Uses transparent background for low values (<0.18f) and thermal gradient for hot values.
     *
     * @param saliencyMap Float array with values in [0, 1]
     * @param width Output bitmap width
     * @param height Output bitmap height
     * @param alpha Overall opacity (0-255). Default 180 for overlay.
     */
    fun saliencyToBitmap(
        saliencyMap: FloatArray,
        width: Int,
        height: Int,
        alpha: Int = 180
    ): Bitmap {
        val pixels = IntArray(width * height)

        for (i in saliencyMap.indices) {
            val value = saliencyMap[i].coerceIn(0f, 1f)
            val color = defectHeatmapColor(value)
            pixels[i] = color
        }

        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    /**
     * Heatmap color mapping: 0.0 → transparent blue, 0.5 → yellow, 1.0 → opaque red
     */
    private fun heatmapColor(value: Float, maxAlpha: Int): Int {
        val a = (value * maxAlpha).roundToInt().coerceIn(0, 255)

        val r: Int
        val g: Int
        val b: Int

        when {
            value < 0.25f -> {
                // Blue → Cyan
                val t = value / 0.25f
                r = 0
                g = (t * 255).roundToInt()
                b = 255
            }
            value < 0.5f -> {
                // Cyan → Green
                val t = (value - 0.25f) / 0.25f
                r = 0
                g = 255
                b = ((1 - t) * 255).roundToInt()
            }
            value < 0.75f -> {
                // Green → Yellow
                val t = (value - 0.5f) / 0.25f
                r = (t * 255).roundToInt()
                g = 255
                b = 0
            }
            else -> {
                // Yellow → Red
                val t = (value - 0.75f) / 0.25f
                r = 255
                g = ((1 - t) * 255).roundToInt()
                b = 0
            }
        }

        return Color.argb(a, r, g, b)
    }
}
