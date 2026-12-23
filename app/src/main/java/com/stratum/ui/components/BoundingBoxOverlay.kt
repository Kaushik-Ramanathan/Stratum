package com.stratum.ui.components

import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import com.stratum.data.model.Detection
import com.stratum.ui.theme.CorrectionFNColor
import com.stratum.ui.theme.CorrectionFPColor
import com.stratum.ui.theme.StitchWhite
import com.stratum.ui.theme.StitchBlack

/**
 * Stitch Minimalist Swiss Bounding Box Overlay:
 * - Razor-thin 1.5px border
 * - Corner hairline crossbars (L-brackets)
 * - Monospace tag anchored to top-left with black background and crisp white border
 */
@Composable
fun BoundingBoxOverlay(
    detections: List<Detection>,
    imageWidth: Int,
    imageHeight: Int,
    modifier: Modifier = Modifier,
    onDetectionTapped: ((Detection) -> Unit)? = null
) {
    Canvas(modifier = modifier.fillMaxSize()) {
        val scaleX = size.width / imageWidth.toFloat()
        val scaleY = size.height / imageHeight.toFloat()

        for (detection in detections) {
            val bbox = detection.boundingBox
            val left = bbox.left * scaleX
            val top = bbox.top * scaleY
            val right = bbox.right * scaleX
            val bottom = bbox.bottom * scaleY
            val boxWidth = right - left
            val boxHeight = bottom - top

            val boxColor = StitchWhite

            // Subtle interior wash (Stitch 4% alpha)
            drawRect(
                color = boxColor.copy(alpha = 0.05f),
                topLeft = Offset(left, top),
                size = Size(boxWidth, boxHeight)
            )

            // Razor-thin bounding box perimeter
            drawRect(
                color = boxColor.copy(alpha = 0.9f),
                topLeft = Offset(left, top),
                size = Size(boxWidth, boxHeight),
                style = Stroke(width = 1.5f)
            )

            // 4 Corner Crossbars / L-brackets (Stitch precision aesthetic)
            val cornerLen = 14f
            val cornerStroke = 2.5f

            // Top-Left
            drawLine(boxColor, Offset(left - 2f, top), Offset(left + cornerLen, top), cornerStroke)
            drawLine(boxColor, Offset(left, top - 2f), Offset(left, top + cornerLen), cornerStroke)

            // Top-Right
            drawLine(boxColor, Offset(right - cornerLen, top), Offset(right + 2f, top), cornerStroke)
            drawLine(boxColor, Offset(right, top - 2f), Offset(right, top + cornerLen), cornerStroke)

            // Bottom-Left
            drawLine(boxColor, Offset(left - 2f, bottom), Offset(left + cornerLen, bottom), cornerStroke)
            drawLine(boxColor, Offset(left, bottom - cornerLen), Offset(left, bottom + 2f), cornerStroke)

            // Bottom-Right
            drawLine(boxColor, Offset(right - cornerLen, bottom), Offset(right + 2f, bottom), cornerStroke)
            drawLine(boxColor, Offset(right, bottom - cornerLen), Offset(right, bottom + 2f), cornerStroke)

            // Tag: [■] CLASS // CONF%
            val labelText = "${detection.className.uppercase()} // ${(detection.confidence * 100).toInt()}% CONF"
            val textPaint = android.graphics.Paint().apply {
                textSize = 28f
                color = android.graphics.Color.WHITE
                isAntiAlias = true
                typeface = android.graphics.Typeface.MONOSPACE
                letterSpacing = 0.08f
            }
            val textWidth = textPaint.measureText(labelText)
            val tagHeight = 36f
            val tagTop = (top - tagHeight).coerceAtLeast(4f)

            // Tag background (solid black with 1px white border)
            drawRect(
                color = StitchBlack,
                topLeft = Offset(left, tagTop),
                size = Size(textWidth + 34f, tagHeight)
            )
            drawRect(
                color = StitchWhite,
                topLeft = Offset(left, tagTop),
                size = Size(textWidth + 34f, tagHeight),
                style = Stroke(width = 1.5f)
            )

            // Bullet icon square (6x6 white)
            drawRect(
                color = StitchWhite,
                topLeft = Offset(left + 8f, tagTop + 13f),
                size = Size(10f, 10f)
            )

            // Tag text
            drawContext.canvas.nativeCanvas.drawText(
                labelText,
                left + 24f,
                tagTop + 26f,
                textPaint
            )
        }
    }
}

/**
 * Overlay for showing correction indicators on bounding boxes.
 */
@Composable
fun CorrectionIndicatorOverlay(
    correctedDetectionIds: Set<String>,
    correctionTypes: Map<String, String>, // id -> "FP" or "FN"
    detections: List<Detection>,
    imageWidth: Int,
    imageHeight: Int,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.fillMaxSize()) {
        val scaleX = size.width / imageWidth.toFloat()
        val scaleY = size.height / imageHeight.toFloat()

        for (detection in detections) {
            if (detection.id !in correctedDetectionIds) continue

            val bbox = detection.boundingBox
            val left = bbox.left * scaleX
            val top = bbox.top * scaleY
            val right = bbox.right * scaleX
            val bottom = bbox.bottom * scaleY

            val color = if (correctionTypes[detection.id] == "FP") CorrectionFPColor else CorrectionFNColor

            // Strike-through for FP
            if (correctionTypes[detection.id] == "FP") {
                drawLine(
                    color = color,
                    start = Offset(left, top),
                    end = Offset(right, bottom),
                    strokeWidth = 3f
                )
                drawLine(
                    color = color,
                    start = Offset(right, top),
                    end = Offset(left, bottom),
                    strokeWidth = 3f
                )
            }

            // Technical border for corrected items
            drawRect(
                color = color,
                topLeft = Offset(left, top),
                size = Size(right - left, bottom - top),
                style = Stroke(width = 2.5f)
            )
        }
    }
}
