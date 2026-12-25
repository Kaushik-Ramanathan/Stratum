package com.stratum.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import com.stratum.navigation.Routes
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.stratum.data.model.Detection
import com.stratum.ui.theme.*

/** Use the free height for the photo, keeping controls reachable on short screens. */
@Composable
fun ColumnScope.PhotoReview(controlsHeight: Dp, content: @Composable ColumnScope.(Dp) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
        val photoHeight = (maxHeight - controlsHeight).coerceIn(180.dp, 580.dp)
        val scroll = rememberScrollState()
        OnTabReselected(Routes.CAMERA) { scroll.animateScrollTo(0) }
        Column(Modifier.fillMaxWidth().smoothScroll(scroll)) {
            content(photoHeight)
        }
    }
}

/** Give the photo, heatmap and touch layer exactly the same bounds. */
@Composable
fun InspectionFrame(bitmap: Bitmap, modifier: Modifier, overlay: @Composable BoxScope.() -> Unit = {}) {
    Box(modifier.padding(horizontal = Gutter).clip(CardShape).background(Viewfinder).border(1.dp, Line, CardShape), contentAlignment = Alignment.Center) {
        Box(Modifier.aspectRatio(bitmap.width.toFloat() / bitmap.height)) {
            Image(bitmap.asImageBitmap(), "Inspection photo", Modifier.fillMaxSize())
            overlay()
        }
    }
}

@Composable
fun BoundingBoxOverlay(detections: List<Detection>, imageWidth: Int, imageHeight: Int) {
    Canvas(Modifier.fillMaxSize()) {
        val scaleX = size.width / imageWidth
        val scaleY = size.height / imageHeight
        for (finding in detections) {
            val region = finding.boundingBox
            val origin = Offset(region.left * scaleX, region.top * scaleY)
            val bounds = Size(region.width() * scaleX, region.height() * scaleY)
            drawRect(Viewfinder, origin, bounds, style = Stroke(4.dp.toPx()))
            drawRect(Focus, origin, bounds, style = Stroke(2.dp.toPx()))
        }
    }
}
