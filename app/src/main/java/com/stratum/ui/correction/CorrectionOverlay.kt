package com.stratum.ui.correction

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.stratum.StratumApp
import com.stratum.data.db.StratumDatabase
import com.stratum.data.model.CorrectionEntity
import com.stratum.data.model.DefectClass
import com.stratum.data.model.Detection
import com.stratum.data.model.toByteArray
import com.stratum.data.model.toJson
import com.stratum.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.stratum.ml.ModelManager
import java.util.UUID

enum class TriageMode {
    RECLASSIFY,
    FALSE_POSITIVE,
    MISSED_DEFECT,
    ADJUST_BOUNDS
}

/**
 * Stitch Worker Correction UI — Strict Visual Reproduction of worker_correction_ui_minimal_swiss
 */
@Composable
fun CorrectionOverlay(
    detection: Detection,
    capturedBitmap: Bitmap?,
    initialDrawingMode: Boolean = false,
    onDismiss: () -> Unit,
    onCorrectionSaved: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val app = StratumApp.instance
    val db = remember { StratumDatabase.getInstance(app, app.deviceId) }
    val modelManager = remember { ModelManager.getInstance() }

    var triageMode by remember {
        mutableStateOf(if (initialDrawingMode) TriageMode.MISSED_DEFECT else TriageMode.RECLASSIFY)
    }
    var selectedClassLabel by remember {
        mutableStateOf(
            if (detection.className.equals("Misalignment", ignoreCase = true)) "Crack"
            else if (detection.className.equals("Crack", ignoreCase = true)) "Misalignment"
            else "Crack"
        )
    }
    var isCustomClass by remember { mutableStateOf(false) }
    var customClassText by remember { mutableStateOf("") }
    var showCustomDialog by remember { mutableStateOf(false) }

    // User drawn / adjusted bounding box
    var userBbox by remember { mutableStateOf(detection.boundingBox) }
    var drawStart by remember { mutableStateOf<Offset?>(null) }
    var drawEnd by remember { mutableStateOf<Offset?>(null) }

    var unusedCount by remember { mutableIntStateOf(0) }
    var isSaving by remember { mutableStateOf(false) }
    var showToast by remember { mutableStateOf(false) }
    var toastDetail by remember { mutableStateOf("EXPERIMENTAL ADAPTER UPDATED") }

    LaunchedEffect(Unit) {
        unusedCount = db.correctionDao().getUnusedCorrectionCount()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = StitchBlack
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 8.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    // Clean Swiss Header
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "CORRECTION",
                                color = StitchWhite,
                                fontFamily = AppTokens.FontSans,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 2.sp
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "GROUND TRUTH ANNOTATION",
                                color = StitchTextMuted,
                                fontFamily = AppTokens.FontMono,
                                fontSize = 10.sp,
                                letterSpacing = 1.sp
                            )
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(StitchWhite)
                            )
                            Spacer(Modifier.width(12.dp))
                            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Outlined.Close, contentDescription = "Close", tint = StitchWhite)
                            }
                        }
                    }

                    // Divider
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(StitchBorder)
                    )

                    Spacer(Modifier.height(14.dp))

                    // Cropped Viewport with Bounding Box and Corner Reticles
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(4f / 3f)
                            .border(BorderStroke(1.dp, StitchBorderLight))
                            .background(Color(0xFF0A0A0A))
                    ) {
                        // Background image if available
                        capturedBitmap?.let { bmp ->
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "Inspection Photo",
                                modifier = Modifier.fillMaxSize()
                            )
                        }

                        // Subtle Hairline Center Crosshairs
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .align(Alignment.Center),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(24.dp)
                                    .height(1.dp)
                                    .background(StitchWhite.copy(alpha = 0.4f))
                            )
                            Box(
                                modifier = Modifier
                                    .height(24.dp)
                                    .width(1.dp)
                                    .background(StitchWhite.copy(alpha = 0.4f))
                            )
                        }

                        // Drawing Canvas (when adjusting or missed defect)
                        Canvas(
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(triageMode) {
                                    if (triageMode != TriageMode.FALSE_POSITIVE) {
                                        detectDragGestures(
                                            onDragStart = { offset ->
                                                drawStart = offset
                                                drawEnd = offset
                                            },
                                            onDrag = { change, _ ->
                                                drawEnd = change.position
                                            },
                                            onDragEnd = {
                                                drawStart?.let { s ->
                                                    drawEnd?.let { e ->
                                                        val imgW = (capturedBitmap?.width ?: 640).toFloat()
                                                        val imgH = (capturedBitmap?.height ?: 480).toFloat()
                                                        val scaleX = size.width / imgW
                                                        val scaleY = size.height / imgH

                                                        val left = minOf(s.x, e.x) / scaleX
                                                        val top = minOf(s.y, e.y) / scaleY
                                                        val right = maxOf(s.x, e.x) / scaleX
                                                        val bottom = maxOf(s.y, e.y) / scaleY

                                                        userBbox = RectF(left, top, right, bottom)
                                                    }
                                                }
                                            }
                                        )
                                    }
                                }
                        ) {
                            val imgW = (capturedBitmap?.width ?: 640).toFloat()
                            val imgH = (capturedBitmap?.height ?: 480).toFloat()
                            val scaleX = size.width / imgW
                            val scaleY = size.height / imgH

                            val activeRect = drawStart?.let { s ->
                                drawEnd?.let { e ->
                                    RectF(minOf(s.x, e.x), minOf(s.y, e.y), maxOf(s.x, e.x), maxOf(s.y, e.y))
                                }
                            } ?: RectF(
                                userBbox.left * scaleX,
                                userBbox.top * scaleY,
                                userBbox.right * scaleX,
                                userBbox.bottom * scaleY
                            )

                            // Semi-transparent interior fill
                            drawRect(
                                color = StitchWhite.copy(alpha = 0.04f),
                                topLeft = Offset(activeRect.left, activeRect.top),
                                size = Size(activeRect.width(), activeRect.height())
                            )

                            // Bounding Box stroke
                            drawRect(
                                color = StitchWhite,
                                topLeft = Offset(activeRect.left, activeRect.top),
                                size = Size(activeRect.width(), activeRect.height()),
                                style = Stroke(width = 1.5f)
                            )

                            // Corner Reticles (2px solid corners)
                            val rLen = 14f
                            val rStroke = 3f

                            // Top-Left
                            drawLine(StitchWhite, Offset(activeRect.left - 2f, activeRect.top), Offset(activeRect.left + rLen, activeRect.top), rStroke)
                            drawLine(StitchWhite, Offset(activeRect.left, activeRect.top - 2f), Offset(activeRect.left, activeRect.top + rLen), rStroke)

                            // Top-Right
                            drawLine(StitchWhite, Offset(activeRect.right - rLen, activeRect.top), Offset(activeRect.right + 2f, activeRect.top), rStroke)
                            drawLine(StitchWhite, Offset(activeRect.right, activeRect.top - 2f), Offset(activeRect.right, activeRect.top + rLen), rStroke)

                            // Bottom-Left
                            drawLine(StitchWhite, Offset(activeRect.left - 2f, activeRect.bottom), Offset(activeRect.left + rLen, activeRect.bottom), rStroke)
                            drawLine(StitchWhite, Offset(activeRect.left, activeRect.bottom - rLen), Offset(activeRect.left, activeRect.bottom + 2f), rStroke)

                            // Bottom-Right
                            drawLine(StitchWhite, Offset(activeRect.right - rLen, activeRect.bottom), Offset(activeRect.right + 2f, activeRect.bottom), rStroke)
                            drawLine(StitchWhite, Offset(activeRect.right, activeRect.bottom - rLen), Offset(activeRect.right, activeRect.bottom + 2f), rStroke)
                        }

                        // Top Tag on Bounding Box: [WHITE BG, BLACK TEXT]
                        Surface(
                            color = StitchWhite,
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(12.dp)
                        ) {
                            Text(
                                text = when (triageMode) {
                                    TriageMode.RECLASSIFY -> "CORRECTION: RECLASSIFY AS ${selectedClassLabel.uppercase()}"
                                    TriageMode.FALSE_POSITIVE -> "STATUS: FALSE POSITIVE (NO DEFECT)"
                                    TriageMode.MISSED_DEFECT -> "MISSED: ${selectedClassLabel.uppercase()}"
                                    TriageMode.ADJUST_BOUNDS -> "STATUS: ADJUST BOUNDS"
                                },
                                color = StitchBlack,
                                fontFamily = AppTokens.FontMono,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    // 4 Segmented Triage Buttons
                    Surface(
                        color = StitchSurfaceSubtle,
                        border = BorderStroke(1.dp, StitchBorderLight),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // RECLASSIFY
                            Box(
                                modifier = Modifier
                                    .weight(1.1f)
                                    .background(if (triageMode == TriageMode.RECLASSIFY) StitchWhite else Color.Transparent)
                                    .clickable { triageMode = TriageMode.RECLASSIFY }
                                    .padding(vertical = 12.dp, horizontal = 2.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "RECLASSIFY",
                                    color = if (triageMode == TriageMode.RECLASSIFY) StitchBlack else StitchTextMuted,
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = 0.5.sp
                                )
                            }

                            // Divider
                            Box(modifier = Modifier.width(1.dp).height(36.dp).background(StitchBorderLight))

                            // FALSE POSITIVE
                            Box(
                                modifier = Modifier
                                    .weight(1.1f)
                                    .background(if (triageMode == TriageMode.FALSE_POSITIVE) StitchWhite else Color.Transparent)
                                    .clickable { triageMode = TriageMode.FALSE_POSITIVE }
                                    .padding(vertical = 12.dp, horizontal = 2.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "NO DEFECT",
                                    color = if (triageMode == TriageMode.FALSE_POSITIVE) StitchBlack else StitchTextMuted,
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 8.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = 0.5.sp
                                )
                            }

                            // Divider
                            Box(modifier = Modifier.width(1.dp).height(36.dp).background(StitchBorderLight))

                            // MISSED DEFECT
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .background(if (triageMode == TriageMode.MISSED_DEFECT) StitchWhite else Color.Transparent)
                                    .clickable { triageMode = TriageMode.MISSED_DEFECT }
                                    .padding(vertical = 12.dp, horizontal = 2.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "MISSED",
                                    color = if (triageMode == TriageMode.MISSED_DEFECT) StitchBlack else StitchTextMuted,
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = 0.5.sp
                                )
                            }

                            // Divider
                            Box(modifier = Modifier.width(1.dp).height(36.dp).background(StitchBorderLight))

                            // ADJUST BOUNDS
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .background(if (triageMode == TriageMode.ADJUST_BOUNDS) StitchWhite else Color.Transparent)
                                    .clickable { triageMode = TriageMode.ADJUST_BOUNDS }
                                    .padding(vertical = 12.dp, horizontal = 2.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "ADJUST",
                                    color = if (triageMode == TriageMode.ADJUST_BOUNDS) StitchBlack else StitchTextMuted,
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = 0.5.sp
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    // Minimalist Defect Taxonomy Multi-Row Grid
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "REAL-LIFE DEFECT TAXONOMY",
                                color = StitchTextMuted,
                                fontFamily = AppTokens.FontMono,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.5.sp
                            )
                            Text(
                                text = "+ CUSTOM DEFECT",
                                color = StitchEmerald,
                                fontFamily = AppTokens.FontMono,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp,
                                modifier = Modifier.clickable { showCustomDialog = true }
                            )
                        }

                        // Row 1: Crack & Corrosion
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            TaxonomyChip(
                                label = "Crack",
                                isSelected = !isCustomClass && selectedClassLabel == "Crack",
                                modifier = Modifier.weight(1f)
                            ) {
                                selectedClassLabel = "Crack"
                                isCustomClass = false
                                if (triageMode == TriageMode.FALSE_POSITIVE) triageMode = TriageMode.RECLASSIFY
                            }
                            TaxonomyChip(
                                label = "Corrosion",
                                isSelected = !isCustomClass && selectedClassLabel == "Corrosion",
                                modifier = Modifier.weight(1f)
                            ) {
                                selectedClassLabel = "Corrosion"
                                isCustomClass = false
                                if (triageMode == TriageMode.FALSE_POSITIVE) triageMode = TriageMode.RECLASSIFY
                            }
                        }

                        // Row 2: Misalignment & Spalling
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            TaxonomyChip(
                                label = "Misalignment",
                                isSelected = !isCustomClass && selectedClassLabel == "Misalignment",
                                modifier = Modifier.weight(1f)
                            ) {
                                selectedClassLabel = "Misalignment"
                                isCustomClass = false
                                if (triageMode == TriageMode.FALSE_POSITIVE) triageMode = TriageMode.RECLASSIFY
                            }
                            TaxonomyChip(
                                label = "Spalling",
                                isSelected = !isCustomClass && selectedClassLabel == "Spalling",
                                modifier = Modifier.weight(1f)
                            ) {
                                selectedClassLabel = "Spalling"
                                isCustomClass = false
                                if (triageMode == TriageMode.FALSE_POSITIVE) triageMode = TriageMode.RECLASSIFY
                            }
                        }

                        // Row 3: Efflorescence & Exposed Rebar
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            TaxonomyChip(
                                label = "Efflorescence",
                                isSelected = !isCustomClass && selectedClassLabel == "Efflorescence",
                                modifier = Modifier.weight(1f)
                            ) {
                                selectedClassLabel = "Efflorescence"
                                isCustomClass = false
                                if (triageMode == TriageMode.FALSE_POSITIVE) triageMode = TriageMode.RECLASSIFY
                            }
                            TaxonomyChip(
                                label = "Exposed Rebar",
                                isSelected = !isCustomClass && selectedClassLabel == "Exposed Rebar",
                                modifier = Modifier.weight(1f)
                            ) {
                                selectedClassLabel = "Exposed Rebar"
                                isCustomClass = false
                                if (triageMode == TriageMode.FALSE_POSITIVE) triageMode = TriageMode.RECLASSIFY
                            }
                        }

                        // Row 4: Void / Honeycomb & Leak / Moisture
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            TaxonomyChip(
                                label = "Void / Honeycomb",
                                isSelected = !isCustomClass && selectedClassLabel == "Void / Honeycomb",
                                modifier = Modifier.weight(1f)
                            ) {
                                selectedClassLabel = "Void / Honeycomb"
                                isCustomClass = false
                                if (triageMode == TriageMode.FALSE_POSITIVE) triageMode = TriageMode.RECLASSIFY
                            }
                            TaxonomyChip(
                                label = "Leak / Dampness",
                                isSelected = !isCustomClass && selectedClassLabel == "Leak / Dampness",
                                modifier = Modifier.weight(1f)
                            ) {
                                selectedClassLabel = "Leak / Dampness"
                                isCustomClass = false
                                if (triageMode == TriageMode.FALSE_POSITIVE) triageMode = TriageMode.RECLASSIFY
                            }
                        }

                        // Row 5: Pipe Dent & No Defect
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            TaxonomyChip(
                                label = "Pipe Dent",
                                isSelected = !isCustomClass && selectedClassLabel == "Pipe Dent",
                                modifier = Modifier.weight(1f)
                            ) {
                                selectedClassLabel = "Pipe Dent"
                                isCustomClass = false
                                if (triageMode == TriageMode.FALSE_POSITIVE) triageMode = TriageMode.RECLASSIFY
                            }
                            TaxonomyChip(
                                label = "No Defect",
                                isSelected = !isCustomClass && selectedClassLabel == "No Defect",
                                modifier = Modifier.weight(1f)
                            ) {
                                selectedClassLabel = "No Defect"
                                isCustomClass = false
                                triageMode = TriageMode.FALSE_POSITIVE
                            }
                        }

                        // If custom defect is active
                        if (isCustomClass && customClassText.isNotBlank()) {
                            Surface(
                                color = StitchWhite,
                                border = BorderStroke(1.dp, StitchWhite),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "CUSTOM: ${customClassText.uppercase()}",
                                    color = StitchBlack,
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    // Buffer Progress Readout
                    Surface(
                        color = StitchSurfaceSubtle,
                        border = BorderStroke(1.dp, StitchBorderLight),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "BUFFER PROGRESS",
                                    color = StitchTextMuted,
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.sp
                                )
                                Text(
                                    text = "$unusedCount / 20 Corrections",
                                    color = StitchWhite,
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }

                            // Minimal Progress Bar (Hairline border, white fill)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .border(BorderStroke(1.dp, StitchBorderLight))
                                    .background(Color(0xFF161616))
                            ) {
                                val progressFraction = (unusedCount / 20f).coerceIn(0f, 1f)
                                Box(
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .fillMaxWidth(progressFraction)
                                        .background(StitchWhite)
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "EXP ADAPTER v${modelManager.adapterVersion}",
                                    color = StitchTextMuted,
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 9.sp
                                )
                                Text(
                                    text = "${(20 - unusedCount).coerceAtLeast(0)} more until target batch",
                                    color = StitchTextMuted,
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 9.sp
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))

                // Single Prominent Primary CTA: COMMIT CORRECTION
                Column(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                    Button(
                        enabled = !isSaving,
                        onClick = {
                            if (isSaving) return@Button
                            isSaving = true
                            scope.launch(Dispatchers.IO) {
                                val correctionType = when (triageMode) {
                                    TriageMode.FALSE_POSITIVE -> "FP"
                                    TriageMode.MISSED_DEFECT -> "FN"
                                    TriageMode.RECLASSIFY -> "RECLASSIFY"
                                    TriageMode.ADJUST_BOUNDS -> "ADJUST"
                                }

                                val finalClass = if (triageMode == TriageMode.FALSE_POSITIVE) {
                                    "No Defect"
                                } else if (isCustomClass && customClassText.isNotBlank()) {
                                    customClassText
                                } else {
                                    selectedClassLabel
                                }

                                val (features, spatial) = if (capturedBitmap != null) {
                                    modelManager.extractFeatures(capturedBitmap)
                                } else {
                                    Pair(detection.featureVector ?: FloatArray(960), detection.spatialFeatures ?: FloatArray(7 * 7 * 960))
                                }

                                val locationTracker = com.stratum.location.LocationTracker.getInstance(app)
                                locationTracker.refreshLocation()
                                val loc = locationTracker.currentSnapshot()

                                val activeSession = db.sessionDao().getActiveSession() ?: run {
                                    val created = com.stratum.data.model.SessionEntity(
                                        workerId = app.workerId,
                                        startTime = System.currentTimeMillis(),
                                        latitude = loc.latitude,
                                        longitude = loc.longitude,
                                        locationName = loc.formattedCoords()?.let { "GPS $it" },
                                        adapterVersion = modelManager.adapterVersion
                                    )
                                    db.sessionDao().insert(created)
                                    created
                                }

                                val correction = CorrectionEntity(
                                    id = UUID.randomUUID().toString(),
                                    sessionId = activeSession.id,
                                    imageUri = "",
                                    originalBboxJson = detection.boundingBox.toJson(),
                                    correctedBboxJson = userBbox.toJson(),
                                    correctionType = correctionType,
                                    originalClass = detection.className,
                                    correctedClass = finalClass,
                                    originalConfidence = detection.confidence,
                                    workerId = app.workerId,
                                    featureVector = features.toByteArray(),
                                    spatialFeatures = spatial.toByteArray(),
                                    usedInTraining = false,
                                    latitude = loc.latitude,
                                    longitude = loc.longitude
                                )
                                db.correctionDao().insert(correction)
                                db.sessionDao().updateCounts(
                                    sessionId = activeSession.id,
                                    images = 0,
                                    detections = 0,
                                    corrections = 1
                                )

                                // Run experimental online adapter update and mark correction used inside adaptOnline
                                modelManager.adaptOnline(correction, app) { _, confidence ->
                                    android.util.Log.i("CorrectionOverlay", "Adapted experimental adapter: $finalClass (score=${(confidence * 100).toInt()}%)")
                                    scope.launch(Dispatchers.Main) {
                                        toastDetail = "Logged $finalClass · Exp Adapter v${modelManager.adapterVersion}"
                                        showToast = true
                                        delay(1200)
                                        isSaving = false
                                        onCorrectionSaved()
                                    }
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = StitchWhite,
                            contentColor = StitchBlack
                        ),
                        shape = AppTokens.ShapeButton
                    ) {
                        Text(
                            text = if (isSaving) "SAVING & ADAPTING..." else "COMMIT & ADAPT (EXP)",
                            fontFamily = AppTokens.FontMono,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.5.sp
                        )
                    }
                }
            }

            // Minimal Confirmation Toast Banner
            AnimatedVisibility(
                visible = showToast,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(20.dp),
                    contentAlignment = Alignment.BottomCenter
                ) {
                    Surface(
                        color = StitchWhite,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 60.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("✓", color = StitchBlack, fontFamily = AppTokens.FontMono, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = "CORRECTION LOGGED",
                                        color = StitchBlack,
                                        fontFamily = AppTokens.FontSans,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = toastDetail,
                                        color = StitchTextDim,
                                        fontFamily = AppTokens.FontMono,
                                        fontSize = 9.sp
                                    )
                                }
                            }
                            Surface(
                                color = StitchBlack,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = "LOGGED",
                                    color = StitchWhite,
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 8.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Custom Defect Dialog
            if (showCustomDialog) {
                AlertDialog(
                    onDismissRequest = { showCustomDialog = false },
                    containerColor = StitchPanel,
                    title = {
                        Text("Enter Custom Defect Type", color = StitchWhite, fontFamily = AppTokens.FontSans, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    },
                    text = {
                        OutlinedTextField(
                            value = customClassText,
                            onValueChange = { customClassText = it },
                            placeholder = { Text("e.g. Delamination, Honeycombing", color = StitchTextMuted, fontSize = 12.sp) },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = StitchWhite,
                                unfocusedTextColor = StitchWhite,
                                focusedBorderColor = StitchWhite,
                                unfocusedBorderColor = StitchBorderBright
                            ),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                if (customClassText.isNotBlank()) {
                                    isCustomClass = true
                                    selectedClassLabel = customClassText
                                }
                                showCustomDialog = false
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = StitchWhite, contentColor = StitchBlack),
                            shape = AppTokens.ShapeButton
                        ) {
                            Text("SAVE", fontFamily = AppTokens.FontMono, fontWeight = FontWeight.Bold)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showCustomDialog = false }) {
                            Text("CANCEL", color = StitchTextMuted, fontFamily = AppTokens.FontMono)
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun TaxonomyChip(
    label: String,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        color = if (isSelected) StitchWhite else StitchSurfaceSubtle,
        border = BorderStroke(1.dp, if (isSelected) StitchWhite else StitchBorderLight),
        modifier = modifier.clickable { onClick() }
    ) {
        Text(
            text = label,
            color = if (isSelected) StitchBlack else StitchTextMuted,
            fontFamily = AppTokens.FontMono,
            fontSize = 11.sp,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
        )
    }
}
