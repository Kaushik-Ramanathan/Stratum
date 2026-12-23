package com.stratum.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale

/**
 * Composable that overlays a saliency heatmap bitmap on the camera preview.
 * Ensures the heatmap scales precisely to fill the entire preview bounds,
 * aligning with the camera frame and bounding box coordinates.
 */
@Composable
fun SaliencyOverlay(
    saliencyBitmap: Bitmap?,
    modifier: Modifier = Modifier,
    alpha: Float = 0.65f
) {
    if (saliencyBitmap == null) return

    Image(
        bitmap = saliencyBitmap.asImageBitmap(),
        contentDescription = "Saliency Heatmap Overlay",
        contentScale = ContentScale.FillBounds,
        alpha = alpha,
        modifier = modifier.fillMaxSize()
    )
}
