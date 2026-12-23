package com.stratum.ui.home

import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stratum.alert.AlertManager
import com.stratum.ml.ModelManager
import com.stratum.ui.components.StratumBottomNav
import com.stratum.ui.components.StratumBrandLogo
import com.stratum.ui.components.NavTab
import com.stratum.ui.theme.*

/**
 * Stitch Home Screen — Minimal Swiss Monochromatic & Rugged Industrial Design:
 * - Simple, high-contrast, uncluttered presentation
 * - Clearly conveys what the app is and its 3 core pillars: Inspect (Vision), Adapt (On-Device Adaptation), Sync (Local Wi-Fi)
 * - Zero cognitive overload, zero duplicate buttons or clutter
 */
@Composable
fun HomeScreen(
    onNavigateToCamera: () -> Unit,
    onNavigateToCorrectionHistory: () -> Unit,
    onNavigateToTraining: () -> Unit,
    onNavigateToSync: () -> Unit,
    onNavigateToSession: () -> Unit,
    onNavigateToChat: () -> Unit
) {
    val context = LocalContext.current
    val modelManager = ModelManager.getInstance()
    val alertManager = remember { AlertManager.getInstance(context) }
    val activeAlert by alertManager.activeAlert.collectAsState()

    val db = remember { com.stratum.data.db.StratumDatabase.getInstance(context) }
    val sessions by db.sessionDao().getAllSessions().collectAsState(initial = emptyList())
    val corrections by db.correctionDao().getAllCorrections().collectAsState(initial = emptyList())

    val syncManager = remember { com.stratum.sync.SyncManager.getInstance(context) }
    val peers by syncManager.peers.collectAsState()
    val connectivityState by syncManager.connectivityState.collectAsState()
    val pendingQueueCount by syncManager.pendingQueueCount.collectAsState()
    val isGatewayConnected = connectivityState == com.stratum.transport.ConnectivityState.CONNECTED

    // Subtle pulsing animation for offline ready indicator
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.95f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(1600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseDot"
    )

    Scaffold(
        containerColor = StitchBlack,
        bottomBar = {
            StratumBottomNav(
                currentTab = NavTab.HOME,
                onTabSelected = { tab ->
                    when (tab) {
                        NavTab.HOME -> { /* already here */ }
                        NavTab.INSPECT -> onNavigateToCamera()
                        NavTab.LOGS -> onNavigateToCorrectionHistory()
                        NavTab.CHAT -> onNavigateToChat()
                        NavTab.ADAPT -> onNavigateToTraining()
                        NavTab.MESH -> onNavigateToSync()
                    }
                },
                chatBadgeCount = if (activeAlert != null) 1 else null,
                meshBadgeCount = if (pendingQueueCount > 0) pendingQueueCount else peers.size.takeIf { it > 0 },
                logsBadgeCount = corrections.count { !it.usedInTraining }.takeIf { it > 0 }
            )
        }
    ) { padding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(StitchBlack)
        ) {
            val minScreenHeight = maxHeight

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = minScreenHeight)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // -----------------------------------------------------------------
                // SECTION 1: Top Status Header & Hero Section
                // -----------------------------------------------------------------
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    // Top Status Header (Monogram + Offline Indicator)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StratumBrandLogo(modifier = Modifier.size(32.dp))
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = "STRATUM",
                                color = StitchWhite,
                                fontFamily = AppTokens.FontMono,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                letterSpacing = 1.5.sp
                            )
                        }

                        Surface(
                            color = StitchSurfaceSubtle,
                            border = BorderStroke(1.dp, StitchBorder),
                            shape = RectangleShape
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .alpha(pulseAlpha)
                                        .clip(CircleShape)
                                        .background(StitchEmerald)
                                )
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    text = "OFFLINE READY",
                                    color = StitchTextWhite,
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.sp
                                )
                            }
                        }
                    }

                    // Priority Alert Banner (Shown only if active distress alert)
                    activeAlert?.let { alert ->
                        Surface(
                            color = StitchBlack,
                            border = BorderStroke(1.5.dp, StitchRed),
                            shape = RectangleShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onNavigateToChat() }
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Outlined.Warning, null, tint = StitchRed, modifier = Modifier.size(22.dp))
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "PRIORITY // WORKER IN DANGER",
                                        color = StitchRed,
                                        fontFamily = AppTokens.FontMono,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.sp,
                                        letterSpacing = 1.sp
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = alert.message,
                                        color = StitchWhite,
                                        fontFamily = AppTokens.FontSans,
                                        fontSize = 12.sp,
                                        maxLines = 2
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                IconButton(onClick = { alertManager.dismissAlert() }) {
                                    Icon(Icons.Outlined.Close, "Dismiss", tint = StitchTextMuted, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }

                    // Hero Section: Clean, Aesthetic & Informative
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "FIELD-ADAPTIVE VISION",
                            color = StitchTextMuted,
                            fontFamily = AppTokens.FontMono,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 2.sp
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "Inspect offline.\nLearn in the field.",
                            color = StitchWhite,
                            fontFamily = AppTokens.FontSans,
                            fontSize = 28.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.5).sp,
                            lineHeight = 34.sp
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "Zero-cloud edge computer vision. Detect structural defects in real-time, adapt models directly from your inspections, and sync over local Wi-Fi gateway without internet.",
                            color = StitchTextMuted,
                            fontFamily = AppTokens.FontSans,
                            fontSize = 12.sp,
                            lineHeight = 18.sp
                        )
                    }
                }

                // -----------------------------------------------------------------
                // SECTION 2: Core App Pillars (Clean, Spaced Minimalist Rows)
                // -----------------------------------------------------------------
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    HomeFeatureRow(
                        step = "01",
                        title = "INSPECT",
                        subtitle = "Real-time AI camera detection for cracks, spalling, and corrosion",
                        icon = Icons.Outlined.CropFree,
                        onClick = onNavigateToCamera
                    )

                    HomeFeatureRow(
                        step = "02",
                        title = "ADAPT (EXP)",
                        subtitle = "Experimental on-device adapter trained from saved field corrections",
                        icon = Icons.Outlined.Tune,
                        onClick = onNavigateToTraining
                    )

                    HomeFeatureRow(
                        step = "03",
                        title = "WI-FI SYNC",
                        subtitle = "Connect to nearby Wi-Fi networks, sync model updates, and field comms",
                        icon = Icons.Outlined.Wifi,
                        onClick = onNavigateToSync
                    )
                }

                // -----------------------------------------------------------------
                // SECTION 3: Live Telemetry Summary & Primary Action CTA Button
                // -----------------------------------------------------------------
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    // Live Telemetry Summary
                    Surface(
                        color = StitchPanel,
                        border = BorderStroke(1.dp, StitchBorder),
                        shape = RectangleShape,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(
                                    text = "MODEL ENGINE",
                                    color = StitchTextDim,
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 8.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.sp
                                )
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    text = "Adapter v${modelManager.adapterVersion}.0",
                                    color = StitchWhite,
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .width(1.dp)
                                    .height(28.dp)
                                    .background(StitchBorder)
                            )

                            Column(
                                modifier = Modifier.clickable { onNavigateToSession() }
                            ) {
                                Text(
                                    text = "SESSIONS / EXPORT ↗",
                                    color = StitchTextDim,
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 8.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.sp
                                )
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    text = "${sessions.size} Sess · ${corrections.size} Corr",
                                    color = StitchWhite,
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .width(1.dp)
                                    .height(28.dp)
                                    .background(StitchBorder)
                            )

                            Column {
                                Text(
                                    text = "GATEWAY",
                                    color = StitchTextDim,
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 8.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.sp
                                )
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    text = when {
                                        isGatewayConnected && pendingQueueCount > 0 -> "Wi-Fi · ${pendingQueueCount}Q"
                                        isGatewayConnected -> "Wi-Fi Live"
                                        pendingQueueCount > 0 -> "Offline · ${pendingQueueCount}Q"
                                        else -> "Offline"
                                    },
                                    color = if (isGatewayConnected) StitchEmerald else if (pendingQueueCount > 0) StitchAmber else StitchTextMuted,
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    // Primary Action CTA Button
                    Surface(
                        color = StitchWhite,
                        shape = RectangleShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .clickable { onNavigateToCamera() }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 20.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "START INSPECTION",
                                color = StitchBlack,
                                fontFamily = AppTokens.FontMono,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 2.sp
                            )
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                                contentDescription = null,
                                tint = StitchBlack,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Clean, aesthetic Swiss Industrial Feature Row:
 * Conveys core capability clearly with comfortable touch targets and breathing room.
 */
@Composable
private fun HomeFeatureRow(
    step: String,
    title: String,
    subtitle: String,
    icon: ImageVector,
    onClick: () -> Unit
) {
    Surface(
        color = StitchPanel,
        border = BorderStroke(1.dp, StitchBorder),
        shape = RectangleShape,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                color = Color(0xFF161616),
                border = BorderStroke(1.dp, StitchBorder),
                shape = RectangleShape,
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = StitchWhite,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Spacer(Modifier.width(14.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = step,
                        color = StitchTextDim,
                        fontFamily = AppTokens.FontMono,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = title,
                        color = StitchWhite,
                        fontFamily = AppTokens.FontMono,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp
                    )
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = subtitle,
                    color = StitchTextMuted,
                    fontFamily = AppTokens.FontSans,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp
                )
            }

            Spacer(Modifier.width(10.dp))

            Icon(
                imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                contentDescription = null,
                tint = StitchTextMuted,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}
