package com.stratum.ui.camera

import android.content.Context
import android.content.ActivityNotFoundException
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.graphics.RectF
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.accompanist.permissions.*
import com.stratum.chat.ChatManager
import com.stratum.data.model.Detection
import com.stratum.ml.InspectionResult
import com.stratum.ui.components.*
import com.stratum.ui.correction.CorrectionOverlay
import com.stratum.ui.theme.*

@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun CameraScreen(onBack: () -> Unit, cameraViewModel: CameraViewModel = viewModel()) {
    val context = LocalContext.current
    val uiState by cameraViewModel.uiState.collectAsState()
    val syncManager = remember { com.stratum.sync.SyncManager.getInstance(context) }
    val locationTracker = remember { com.stratum.location.LocationTracker.getInstance(context) }
    val connectivityState by syncManager.connectivityState.collectAsState()
    val pendingQueueCount by syncManager.pendingQueueCount.collectAsState()
    val locationSnapshot by locationTracker.locationState.collectAsState()

    // Read real device battery level (null if unavailable — never hardcoded)
    val batteryPercent by produceState<Int?>(initialValue = null, key1 = context) {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? android.os.BatteryManager
        while (true) {
            val pct = bm?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
            value = pct?.takeIf { it in 0..100 }
            kotlinx.coroutines.delay(30_000L)
        }
    }

    val cameraPermission = rememberPermissionState(android.Manifest.permission.CAMERA)

    var showCorrectionOverlay by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!cameraPermission.status.isGranted) {
            cameraPermission.launchPermissionRequest()
        }
    }
    val bitmap = uiState.capturedBitmap
    val finding = uiState.selectedDetection ?: uiState.detections.firstOrNull()
    var manual by remember { mutableStateOf(false) }
    var capturing by remember { mutableStateOf(false) }
    var submittedId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(uiState.isProcessing, bitmap) {
        if (manual && bitmap != null && !uiState.isProcessing && !uiState.processingError) {
            showCorrectionOverlay = true
        }
    }

    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            capturing = true
            try {
                val image = withContext(Dispatchers.IO) { loadInspectionImage(context, uri) }
                manual = false
                cameraViewModel.processFrame(image)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(context, "Couldn’t open that image. Try another photo.", Toast.LENGTH_LONG).show()
            } finally {
                capturing = false
            }
        }
    }
    val openGallery: () -> Unit = {
        try {
            picker.launch("image/*")
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "No image picker is available.", Toast.LENGTH_LONG).show()
        }
    }

    var info by remember { mutableStateOf(false) }
    if (info) AlertDialog(onDismissRequest = { info = false },
        title = { Text("Inspection details") },
        text = {
            Column(Modifier.smoothScroll(), verticalArrangement = Arrangement.spacedBy(Gap)) {
                Detail("Fill the frame with one weld or surface. Check the result before acting.")
                GatewayStatus(connectivityState)
                Detail("$pendingQueueCount queued")
                batteryPercent?.let { Detail("Battery $it%") }
                Detail(if (uiState.isDemoMode) "Demo mode" else "On-device inference")
                Detail(locationSnapshot.formattedLabel("GPS unavailable"))
                if (bitmap != null && !uiState.isProcessing && !uiState.processingError)
                    Detail("Analysis time · ${uiState.inferenceTimeMs} ms")
                finding?.let {
                    Detail("Default asset profile · ${it.machineId}")
                    if (it.severityRationale.isNotBlank()) Text(it.severityRationale.removePrefix("REQUIRES_INSPECTION: "),
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
        }, confirmButton = { TextButton(onClick = { info = false }) { Text("Done") } })

    val subtitle = when {
        uiState.isDemoMode -> "Demo mode"
        uiState.currentSession != null -> "Session " + uiState.currentSession!!.id.take(8)
        else -> "Quick Scan"
    }
    Column(Modifier.fillMaxSize()) {
        if (bitmap != null || !cameraPermission.status.isGranted) {
            InspectionHeader(if (bitmap == null) "Inspect" else "Inspection result", subtitle, onBack, { info = true })
        }
        when {
            bitmap == null && !cameraPermission.status.isGranted -> {
                Column(Modifier.smoothScroll()) {
                    EmptyState("Camera access required", "Allow Stratum to photograph the equipment surface.")
                    Primary("Allow camera", Modifier.padding(horizontal = Gutter).fillMaxWidth()) {
                        cameraPermission.launchPermissionRequest()
                    }
                    TextButton(onClick = {
                        val uri = android.net.Uri.parse("package:${context.packageName}")
                        context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
                    }, modifier = Modifier.padding(horizontal = Gap)) { Text("Open app settings") }
                    Secondary("Gallery", Modifier.padding(horizontal = Gutter).fillMaxWidth(),
                        Icons.Outlined.PhotoLibrary, enabled = !capturing, onClick = openGallery)
                }
            }
            bitmap == null -> LiveCamera(capturing, subtitle, onBack, { info = true }, openGallery) { capture, draw ->
                capturing = true
                manual = draw
                captureImage(context, capture, cameraViewModel) { success ->
                    capturing = false
                    if (!success) manual = false
                }
            }
            uiState.isProcessing -> {
                InspectionFrame(bitmap, Modifier.fillMaxWidth().weight(1f))
                Loading("Analyzing…")
            }
            uiState.processingError -> {
                Notice("Analysis failed. Retake the image or try again.", Tone.Urgent)
                InspectionFrame(bitmap, Modifier.fillMaxWidth().weight(1f))
                Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(Gap)) {
                    Secondary("Retake", Modifier.weight(1f)) { cameraViewModel.clearDetections() }
                    Primary("Retry", Modifier.weight(1f)) { cameraViewModel.processFrame(bitmap) }
                }
            }
            else -> {
                PhotoReview(if (finding?.requiresInspection == true) 192.dp else 162.dp) { photoHeight ->
                    Box(Modifier.fillMaxWidth().height(photoHeight)) {
                        InspectionFrame(bitmap, Modifier.fillMaxSize()) {
                            androidx.compose.animation.AnimatedVisibility(
                                visible = uiState.saliencyEnabled, modifier = Modifier.matchParentSize(),
                                enter = fadeIn(tween(Motion.Quick)), exit = fadeOut(tween(Motion.Quick))
                            ) { SaliencyOverlay(uiState.saliencyBitmap) }
                            BoundingBoxOverlay(uiState.detections, bitmap.width, bitmap.height)
                        }
                        if (finding != null) {
                            Row(Modifier.align(Alignment.BottomCenter).padding(horizontal = 30.dp, vertical = 12.dp)
                                .background(Workspace.copy(alpha = .84f), CircleShape)
                                .border(1.dp, Steel.copy(alpha = .35f), CircleShape)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Box(Modifier.size(7.dp).background(if (finding.requiresInspection) Caution else Action, CircleShape))
                                Text(finding.canonicalCategory.ifBlank { finding.className },
                                    Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelSmall)
                                Text("·  %.1f%%".format(finding.confidence * 100), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { cameraViewModel.clearDetections() }) {
                            Icon(Icons.Outlined.Refresh, null)
                            Text(" Retake")
                        }
                        Spacer(Modifier.weight(1f))
                        if (uiState.saliencyBitmap != null) {
                            Row(Modifier.heightIn(min = Touch).clickable { cameraViewModel.toggleSaliency() },
                                verticalAlignment = Alignment.CenterVertically) {
                                Text("Heatmap", style = MaterialTheme.typography.labelLarge)
                                Switch(uiState.saliencyEnabled, null, Modifier.padding(start = 8.dp))
                            }
                        }
                    }
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().inspectionPanel().padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (uiState.result === InspectionResult.OutsideDomain) {
                            Text("Random object detected", style = MaterialTheme.typography.headlineSmall)
                            Detail("No assessment. Retake a close-up of the inspection surface.")
                        } else if (uiState.result === InspectionResult.Inconclusive) {
                            Text("Check manually", color = Caution, style = MaterialTheme.typography.headlineSmall)
                            Detail("Uncertain result. Retake a close-up of one area or mark a defect.")
                        } else if (finding == null) {
                            Text("No defect flagged", style = MaterialTheme.typography.headlineSmall)
                            Text("Check the image and mark any missed defect.", color = Steel)
                        } else {
                            FindingSummary(finding)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = Gap),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Secondary(when {
                        uiState.result === InspectionResult.OutsideDomain -> "Mark manually"
                        uiState.result === InspectionResult.Inconclusive -> "Mark defect"
                        finding == null -> "Mark missed defect"
                        else -> "Correct"
                    },
                        Modifier.weight(1f).heightIn(min = 52.dp), Icons.Outlined.Edit) {
                        manual = finding == null
                        showCorrectionOverlay = true
                    }
                    if (finding != null) {
                        val sent = submittedId == finding.id
                        Primary(if (sent) "Submitted" else "Verify & send", Modifier.weight(1.35f), enabled = !sent) {
                            ChatManager.getInstance(context).sendDefectReport(
                                machineId = finding.machineId,
                                defectClass = finding.canonicalCategory.ifBlank { finding.className },
                                confidence = finding.confidence,
                                severity = finding.severityLevel,
                                notes = finding.severityRationale.ifBlank { "Verified by field inspector via on-device AI." },
                                locationTag = locationSnapshot.formattedLabel("GPS unavailable")
                            )
                            submittedId = finding.id
                        }
                    }
                }
            }
        }
    }
    if (showCorrectionOverlay && bitmap != null && !uiState.isProcessing) {
        val target = remember(finding, bitmap) {
            finding ?: Detection(boundingBox = RectF(), className = "No Defect", classIndex = 3, confidence = 0f)
        }
        CorrectionOverlay(target, bitmap, manual || finding == null, onDismiss = {
            manual = false
            showCorrectionOverlay = false
        }, onCorrectionSaved = {
            manual = false
            showCorrectionOverlay = false
            cameraViewModel.processFrame(bitmap)
        })
    }
}

@Composable
private fun FindingSummary(finding: Detection) {
    val severity = finding.severityLevel
    val tone = when (severity) {
        "CRITICAL" -> Tone.Urgent
        "HIGH", "REQUIRES_INSPECTION" -> Tone.Warning
        "MEDIUM" -> Tone.Warning
        else -> Tone.Plain
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(finding.canonicalCategory.ifBlank { finding.className }.replace('_', ' ').lowercase()
            .replaceFirstChar { it.uppercase() }, Modifier.weight(1f).padding(end = 6.dp),
            style = MaterialTheme.typography.titleLarge)
        Status(if (finding.requiresInspection) "Review" else
            "${severity.lowercase().replaceFirstChar { it.uppercase() }} severity", tone)
    }
    Detail("Risk %d/100".format((finding.riskScore * 100).toInt()))
    if (finding.requiresInspection) Text("Manual review required", color = Caution)
}

@Composable
private fun InspectionHeader(
    title: String, subtitle: String, back: () -> Unit, info: () -> Unit,
    extra: @Composable RowScope.() -> Unit = {}
) {
    Box(Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 88.dp).padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center) {
        Box(Modifier.align(Alignment.CenterStart)) {
            ToolIcon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", back, MutedInk)
        }
        Column(Modifier.padding(horizontal = 84.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, style = MaterialTheme.typography.titleLarge,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Detail(subtitle)
        }
        Row(Modifier.align(Alignment.CenterEnd)) {
            extra()
            ToolIcon(Icons.Outlined.Info, "Inspection details", info, MutedInk)
        }
    }
}

@Composable
private fun ColumnScope.LiveCamera(
    capturing: Boolean, subtitle: String, back: () -> Unit, info: () -> Unit, gallery: () -> Unit,
    onCapture: (ImageCapture, Boolean) -> Unit
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var torch by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val capture = remember { ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build() }
    DisposableEffect(owner, attempt) {
        failed = false
        val future = ProcessCameraProvider.getInstance(context)
        var disposed = false
        val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
        var provider: ProcessCameraProvider? = null
        future.addListener({
            if (!disposed) {
                try {
                    val service = future.get()
                    provider = service
                    camera = service.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
                } catch (error: Exception) {
                    android.util.Log.e("CameraScreen", "Camera unavailable", error)
                    failed = true
                }
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            disposed = true
            camera?.cameraControl?.enableTorch(false)
            provider?.unbind(preview, capture)
        }
    }
    val ready = camera != null && !failed && !capturing
    InspectionHeader("Inspect", subtitle, back, info) {
        IconButton(enabled = ready, onClick = { onCapture(capture, true) }) {
            Icon(Icons.Outlined.CropFree, "Capture and draw box", tint = if (ready) MutedInk else ControlEdge)
        }
    }
    Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = Gutter)
        .clip(CardShape).background(Viewfinder).border(1.dp, ControlEdge, CardShape),
        contentAlignment = Alignment.Center) {
        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize().clipToBounds())
        if (failed) {
            Column(Modifier.background(Panel).padding(Gutter)) {
                Text("Unable to open the rear camera", color = Danger)
                TextButton(onClick = { attempt++ }) { Text("Retry") }
            }
        } else if (camera == null || capturing) {
            CircularProgressIndicator(color = Action)
        } else {
            Canvas(Modifier.size(32.dp)) {
                for (direction in listOf(Offset(1f, 0f), Offset(-1f, 0f), Offset(0f, 1f), Offset(0f, -1f))) {
                    val start = center + direction * 5.dp.toPx()
                    val end = center + direction * 15.dp.toPx()
                    drawLine(Color.Black.copy(alpha = .32f), start, end, 2.5.dp.toPx())
                    drawLine(Action, start, end, 1.5.dp.toPx())
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = Gutter, vertical = 22.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CameraControl(if (torch) "Torch on" else "Torch", Modifier.weight(1f),
            enabled = ready && camera?.cameraInfo?.hasFlashUnit() == true,
            icon = if (torch) Icons.Outlined.FlashlightOn else Icons.Outlined.FlashlightOff) {
            torch = !torch
            camera?.cameraControl?.enableTorch(torch)
        }
        val touches = remember { MutableInteractionSource() }
        val tint = if (ready) Action else ControlEdge
        Box(Modifier.size(74.dp).pressScale(touches).clip(CircleShape).border(2.dp, tint, CircleShape)
            .clickable(interactionSource = touches, indication = LocalIndication.current, enabled = ready,
                role = androidx.compose.ui.semantics.Role.Button) { onCapture(capture, false) }
            .padding(6.dp).background(tint, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.Camera, "Capture and inspect", Modifier.size(31.dp), tint = Workspace)
        }
        CameraControl("Gallery", Modifier.weight(1f), !capturing, click = gallery)
    }
}

@Composable
private fun CameraControl(label: String, modifier: Modifier, enabled: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null, click: () -> Unit) {
    OutlinedButton(onClick = click, enabled = enabled, modifier = modifier.heightIn(min = Touch),
        shape = CircleShape, border = BorderStroke(1.dp, Line), contentPadding = PaddingValues(5.dp),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = Dock, contentColor = Ink,
            disabledContentColor = Steel, disabledContainerColor = Field)) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(17.dp))
            Spacer(Modifier.width(5.dp))
        }
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

// Decode into software memory for pixel access, bounding the size before allocation.
private fun loadInspectionImage(context: Context, uri: Uri): Bitmap {
    val resolver = context.contentResolver
    val limit = 2048
    if (Build.VERSION.SDK_INT >= 28) {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val scale = limit.toFloat() / maxOf(info.size.width, info.size.height)
            if (scale < 1f) decoder.setTargetSize(
                (info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
        }
    }
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true; inSampleSize = 1 }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > limit) {
        options.inSampleSize *= 2
    }
    options.inJustDecodeBounds = false
    val image = checkNotNull(resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) })
    val exif = resolver.openInputStream(uri)?.use { ExifInterface(it) } ?: return image
    val transform = Matrix().apply {
        if (exif.isFlipped) setScale(-1f, 1f)
        postRotate(exif.rotationDegrees.toFloat())
    }
    return Bitmap.createBitmap(image, 0, 0, image.width, image.height, transform, true)
}

private fun captureImage(
    context: Context,
    imageCapture: ImageCapture,
    cameraViewModel: CameraViewModel,
    onFinished: (Boolean) -> Unit
) {

    imageCapture.takePicture(
        ContextCompat.getMainExecutor(context),
        object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(imageProxy: ImageProxy) {
                val bitmap = cameraViewModel.imageProxyToBitmap(imageProxy)
                imageProxy.close()
                onFinished(bitmap != null)
                if (bitmap != null) {
                    cameraViewModel.processFrame(bitmap)
                } else {
                    android.widget.Toast.makeText(
                        context,
                        "Failed to decode captured camera frame",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            }

            override fun onError(exception: ImageCaptureException) {
                onFinished(false)
                android.widget.Toast.makeText(
                    context,
                    "Camera capture failed: ${exception.message ?: "unknown error"}",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    )
}
