package com.stratum.ui.camera

import android.content.Context
import android.graphics.Bitmap
import android.view.ViewGroup
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.stratum.ui.components.BoundingBoxOverlay
import com.stratum.ui.components.StratumBottomNav
import com.stratum.ui.components.StratumBrandLogo
import com.stratum.ui.components.NavTab
import com.stratum.ui.components.SaliencyOverlay
import com.stratum.ui.correction.CorrectionOverlay
import com.stratum.ui.theme.*
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState

/**
 * Stitch Live HUD Inspection Screen — Strict Visual Reproduction of live_hud_inspection_minimal_swiss
 */
@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun CameraScreen(
    onBack: () -> Unit,
    onOpenCorrections: () -> Unit = {},
    onNavigateToChat: () -> Unit = {},
    onNavigateToHome: () -> Unit = onBack,
    onNavigateToTraining: () -> Unit = {},
    onNavigateToSync: () -> Unit = {},
    cameraViewModel: CameraViewModel = viewModel()
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val uiState by cameraViewModel.uiState.collectAsState()
    val syncManager = remember { com.stratum.sync.SyncManager.getInstance(context) }
    val locationTracker = remember { com.stratum.location.LocationTracker.getInstance(context) }
    val connectivityState by syncManager.connectivityState.collectAsState()
    val pendingQueueCount by syncManager.pendingQueueCount.collectAsState()
    val locationSnapshot by locationTracker.locationState.collectAsState()
    val isGatewayConnected = connectivityState == com.stratum.transport.ConnectivityState.CONNECTED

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
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var cameraControl by remember { mutableStateOf<androidx.camera.core.CameraControl?>(null) }
    var cameraInfo by remember { mutableStateOf<androidx.camera.core.CameraInfo?>(null) }
    var isTorchOn by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            if (isTorchOn) {
                cameraControl?.enableTorch(false)
            }
        }
    }

    LaunchedEffect(Unit) {
        if (!cameraPermission.status.isGranted) {
            cameraPermission.launchPermissionRequest()
        }
    }

    Scaffold(
        containerColor = StitchBlack,
        topBar = {
            // Swiss Minimalist Header
            Surface(
                color = StitchBlack,
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = onBack,
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(Icons.Outlined.ArrowBack, contentDescription = "Back", tint = StitchWhite, modifier = Modifier.size(20.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            StratumBrandLogo(modifier = Modifier.size(24.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "STRATUM",
                                color = StitchWhite,
                                fontFamily = AppTokens.FontSans,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Black,
                                letterSpacing = 2.5.sp
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            // Chat shortcut
                            IconButton(
                                onClick = onNavigateToChat,
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(Icons.Outlined.Chat, contentDescription = "Field Chat", tint = StitchTextMuted, modifier = Modifier.size(18.dp))
                            }

                            // Live Local Wi-Fi Gateway / Offline Telemetry Badge
                            Surface(
                                color = StitchPanel,
                                border = BorderStroke(1.dp, if (isGatewayConnected) StitchEmerald.copy(alpha = 0.5f) else StitchBorderLight),
                                shape = RoundedCornerShape(AppTokens.RadiusBadge),
                                modifier = Modifier.clickable { onNavigateToSync() }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(5.dp)
                                            .clip(CircleShape)
                                            .background(if (isGatewayConnected) StitchEmerald else StitchTextMuted)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = if (isGatewayConnected) "WI-FI" else "OFFLINE",
                                        color = if (isGatewayConnected) StitchEmerald else StitchTextMuted,
                                        fontFamily = AppTokens.FontMono,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Medium,
                                        letterSpacing = 1.sp
                                    )
                                    Text(
                                        text = " / ",
                                        color = StitchTextDim,
                                        fontFamily = AppTokens.FontMono,
                                        fontSize = 10.sp
                                    )
                                    val statusRight = buildString {
                                        if (batteryPercent != null) append("${batteryPercent}%")
                                        if (pendingQueueCount > 0) {
                                            if (isNotEmpty()) append(" · ")
                                            append("${pendingQueueCount}Q")
                                        }
                                        if (isEmpty()) append("AI")
                                    }
                                    Text(
                                        text = statusRight,
                                        color = StitchWhite,
                                        fontFamily = AppTokens.FontMono,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        letterSpacing = 0.5.sp
                                    )
                                }
                            }
                        }
                    }

                    // Bottom hairline border
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(StitchBorder)
                    )
                }
            }
        },
        bottomBar = {
            StratumBottomNav(
                currentTab = NavTab.INSPECT,
                onTabSelected = { tab ->
                    when (tab) {
                        NavTab.HOME -> onNavigateToHome()
                        NavTab.INSPECT -> { /* already here */ }
                        NavTab.LOGS -> onOpenCorrections()
                        NavTab.CHAT -> onNavigateToChat()
                        NavTab.ADAPT -> onNavigateToTraining()
                        NavTab.MESH -> onNavigateToSync()
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(StitchBlack)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Viewfinder Frame (3:4 ratio)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .border(BorderStroke(1.dp, StitchBorderLight))
                    .background(Color(0xFF0A0A0A)),
                contentAlignment = Alignment.Center
            ) {
                if (cameraPermission.status.isGranted) {
                    // Live Camera Preview
                    AndroidView(
                        factory = { ctx ->
                            PreviewView(ctx).apply {
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                                scaleType = PreviewView.ScaleType.FILL_CENTER

                                val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                                cameraProviderFuture.addListener({
                                    val cameraProvider = cameraProviderFuture.get()

                                    val preview = Preview.Builder().build().also {
                                        it.setSurfaceProvider(surfaceProvider)
                                    }

                                    val capture = ImageCapture.Builder()
                                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                                        .build()
                                    imageCapture = capture

                                    try {
                                        cameraProvider.unbindAll()
                                        val camera = cameraProvider.bindToLifecycle(
                                            lifecycleOwner,
                                            CameraSelector.DEFAULT_BACK_CAMERA,
                                            preview,
                                            capture
                                        )
                                        cameraControl = camera.cameraControl
                                        cameraInfo = camera.cameraInfo
                                    } catch (e: Exception) {
                                        e.printStackTrace()
                                    }
                                }, ContextCompat.getMainExecutor(ctx))
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )

                    // Captured Frame overlay if frozen
                    uiState.capturedBitmap?.let { bitmap ->
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = "Captured inspection frame",
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    // Saliency Heatmap Layer
                    if (uiState.saliencyEnabled) {
                        SaliencyOverlay(
                            saliencyBitmap = uiState.saliencyBitmap,
                            alpha = 0.6f,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    // Center Hairline Crosshairs (Stitch exact)
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .align(Alignment.Center),
                        contentAlignment = Alignment.Center
                    ) {
                        // Center circle
                        Box(
                            modifier = Modifier
                                .size(16.dp)
                                .border(BorderStroke(1.dp, StitchWhite.copy(alpha = 0.4f)), CircleShape)
                        )
                        // Horizontal hairline
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(0.75.dp)
                                .background(StitchWhite.copy(alpha = 0.5f))
                        )
                        // Vertical hairline
                        Box(
                            modifier = Modifier
                                .width(0.75.dp)
                                .fillMaxHeight()
                                .background(StitchWhite.copy(alpha = 0.5f))
                        )
                    }

                    // AI Detection Bounding Boxes
                    if (uiState.detections.isNotEmpty()) {
                        val imgW = uiState.capturedBitmap?.width ?: 640
                        val imgH = uiState.capturedBitmap?.height ?: 480

                        BoundingBoxOverlay(
                            detections = uiState.detections,
                            imageWidth = imgW,
                            imageHeight = imgH,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    // Top HUD Controls inside Viewfinder
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter)
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Sensor label
                        Surface(
                            color = StitchBlack.copy(alpha = 0.85f),
                            border = BorderStroke(1.dp, StitchBorderBright)
                        ) {
                            Text(
                                text = "SENSOR // OPTICAL-01",
                                color = StitchTextMuted,
                                fontFamily = AppTokens.FontMono,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Medium,
                                letterSpacing = 1.sp,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }

                        // Saliency Heatmap Toggle Button
                        Surface(
                            color = StitchBlack.copy(alpha = 0.9f),
                            border = BorderStroke(1.dp, if (uiState.saliencyEnabled) StitchWhite else StitchBorderBright),
                            modifier = Modifier.clickable {
                                cameraViewModel.toggleSaliency()
                            }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(4.dp)
                                        .clip(CircleShape)
                                        .background(if (uiState.saliencyEnabled) StitchWhite else Color.Transparent)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = if (uiState.saliencyEnabled) "SALIENCY HEATMAP [ON]" else "SALIENCY HEATMAP [OFF]",
                                    color = if (uiState.saliencyEnabled) StitchWhite else StitchTextMuted,
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.sp
                                )
                            }
                        }
                    }

                } else {
                    // Camera permission needed
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(Icons.Outlined.CameraAlt, null, tint = StitchTextMuted, modifier = Modifier.size(48.dp))
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "Camera access is required for inspection",
                            color = StitchTextMuted,
                            fontFamily = AppTokens.FontMono,
                            fontSize = 11.sp
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(
                            onClick = { cameraPermission.launchPermissionRequest() },
                            colors = ButtonDefaults.buttonColors(containerColor = StitchWhite, contentColor = StitchBlack),
                            shape = AppTokens.ShapeButton
                        ) {
                            Text("GRANT PERMISSION", fontFamily = AppTokens.FontMono, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // Bottom Defect Overlay Panel (Stitch High-Contrast Layout)
            Surface(
                color = StitchSurface,
                border = BorderStroke(1.dp, StitchBorderLight),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (uiState.detections.isNotEmpty() || uiState.capturedBitmap != null) {
                        val topDefect = uiState.selectedDetection ?: uiState.detections.firstOrNull()
                        val locationPrefix = uiState.currentSession?.locationName?.takeIf { it.isNotBlank() }
                            ?: locationSnapshot.formattedCoords()?.let { "GPS $it" }
                            ?: "Field Inspection"
                        val defectTitle = if (topDefect != null) {
                            "$locationPrefix · ${topDefect.className} · ${(topDefect.confidence * 100).toInt()}% conf"
                        } else {
                            "$locationPrefix · Frame Captured · Ready for Review"
                        }

                        // Defect Summary & Meta
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Top
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "DEFECT CLASSIFICATION${if (uiState.inferenceTimeMs > 0) " · ${uiState.inferenceTimeMs}MS" else ""}",
                                    color = StitchTextMuted,
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
                                    letterSpacing = 1.5.sp
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = defectTitle,
                                    color = StitchWhite,
                                    fontFamily = AppTokens.FontSans,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    lineHeight = 18.sp
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Surface(
                                    color = StitchPanelElevated,
                                    border = BorderStroke(1.dp, StitchBorderBright),
                                    shape = RoundedCornerShape(AppTokens.RadiusBadge)
                                ) {
                                    Text(
                                        text = topDefect?.severityLevel ?: "READY",
                                        color = StitchWhite,
                                        fontFamily = AppTokens.FontMono,
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.sp,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                    )
                                }
                                IconButton(
                                    onClick = { cameraViewModel.clearDetections() },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        Icons.Outlined.Close,
                                        contentDescription = "New capture",
                                        tint = StitchTextMuted,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }

                        // Balanced, Uniform Swiss Dual Buttons
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            // VERIFY DEFECT -> queues structured DEFECT_REPORT for Wi-Fi gateway & Supervisor Dashboard
                            Button(
                                onClick = {
                                    topDefect?.let {
                                        com.stratum.chat.ChatManager.getInstance(context).sendDefectReport(
                                            machineId = it.machineId,
                                            defectClass = it.canonicalCategory.ifBlank { it.className },
                                            confidence = it.confidence,
                                            severity = it.severityLevel,
                                            notes = it.severityRationale.ifBlank { "Verified by field inspector via on-device AI." },
                                            locationTag = locationSnapshot.formattedLabel("GPS unavailable")
                                        )
                                    }
                                    android.widget.Toast.makeText(
                                        context,
                                        if (isGatewayConnected) "DEFECT REPORT SENT TO GATEWAY" else "VERIFIED & QUEUED OFFLINE",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp),
                                shape = AppTokens.ShapeButton,
                                border = BorderStroke(1.dp, StitchWhite),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = StitchBlack,
                                    contentColor = StitchWhite
                                ),
                                contentPadding = PaddingValues(horizontal = 8.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    Icon(Icons.Outlined.Check, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "VERIFY DEFECT",
                                        fontFamily = AppTokens.FontMono,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.sp
                                    )
                                }
                            }

                            // CORRECT (FP/FN)
                            Button(
                                onClick = { showCorrectionOverlay = true },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp),
                                shape = AppTokens.ShapeButton,
                                border = BorderStroke(1.dp, StitchBorderBright),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = StitchPanelElevated,
                                    contentColor = StitchWhite
                                ),
                                contentPadding = PaddingValues(horizontal = 8.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    Icon(Icons.Outlined.Tune, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "CORRECT (FP/FN)",
                                        fontFamily = AppTokens.FontMono,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.sp
                                    )
                                }
                            }
                        }

                    } else {
                        // Idle Camera Controls (Torch, Inspect Shutter, Draw Box)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceAround,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Torch Button
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Surface(
                                    color = StitchPanel,
                                    border = BorderStroke(1.dp, if (isTorchOn) StitchWhite else StitchBorderBright),
                                    shape = AppTokens.ShapeButton,
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clickable {
                                            val hasFlash = cameraInfo?.hasFlashUnit() ?: false
                                            if (hasFlash) {
                                                val nextTorch = !isTorchOn
                                                cameraControl?.enableTorch(nextTorch)
                                                isTorchOn = nextTorch
                                            } else {
                                                android.widget.Toast.makeText(context, "Flash unavailable", android.widget.Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            if (isTorchOn) Icons.Outlined.FlashOn else Icons.Outlined.FlashOff,
                                            contentDescription = "Torch",
                                            tint = if (isTorchOn) StitchWhite else StitchTextMuted,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                                Text("TORCH", fontFamily = AppTokens.FontMono, fontSize = 9.sp, color = StitchTextMuted)
                            }

                            // Primary Shutter: Inspect Button
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Surface(
                                    color = StitchBlack,
                                    border = BorderStroke(2.5.dp, StitchWhite),
                                    shape = CircleShape,
                                    modifier = Modifier
                                        .size(60.dp)
                                        .clickable(enabled = !uiState.isProcessing) {
                                            captureImage(context, imageCapture, cameraViewModel)
                                        }
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        if (uiState.isProcessing) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(24.dp),
                                                color = StitchWhite,
                                                strokeWidth = 2.dp
                                            )
                                        } else {
                                            Box(
                                                modifier = Modifier
                                                    .size(46.dp)
                                                    .clip(CircleShape)
                                                    .background(StitchWhite)
                                            )
                                        }
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                                Text("INSPECT", fontFamily = AppTokens.FontMono, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = StitchWhite)
                            }

                            // Draw Box Button
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Surface(
                                    color = StitchPanel,
                                    border = BorderStroke(1.dp, StitchBorderBright),
                                    shape = AppTokens.ShapeButton,
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clickable {
                                            if (uiState.capturedBitmap == null) {
                                                captureImage(context, imageCapture, cameraViewModel)
                                            }
                                            showCorrectionOverlay = true
                                        }
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            Icons.Outlined.CropFree,
                                            contentDescription = "Draw defect",
                                            tint = StitchWhite,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                                Text("DRAW BOX", fontFamily = AppTokens.FontMono, fontSize = 9.sp, color = StitchTextMuted)
                            }
                        }
                    }
                }
            }
        }

        // Full Correction Overlay Dialog
        if (showCorrectionOverlay && (uiState.detections.isNotEmpty() || uiState.capturedBitmap != null)) {
            val targetDetection = uiState.selectedDetection
                ?: uiState.detections.firstOrNull()
                ?: com.stratum.data.model.Detection(
                    id = java.util.UUID.randomUUID().toString(),
                    boundingBox = android.graphics.RectF(100f, 100f, 300f, 300f),
                    className = "No Defect",
                    classIndex = 3,
                    confidence = 0.5f,
                    featureVector = FloatArray(960) { 0f },
                    spatialFeatures = FloatArray(7 * 7 * 960) { 0f }
                )

            CorrectionOverlay(
                detection = targetDetection,
                capturedBitmap = uiState.capturedBitmap,
                initialDrawingMode = uiState.detections.isEmpty(),
                onDismiss = { showCorrectionOverlay = false },
                onCorrectionSaved = {
                    showCorrectionOverlay = false
                    // Re-run inference with the newly adapted model on the current frame
                    val currentFrame = uiState.capturedBitmap
                    if (currentFrame != null) {
                        cameraViewModel.processFrame(currentFrame)
                    } else {
                        cameraViewModel.clearDetections()
                    }
                }
            )
        }
    }
}

private fun captureImage(
    context: Context,
    imageCapture: ImageCapture?,
    cameraViewModel: CameraViewModel
) {
    if (imageCapture == null) {
        android.widget.Toast.makeText(
            context,
            "Camera not ready yet — wait for preview to initialize",
            android.widget.Toast.LENGTH_SHORT
        ).show()
        return
    }

    imageCapture.takePicture(
        ContextCompat.getMainExecutor(context),
        object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(imageProxy: ImageProxy) {
                val bitmap = cameraViewModel.imageProxyToBitmap(imageProxy)
                imageProxy.close()
                if (bitmap != null) {
                    cameraViewModel.captureAndProcess(bitmap)
                } else {
                    android.widget.Toast.makeText(
                        context,
                        "Failed to decode captured camera frame",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            }

            override fun onError(exception: ImageCaptureException) {
                android.widget.Toast.makeText(
                    context,
                    "Camera capture failed: ${exception.message ?: "unknown error"}",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    )
}
