package com.stratum.ui.camera

import android.content.Context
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

    var info by remember { mutableStateOf(false) }
    if (info) AlertDialog(onDismissRequest = { info = false },
        title = { Text("Inspection details") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Gap)) {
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

    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        WorkspaceHeader(if (bitmap == null) "Inspect" else "Inspection result", onBack,
            if (uiState.isDemoMode) "Demo mode" else null) {
            RoundTool(Icons.Outlined.Info, "Inspection details") { info = true }
        }
        when {
            bitmap == null && !cameraPermission.status.isGranted -> {
                EmptyState("Camera access required", "Allow Stratum to photograph the equipment surface.")
                Primary("Allow camera", Modifier.padding(horizontal = Gutter).fillMaxWidth()) {
                    cameraPermission.launchPermissionRequest()
                }
                TextButton(onClick = {
                    val uri = android.net.Uri.parse("package:${context.packageName}")
                    context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
                }, modifier = Modifier.padding(horizontal = Gap)) { Text("Open app settings") }
            }
            bitmap == null -> LiveCamera(capturing) { capture, draw ->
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
                    InspectionFrame(bitmap, Modifier.fillMaxWidth().height(photoHeight)) {
                        androidx.compose.animation.AnimatedVisibility(
                            visible = uiState.saliencyEnabled, modifier = Modifier.matchParentSize(),
                            enter = fadeIn(tween(Motion.Quick)), exit = fadeOut(tween(Motion.Quick))
                        ) { SaliencyOverlay(uiState.saliencyBitmap) }
                        BoundingBoxOverlay(uiState.detections, bitmap.width, bitmap.height)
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
    Detail("%.1f%% confidence  ·  Risk %d/100".format(finding.confidence * 100, (finding.riskScore * 100).toInt()))
    if (finding.requiresInspection) Text("Manual review required", color = Caution)
}

@Composable
private fun ColumnScope.LiveCamera(capturing: Boolean, onCapture: (ImageCapture, Boolean) -> Unit) {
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
    Box(Modifier.weight(1f).fillMaxWidth().background(Viewfinder), contentAlignment = Alignment.Center) {
        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize().clipToBounds())
        if (failed) {
            Column(Modifier.background(Panel).padding(Gutter)) {
                Text("Unable to open the rear camera", color = Danger)
                TextButton(onClick = { attempt++ }) { Text("Retry") }
            }
        } else if (camera == null || capturing) {
            CircularProgressIndicator(color = Action)
        } else {
            Icon(Icons.Outlined.Add, null, Modifier.size(28.dp), tint = Color.White)
        }
    }
    val ready = camera != null && !capturing
    Row(Modifier.fillMaxWidth().background(Viewfinder).padding(vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
        CameraControl(if (torch) "Torch on" else "Torch", if (torch) Icons.Outlined.FlashOn else Icons.Outlined.FlashOff,
            enabled = ready && camera?.cameraInfo?.hasFlashUnit() == true) {
            torch = !torch
            camera?.cameraControl?.enableTorch(torch)
        }
        val touches = remember { MutableInteractionSource() }
        Surface(onClick = { onCapture(capture, false) }, enabled = ready, shape = CircleShape,
            interactionSource = touches, modifier = Modifier.size(76.dp).pressScale(touches), color = Action, border = BorderStroke(5.dp, Selection)) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.PhotoCamera, "Capture and inspect", Modifier.size(30.dp), tint = Workspace)
            }
        }
        CameraControl("Draw box", Icons.Outlined.CropFree, ready) { onCapture(capture, true) }
    }
}

@Composable
private fun CameraControl(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean, click: () -> Unit) {
    Column(Modifier.width(92.dp).clickable(enabled = enabled, onClick = click).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        val tint = if (enabled) Ink else ControlEdge
        Icon(icon, null, tint = tint)
        Text(label, Modifier.padding(top = 6.dp), color = tint, style = MaterialTheme.typography.labelMedium)
    }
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
