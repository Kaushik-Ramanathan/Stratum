package com.stratum.ui.correction

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.room.withTransaction
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.stratum.StratumApp
import com.stratum.data.db.StratumDatabase
import com.stratum.data.model.*
import com.stratum.ml.ModelManager
import com.stratum.ui.components.InspectionFrame
import com.stratum.ui.components.PhotoReview
import com.stratum.ui.theme.*
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class TriageMode(val label: String) {
    RECLASSIFY("Change class"),
    FALSE_POSITIVE("No defect"),
    MISSED_DEFECT("Missed defect"),
    ADJUST_BOUNDS("Adjust box")
}

private val defectTypes = listOf("Crack", "Corrosion", "Misalignment", "Spalling", "Efflorescence",
    "Exposed Rebar", "Void / Honeycomb", "Leak / Dampness", "Pipe Dent", "No Defect")

@Composable
fun CorrectionOverlay(
    detection: Detection,
    capturedBitmap: Bitmap,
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
    var selectedClassLabel by remember { mutableStateOf("") }
    var isCustomClass by remember { mutableStateOf(false) }
    var customClassText by remember { mutableStateOf("") }
    var showCustomDialog by remember { mutableStateOf(false) }

    var userBbox by remember { mutableStateOf(detection.boundingBox) }
    var unusedCount by remember { mutableIntStateOf(0) }
    var isSaving by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var choosing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { unusedCount = db.correctionDao().getUnusedCorrectionCount() }

    fun save() {
        if (isSaving) return
        isSaving = true
        error = null
        scope.launch(Dispatchers.IO) {
            try {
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

                val (features, spatial) = modelManager.extractFeatures(capturedBitmap)
                val locationTracker = com.stratum.location.LocationTracker.getInstance(app)
                locationTracker.refreshLocation()
                val loc = locationTracker.currentSnapshot()

                // Keep session selection and correction writes atomic with session deletion.
                val correction = db.withTransaction {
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

                    val record = CorrectionEntity(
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
                    db.correctionDao().insert(record)
                    db.sessionDao().updateCounts(
                        sessionId = activeSession.id,
                        images = 0,
                        detections = 0,
                        corrections = 1
                    )
                    record
                }
                modelManager.adaptOnline(correction, app) { _, _ ->
                    scope.launch(Dispatchers.Main) {
                        feedback = "Saved · $finalClass  ·  Adapter v${modelManager.adapterVersion}"
                        delay(1000)
                        onCorrectionSaved()
                    }
                }
            } catch (failure: Exception) {
                error = failure.message ?: "Unable to save the correction."
                isSaving = false
            }
        }
    }

    Dialog(onDismissRequest = { if (!isSaving) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().ambientSurface().navigationBarsPadding()) {
            WorkspaceHeader("Correction", if (isSaving) null else onDismiss,
                if (detection.boundingBox.isEmpty) "Manual annotation" else "Original · ${detection.className}")
            PhotoReview(246.dp) { photoHeight ->
                val canDraw = triageMode != TriageMode.FALSE_POSITIVE
                InspectionFrame(capturedBitmap, Modifier.height(photoHeight).fillMaxWidth()) {
                    if (canDraw) AnnotationBox(capturedBitmap, userBbox, !isSaving) { userBbox = it }
                }
                Column(Modifier.fillMaxWidth().padding(horizontal = Gutter, vertical = Gap),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Detail(if (canDraw) "Drag on the photo to mark a defect."
                        else "This marks the finding as a false alarm.")

                    TriageMode.entries.chunked(2).forEach { modes ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            modes.forEach { mode ->
                                Choice(mode.label, triageMode == mode, Modifier.weight(1f)) {
                                    if (!isSaving) {
                                        triageMode = mode
                                        if (mode == TriageMode.ADJUST_BOUNDS && !detection.boundingBox.isEmpty) {
                                            selectedClassLabel = detection.className.removePrefix("REQUIRES_INSPECTION (").removeSuffix(")")
                                            isCustomClass = false
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (canDraw) {
                        OutlinedButton(onClick = { choosing = true }, enabled = !isSaving,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), shape = MaterialTheme.shapes.small) {
                            Text(selectedClassLabel.ifBlank { "Select defect class" }, Modifier.weight(1f))
                            Icon(Icons.Outlined.ExpandMore, null)
                        }
                    }
                    if (unusedCount > 0) Detail("$unusedCount pending corrections")
                }
            }
            error?.let { Notice(it, Tone.Urgent) }
            feedback?.let { Notice(it, Tone.Good) }
            val needsBounds = triageMode != TriageMode.FALSE_POSITIVE && userBbox.isEmpty
            val needsClass = triageMode != TriageMode.FALSE_POSITIVE && selectedClassLabel.isBlank()
            Primary(when {
                isSaving -> "Saving correction…"
                needsBounds -> "Draw a box to continue"
                needsClass -> "Select a class to continue"
                else -> "Save & adapt"
            }, Modifier.padding(horizontal = Gutter, vertical = Gap).fillMaxWidth(), enabled = !needsBounds && !needsClass,
                busy = isSaving, onClick = ::save)
        }

        if (choosing) {
            AlertDialog(onDismissRequest = { choosing = false },
                title = { Text("Defect class", style = MaterialTheme.typography.titleLarge) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        defectTypes.forEach { name ->
                            Row(Modifier.fillMaxWidth().heightIn(min = Touch).clickable {
                                choosing = false
                                isCustomClass = false
                                if (name == "No Defect") triageMode = TriageMode.FALSE_POSITIVE
                                else selectedClassLabel = name
                            }, verticalAlignment = Alignment.CenterVertically) {
                                Text(name, Modifier.weight(1f), color = Ink)
                                if (!isCustomClass && selectedClassLabel == name) Icon(Icons.Outlined.Check, null, tint = Action)
                            }
                            HorizontalDivider(color = Line)
                        }
                    }
                },
                dismissButton = { TextButton(onClick = { choosing = false }) { Text("Cancel") } },
                confirmButton = { TextButton(onClick = { choosing = false; showCustomDialog = true }) { Text("Custom class") } })
        }
        if (showCustomDialog) {
            var draft by remember { mutableStateOf(customClassText) }
            AlertDialog(onDismissRequest = { showCustomDialog = false },
                title = { Text("Custom class", style = MaterialTheme.typography.titleLarge) },
                text = { Entry("Defect name", draft) { draft = it } },
                confirmButton = {
                    Primary("Use class", enabled = draft.isNotBlank()) {
                        selectedClassLabel = draft.trim()
                        customClassText = selectedClassLabel
                        isCustomClass = true
                        showCustomDialog = false
                    }
                },
                dismissButton = { TextButton(onClick = { showCustomDialog = false }) { Text("Cancel") } })
        }
    }
}

@Composable
private fun AnnotationBox(bitmap: Bitmap, bounds: RectF, enabled: Boolean, onChange: (RectF) -> Unit) {
    var preview by remember { mutableStateOf<RectF?>(null) }
    Canvas(Modifier.fillMaxSize().pointerInput(bitmap, enabled) {
        if (!enabled) return@pointerInput
        var start = Offset.Zero
        fun toImage(point: Offset) = Offset(
            point.x.coerceIn(0f, size.width.toFloat()) * bitmap.width / size.width,
            point.y.coerceIn(0f, size.height.toFloat()) * bitmap.height / size.height
        )
        detectDragGestures(
            onDragStart = { start = toImage(it) },
            onDragCancel = { preview = null },
            onDragEnd = {
                preview?.takeUnless { it.isEmpty }?.let(onChange)
                preview = null
            }
        ) { change, _ ->
            change.consume()
            val end = toImage(change.position)
            preview = RectF(start.x, start.y, end.x, end.y).apply { sort() }
        }
    }) {
        val rect = preview ?: bounds
        if (!rect.isEmpty) {
            val x = size.width / bitmap.width
            val y = size.height / bitmap.height
            val position = Offset(rect.left * x, rect.top * y)
            val extent = Size(rect.width() * x, rect.height() * y)
            drawRect(Viewfinder, position, extent, style = Stroke(4.dp.toPx()))
            drawRect(Focus, position, extent, style = Stroke(2.dp.toPx()))
        }
    }
}
