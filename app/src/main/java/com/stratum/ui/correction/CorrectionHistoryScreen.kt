package com.stratum.ui.correction

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stratum.StratumApp
import com.stratum.data.db.StratumDatabase
import com.stratum.data.model.CorrectionEntity
import com.stratum.ui.components.StratumBottomNav
import com.stratum.ui.components.NavTab
import com.stratum.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Stitch Logs / Correction History Screen — High-Contrast Minimal Swiss Log View
 */
@Composable
fun CorrectionHistoryScreen(
    onBack: () -> Unit,
    onNavigateToTraining: () -> Unit,
    onNavigateToHome: () -> Unit = onBack,
    onNavigateToCamera: () -> Unit = {},
    onNavigateToSync: () -> Unit = {},
    onNavigateToChat: () -> Unit = {}
) {
    val app = StratumApp.instance
    val db = remember { StratumDatabase.getInstance(app, app.deviceId) }
    val corrections by db.correctionDao().getAllCorrections().collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    val dateFormat = remember { SimpleDateFormat("MMM dd, HH:mm", Locale.US) }

    var selectedFilter by remember { mutableStateOf("ALL") }
    val unusedCount = corrections.count { !it.usedInTraining }

    val filteredCorrections = when (selectedFilter) {
        "PENDING" -> corrections.filter { !it.usedInTraining }
        "FP" -> corrections.filter { it.correctionType == "FP" }
        "FN" -> corrections.filter { it.correctionType == "FN" || it.correctionType == "ADJUST" }
        else -> corrections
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
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Outlined.ArrowBack, contentDescription = "Back", tint = StitchWhite, modifier = Modifier.size(20.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "CORRECTION LOGS",
                                color = StitchWhite,
                                fontFamily = AppTokens.FontSans,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Black,
                                letterSpacing = 2.sp
                            )
                        }

                        Surface(
                            color = StitchPanel,
                            border = BorderStroke(1.dp, StitchBorderLight)
                        ) {
                            Text(
                                text = "${corrections.size} TOTAL",
                                color = StitchTextMuted,
                                fontFamily = AppTokens.FontMono,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }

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
                currentTab = NavTab.LOGS,
                onTabSelected = { tab ->
                    when (tab) {
                        NavTab.HOME -> onNavigateToHome()
                        NavTab.INSPECT -> onNavigateToCamera()
                        NavTab.LOGS -> { /* already here */ }
                        NavTab.CHAT -> onNavigateToChat()
                        NavTab.ADAPT -> onNavigateToTraining()
                        NavTab.MESH -> onNavigateToSync()
                    }
                },
                logsBadgeCount = unusedCount
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(StitchBlack)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Buffer Summary Card
            Surface(
                color = StitchSurfaceSubtle,
                border = BorderStroke(1.dp, StitchBorderLight),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "LOCAL TRAINING BUFFER",
                                color = StitchTextMuted,
                                fontFamily = AppTokens.FontMono,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "$unusedCount / 20 Staged Corrections",
                                color = StitchWhite,
                                fontFamily = AppTokens.FontSans,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        if (unusedCount > 0) {
                            Button(
                                onClick = onNavigateToTraining,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = StitchWhite,
                                    contentColor = StitchBlack
                                ),
                                shape = AppTokens.ShapeButton,
                                modifier = Modifier.height(36.dp)
                            ) {
                                Text("ADAPT", fontFamily = AppTokens.FontMono, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    // Progress bar
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .background(Color(0xFF161616))
                    ) {
                        val fraction = (unusedCount / 20f).coerceIn(0f, 1f)
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(fraction)
                                .background(StitchWhite)
                        )
                    }
                }
            }

            // Filter Chips Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf("ALL", "PENDING", "FP", "FN").forEach { filter ->
                    val isSelected = selectedFilter == filter
                    Surface(
                        color = if (isSelected) StitchWhite else StitchPanel,
                        border = BorderStroke(1.dp, if (isSelected) StitchWhite else StitchBorderLight),
                        shape = AppTokens.ShapeButton,
                        modifier = Modifier
                            .weight(1f)
                            .clickable { selectedFilter = filter }
                    ) {
                        Text(
                            text = filter,
                            color = if (isSelected) StitchBlack else StitchTextMuted,
                            fontFamily = AppTokens.FontMono,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.5.sp,
                            modifier = Modifier.padding(vertical = 7.dp),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                }
            }

            // Corrections Log List
            if (filteredCorrections.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .border(BorderStroke(1.dp, StitchBorderLight))
                        .background(StitchSurfaceSubtle),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Outlined.Checklist, null, tint = StitchTextMuted, modifier = Modifier.size(36.dp))
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "NO CORRECTIONS FOUND",
                            color = StitchTextMuted,
                            fontFamily = AppTokens.FontMono,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filteredCorrections, key = { it.id }) { correction ->
                        Surface(
                            color = StitchSurfaceSubtle,
                            border = BorderStroke(1.dp, StitchBorderLight),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Surface(
                                            color = when (correction.correctionType) {
                                                "FP" -> StitchPanelElevated
                                                "FN" -> StitchWhite
                                                else -> StitchPanelElevated
                                            },
                                            border = BorderStroke(1.dp, if (correction.correctionType == "FN") StitchWhite else StitchBorderLight)
                                        ) {
                                            Text(
                                                text = when (correction.correctionType) {
                                                    "FP" -> "FALSE POSITIVE"
                                                    "FN" -> "MISSED DEFECT"
                                                    "RECLASSIFY" -> "RECLASSIFIED"
                                                    else -> "BOUNDS ADJUST"
                                                },
                                                color = if (correction.correctionType == "FN") StitchBlack else StitchWhite,
                                                fontFamily = AppTokens.FontMono,
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold,
                                                letterSpacing = 0.5.sp,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }

                                        Spacer(Modifier.width(8.dp))

                                        if (correction.usedInTraining) {
                                            Text(
                                                text = "ADAPTED",
                                                color = StitchEmerald,
                                                fontFamily = AppTokens.FontMono,
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        } else {
                                            Text(
                                                text = "STAGED",
                                                color = StitchAmber,
                                                fontFamily = AppTokens.FontMono,
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }

                                    Spacer(Modifier.height(6.dp))

                                    Text(
                                        text = correction.correctedClass ?: correction.originalClass,
                                        color = StitchWhite,
                                        fontFamily = AppTokens.FontSans,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )

                                    Spacer(Modifier.height(2.dp))

                                    val metaLoc = if (correction.latitude != null && correction.longitude != null) {
                                        String.format(Locale.US, "GPS %.4f, %.4f", correction.latitude, correction.longitude)
                                    } else {
                                        "Session ${correction.sessionId.take(8)}"
                                    }
                                    Text(
                                        text = "${dateFormat.format(Date(correction.timestamp))} • $metaLoc",
                                        color = StitchTextMuted,
                                        fontFamily = AppTokens.FontMono,
                                        fontSize = 10.sp
                                    )
                                }

                                IconButton(
                                    onClick = {
                                        scope.launch(Dispatchers.IO) {
                                            db.correctionDao().deleteCorrectionById(correction.id)
                                        }
                                    },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Outlined.Delete, contentDescription = "Delete", tint = StitchTextMuted, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
