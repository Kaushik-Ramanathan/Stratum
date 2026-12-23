package com.stratum.ui.training

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stratum.StratumApp
import com.stratum.data.db.StratumDatabase
import com.stratum.data.model.CheckpointEntity
import com.stratum.data.model.TrainingMetrics
import com.stratum.ml.ModelManager
import com.stratum.ui.components.StratumBottomNav
import com.stratum.ui.components.NavTab
import com.stratum.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Stitch On-Device Model Adaptation Screen
 */
@Composable
fun TrainingScreen(
    onBack: () -> Unit,
    onNavigateToHome: () -> Unit = onBack,
    onNavigateToCamera: () -> Unit = {},
    onNavigateToLogs: () -> Unit = {},
    onNavigateToSync: () -> Unit = {},
    onNavigateToChat: () -> Unit = {}
) {
    val app = StratumApp.instance
    val db = remember { StratumDatabase.getInstance(app, app.deviceId) }
    val modelManager = ModelManager.getInstance()
    val syncManager = remember { com.stratum.sync.SyncManager.getInstance(app) }
    val connectivityState by syncManager.connectivityState.collectAsState()
    val isGatewayConnected = connectivityState == com.stratum.transport.ConnectivityState.CONNECTED
    val scope = rememberCoroutineScope()

    var isTraining by remember { mutableStateOf(false) }
    var trainingProgressText by remember { mutableStateOf("RETRAIN ADAPTER") }
    var unusedCount by remember { mutableIntStateOf(0) }
    var totalCorrectionsCount by remember { mutableIntStateOf(0) }
    var adapterVersion by remember { mutableIntStateOf(modelManager.adapterVersion) }
    var checkpoints by remember { mutableStateOf<List<CheckpointEntity>>(emptyList()) }
    var statusFeedback by remember { mutableStateOf<String?>(null) }
    var bannerMessage by remember { mutableStateOf<String?>(null) }

    // Pulse dot animation
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.9f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse"
    )

    // Load actual correction counts & persisted checkpoints from encrypted Room DB
    LaunchedEffect(adapterVersion) {
        unusedCount = db.correctionDao().getUnusedCorrectionCount()
        totalCorrectionsCount = db.correctionDao().getCorrectionCount()
        checkpoints = db.checkpointDao().getAllCheckpoints()
        adapterVersion = modelManager.adapterVersion
    }

    Scaffold(
        containerColor = StitchBlack,
        topBar = {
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
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = onBack, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Outlined.ArrowBack, contentDescription = "Back", tint = StitchWhite, modifier = Modifier.size(18.dp))
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "ADAPTATION",
                                color = StitchWhite,
                                fontFamily = AppTokens.FontMono,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Black,
                                letterSpacing = 2.5.sp
                            )
                            Spacer(Modifier.width(10.dp))
                            Surface(
                                color = StitchSurfaceSubtle,
                                border = BorderStroke(1.dp, StitchBorderLight)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(5.dp)
                                            .alpha(pulseAlpha)
                                            .clip(CircleShape)
                                            .background(if (isGatewayConnected) StitchEmerald else StitchTextMuted)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = if (isGatewayConnected) "WI-FI SYNC READY" else "LOCAL OFFLINE",
                                        color = StitchTextSubtle,
                                        fontFamily = AppTokens.FontMono,
                                        fontSize = 8.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.sp
                                    )
                                }
                            }
                        }

                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(StitchWhite.copy(alpha = 0.9f))
                        )
                    }

                    // Hairline border
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(StitchBorderSubtle)
                    )
                }
            }
        },
        bottomBar = {
            StratumBottomNav(
                currentTab = NavTab.ADAPT,
                onTabSelected = { tab ->
                    when (tab) {
                        NavTab.HOME -> onNavigateToHome()
                        NavTab.INSPECT -> onNavigateToCamera()
                        NavTab.LOGS -> onNavigateToLogs()
                        NavTab.CHAT -> onNavigateToChat()
                        NavTab.ADAPT -> { /* already here */ }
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
                .verticalScroll(rememberScrollState())
        ) {
            // Honest experimental feature scope notice
            Surface(
                color = StitchPanel,
                border = BorderStroke(1.dp, StitchBorderSubtle),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "EXPERIMENTAL ON-DEVICE ADAPTER (SEPARATE FROM PRIMARY DETECTOR)",
                        color = StitchAmber,
                        fontFamily = AppTokens.FontMono,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp
                    )
                    Text(
                        text = "Live camera inspection uses the frozen 5-class MobileNetV3 TFLite model. Field corrections train and sync this separate 4-class on-device ModelAdapter.",
                        color = StitchTextMuted,
                        fontFamily = AppTokens.FontSans,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                }
            }

            // Hero Metrics: Real Evaluated Training Accuracy & Actual Logged Corrections
            val activeCheckpoint = checkpoints.firstOrNull { it.isActive } ?: checkpoints.firstOrNull()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
            ) {
                // Column 1: Evaluated Training Accuracy of Active Adapter Checkpoint
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .background(StitchBlack)
                        .padding(horizontal = 24.dp, vertical = 20.dp)
                ) {
                    val accText = activeCheckpoint?.accuracyEstimate?.let {
                        "${String.format(java.util.Locale.US, "%.1f", it * 100f)}%"
                    } ?: "--"
                    Text(
                        text = accText,
                        color = StitchWhite,
                        fontFamily = AppTokens.FontSans,
                        fontSize = 36.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = (-1).sp,
                        lineHeight = 38.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "TRAIN ACC",
                            color = StitchTextMuted,
                            fontFamily = AppTokens.FontMono,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 0.5.sp
                        )
                        Text(
                            text = if (activeCheckpoint == null) "(BASE)" else "(V${activeCheckpoint.version})",
                            color = StitchWhite,
                            fontFamily = AppTokens.FontMono,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // Vertical Divider
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(StitchBorderSubtle)
                )

                // Column 2: Actual Logged Field Corrections
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .background(StitchBlack)
                        .padding(horizontal = 24.dp, vertical = 20.dp)
                ) {
                    Text(
                        text = "$totalCorrectionsCount",
                        color = StitchWhite,
                        fontFamily = AppTokens.FontSans,
                        fontSize = 36.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = (-1).sp,
                        lineHeight = 38.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "CORRECTIONS",
                            color = StitchTextMuted,
                            fontFamily = AppTokens.FontMono,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 0.5.sp
                        )
                        Text(
                            text = "($unusedCount NEW)",
                            color = StitchWhite,
                            fontFamily = AppTokens.FontMono,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // Horizontal Divider
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(StitchBorderSubtle)
            )

            // Local Training Buffer Card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom
                    ) {
                        Text(
                            text = "$unusedCount / 20 corrections collected",
                            color = StitchWhite,
                            fontFamily = AppTokens.FontSans,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        val pct = ((unusedCount / 20f).coerceIn(0f, 1f) * 100).toInt()
                        Text(
                            text = "$pct%",
                            color = StitchTextMuted,
                            fontFamily = AppTokens.FontMono,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    // Sleek Minimal Progress Bar
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .border(BorderStroke(1.dp, Color(0xFF23232A)))
                            .background(Color(0xFF16161A))
                    ) {
                        val fraction = (unusedCount / 20f).coerceIn(0f, 1f)
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(fraction)
                                .background(StitchWhite)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Auto-retrains at 20 corrections",
                            color = StitchTextMuted,
                            fontFamily = AppTokens.FontMono,
                            fontSize = 11.sp
                        )
                        Text(
                            text = "ON-DEVICE ADAPTER",
                            color = StitchTextDim,
                            fontFamily = AppTokens.FontMono,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp
                        )
                    }
                }

                // RETRAIN ADAPTER Action Button (trains ONLY on real logged corrections)
                Button(
                    onClick = {
                        if (isTraining) return@Button
                        isTraining = true
                        bannerMessage = null
                        scope.launch {
                            val unused = db.correctionDao().getUnusedCorrections()
                            val trainingSet = if (unused.isNotEmpty()) unused else db.correctionDao().getAllCorrectionsOnce()
                            if (trainingSet.isEmpty()) {
                                bannerMessage = "No field corrections logged yet. Capture & correct frames in Inspect first."
                                isTraining = false
                                return@launch
                            }
                            trainingProgressText = "TRAINING ON ${trainingSet.size} REAL SAMPLES..."
                            modelManager.triggerRetraining(
                                corrections = trainingSet,
                                onProgress = { metrics ->
                                    trainingProgressText = "EPOCH ${metrics.epoch} · ${(metrics.accuracy * 100).toInt()}% ACC"
                                },
                                onComplete = { newAdapter, accuracy ->
                                    scope.launch {
                                        if (unused.isNotEmpty()) {
                                            db.correctionDao().markCorrectionsAsUsed()
                                        }
                                        unusedCount = db.correctionDao().getUnusedCorrectionCount()
                                        totalCorrectionsCount = db.correctionDao().getCorrectionCount()
                                        val newVersion = modelManager.adapterVersion
                                        adapterVersion = newVersion

                                        val cp = CheckpointEntity(
                                            id = UUID.randomUUID().toString(),
                                            version = newVersion,
                                            timestamp = modelManager.lastAdapterTimestamp,
                                            sourceDeviceId = app.deviceId,
                                            correctionCount = trainingSet.size,
                                            accuracyEstimate = accuracy,
                                            adapterWeights = newAdapter.serialize(),
                                            isActive = true,
                                            parentCheckpointId = "V${(newVersion - 1).coerceAtLeast(0)}"
                                        )
                                        db.checkpointDao().deactivateAllCheckpoints()
                                        db.checkpointDao().insert(cp)
                                        checkpoints = db.checkpointDao().getAllCheckpoints()
                                        if (syncManager.isGatewayConnected()) {
                                            syncManager.syncCheckpointsNow()
                                        }

                                        bannerMessage = "Saved checkpoint V$newVersion (${trainingSet.size} samples, ${(accuracy * 100).toInt()}% train acc)"
                                        trainingProgressText = "RETRAIN ADAPTER"
                                        isTraining = false
                                    }
                                },
                                onError = { err ->
                                    bannerMessage = "Training failed: ${err.message ?: "unknown error"}"
                                    trainingProgressText = "RETRAIN ADAPTER"
                                    isTraining = false
                                }
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = StitchWhite,
                        contentColor = StitchBlack
                    ),
                    shape = AppTokens.ShapeButton,
                    border = BorderStroke(1.dp, StitchWhite)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Bolt,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = trainingProgressText,
                            fontFamily = AppTokens.FontMono,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.5.sp
                        )
                    }
                }

                bannerMessage?.let { msg ->
                    Text(
                        text = msg,
                        color = StitchTextMuted,
                        fontFamily = AppTokens.FontMono,
                        fontSize = 10.sp,
                        lineHeight = 14.sp
                    )
                }
            }

            // Horizontal Divider
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(StitchBorderSubtle)
            )

            // Minimalist Checkpoints List Section
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "CHECKPOINTS",
                        color = StitchTextMuted,
                        fontFamily = AppTokens.FontMono,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.sp
                    )
                    Text(
                        text = if (checkpoints.isEmpty()) "0 SAVED" else "${checkpoints.size} STAGED",
                        color = StitchTextDim,
                        fontFamily = AppTokens.FontMono,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                if (checkpoints.isEmpty()) {
                    // Initial first-install state: No checkpoints saved yet
                    Surface(
                        color = StitchBlack,
                        border = BorderStroke(1.dp, StitchBorderSubtle),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Layers,
                                contentDescription = null,
                                tint = StitchTextDim,
                                modifier = Modifier.size(28.dp)
                            )
                            Text(
                                text = "INITIAL BASE MODEL ACTIVE",
                                color = StitchWhite,
                                fontFamily = AppTokens.FontMono,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp
                            )
                            Text(
                                text = "Zero checkpoints staged. Collect field corrections ($unusedCount/20) and tap 'RETRAIN NOW' to adapt on-device model weights.",
                                color = StitchTextMuted,
                                fontFamily = AppTokens.FontSans,
                                fontSize = 11.sp,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                lineHeight = 16.sp
                            )
                        }
                    }
                } else {
                    // Real dynamically loaded checkpoints from Room
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(BorderStroke(1.dp, StitchBorderSubtle))
                            .background(Color(0xFF0A0A0C))
                    ) {
                        checkpoints.forEachIndexed { index, cp ->
                            val isActive = cp.isActive
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(if (isActive) Color(0xFF0F1014) else StitchBlack)
                                    .padding(16.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = "V${cp.version} CHECKPOINT",
                                            color = StitchWhite,
                                            fontFamily = AppTokens.FontMono,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = 1.sp
                                        )
                                        if (isActive) {
                                            Spacer(Modifier.width(8.dp))
                                            Surface(color = StitchWhite) {
                                                Text(
                                                    text = "ACTIVE",
                                                    color = StitchBlack,
                                                    fontFamily = AppTokens.FontMono,
                                                    fontSize = 8.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    letterSpacing = 1.sp,
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = "${cp.correctionCount} samples • Est. Acc: ${((cp.accuracyEstimate ?: 0f) * 100).toInt()}%",
                                        color = Color(0xFF717886),
                                        fontFamily = AppTokens.FontMono,
                                        fontSize = 10.sp
                                    )
                                }

                                if (isActive) {
                                    Icon(
                                        imageVector = Icons.Outlined.CheckCircle,
                                        contentDescription = "Active Checkpoint",
                                        tint = StitchWhite,
                                        modifier = Modifier.size(20.dp)
                                    )
                                } else {
                                    Surface(
                                        color = Color(0xFF0D0D10),
                                        border = BorderStroke(1.dp, Color(0xFF27272F)),
                                        shape = AppTokens.ShapeButton,
                                        modifier = Modifier.clickable {
                                            scope.launch {
                                                statusFeedback = "VERIFYING..."
                                                val ok = modelManager.activateSavedCheckpoint(app, cp.id)
                                                if (ok) {
                                                    adapterVersion = modelManager.adapterVersion
                                                    checkpoints = db.checkpointDao().getAllCheckpoints()
                                                    bannerMessage = "Rolled back to verified checkpoint V${cp.version}"
                                                } else {
                                                    bannerMessage = "Rollback rejected: checkpoint V${cp.version} failed integrity verification"
                                                }
                                                statusFeedback = null
                                            }
                                        }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(Icons.Outlined.History, contentDescription = null, tint = Color(0xFF949CA9), modifier = Modifier.size(13.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                text = statusFeedback ?: "ROLLBACK",
                                                color = Color(0xFF949CA9),
                                                fontFamily = AppTokens.FontMono,
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                letterSpacing = 1.sp
                                            )
                                        }
                                    }
                                }
                            }

                            if (index < checkpoints.size - 1) {
                                Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(StitchBorderSubtle))
                            }
                        }
                    }
                }
            }
        }
    }
}
