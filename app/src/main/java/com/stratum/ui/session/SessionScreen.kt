package com.stratum.ui.session

import android.widget.Toast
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stratum.StratumApp
import com.stratum.data.db.StratumDatabase
import com.stratum.data.model.SessionEntity
import com.stratum.export.ExportManager
import com.stratum.sync.SyncManager
import com.stratum.transport.ConnectivityState
import com.stratum.ui.theme.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = StratumApp.instance
    val db = remember { StratumDatabase.getInstance(app, app.deviceId) }
    val exportManager = remember { ExportManager(context) }
    val syncManager = remember { SyncManager.getInstance(context) }
    val connectivityState by syncManager.connectivityState.collectAsState()
    val scope = rememberCoroutineScope()
    val dateFormat = remember { SimpleDateFormat("MMM dd, yyyy HH:mm", Locale.US) }

    val sessions by db.sessionDao().getAllSessions().collectAsState(initial = emptyList())
    var isExporting by remember { mutableStateOf(false) }

    fun uploadSessionPdfToGateway(session: SessionEntity) {
        isExporting = true
        scope.launch {
            val corrections = db.correctionDao().getCorrectionsBySessionId(session.id)
            val chatMessages = com.stratum.chat.ChatManager.getInstance(context).messages.value
            val pdfResult = exportManager.exportPdf(session, corrections, chatMessages)
            pdfResult.onSuccess { file ->
                db.sessionDao().markAsExported(session.id)
                val upload = exportManager.uploadReportToGateway(file, syncManager.localTransport)
                upload.onSuccess { info ->
                    Toast.makeText(context, "PDF uploaded to Wi-Fi Gateway (${info.filename})", Toast.LENGTH_LONG).show()
                }.onFailure { err ->
                    Toast.makeText(context, "Saved locally (${file.name}); gateway offline: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }.onFailure { e ->
                Toast.makeText(context, "Export failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
            isExporting = false
        }
    }

    Scaffold(
        containerColor = NeutralBg,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            "Inspection sessions",
                            fontWeight = FontWeight.Medium,
                            style = MaterialTheme.typography.titleMedium,
                            color = NeutralText
                        )
                        Text(
                            if (connectivityState == ConnectivityState.CONNECTED) {
                                "Wi-Fi Gateway: connected • Encrypted local DB"
                            } else {
                                "Offline mode • Saved locally (SQLCipher)"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = NeutralMuted
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.size(AppTokens.TargetSecondary)
                    ) {
                        Icon(Icons.Outlined.ArrowBack, "Back", tint = NeutralText)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = NeutralCard
                )
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    scope.launch(Dispatchers.IO) {
                        val locTracker = com.stratum.location.LocationTracker.getInstance(context)
                        locTracker.refreshLocation()
                        val loc = locTracker.currentSnapshot()
                        val session = SessionEntity(
                            workerId = app.workerId,
                            startTime = System.currentTimeMillis(),
                            latitude = loc.latitude,
                            longitude = loc.longitude,
                            locationName = loc.formattedCoords()?.let { "GPS $it" }
                        )
                        db.sessionDao().insert(session)
                    }
                },
                containerColor = SuccessGreen,
                contentColor = NeutralBg,
                shape = AppTokens.ShapePill,
                modifier = Modifier.height(AppTokens.TargetPrimary)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = AppTokens.Spacing16),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Outlined.Add, "New session", modifier = Modifier.size(20.dp), tint = NeutralBg)
                    Spacer(Modifier.width(AppTokens.Spacing8))
                    Text("New session", fontWeight = FontWeight.Medium, color = NeutralBg)
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // Explanation Banner
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = AppTokens.Spacing16, vertical = AppTokens.Spacing12),
                color = NeutralCard,
                shape = AppTokens.ShapeCard,
                border = BorderStroke(1.dp, NeutralBorder)
            ) {
                Row(
                    modifier = Modifier.padding(AppTokens.Spacing12),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Outlined.Info,
                        contentDescription = null,
                        tint = NeutralMuted,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(AppTokens.Spacing8))
                    Text(
                        "Every inspection auto-logs images, AI detections, and human verifications into an encrypted local session. Export as PDF/CSV or upload to the local Wi-Fi gateway.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = NeutralMuted,
                        lineHeight = 20.sp
                    )
                }
            }

            if (sessions.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(AppTokens.Spacing24),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        color = NeutralCard,
                        shape = AppTokens.ShapeCard,
                        border = BorderStroke(1.dp, NeutralBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(AppTokens.Spacing24)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .background(NeutralBg, AppTokens.ShapePill),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Outlined.Assessment,
                                    null,
                                    modifier = Modifier.size(28.dp),
                                    tint = NeutralMuted
                                )
                            }
                            Spacer(Modifier.height(AppTokens.Spacing16))
                            Text(
                                "No inspection sessions",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium,
                                color = NeutralText
                            )
                            Spacer(Modifier.height(AppTokens.Spacing8))
                            Text(
                                "Start an inspection in camera mode or tap '+ New session' to begin tracking defect observations.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = NeutralMuted,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = AppTokens.Spacing16,
                        end = AppTokens.Spacing16,
                        top = AppTokens.Spacing8,
                        bottom = 88.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(AppTokens.Spacing12)
                ) {
                    items(sessions, key = { it.id }) { session ->
                        SessionCard(
                            session = session,
                            dateFormat = dateFormat,
                            isExporting = isExporting,
                            onExportPdf = {
                                isExporting = true
                                scope.launch {
                                    val corrections = db.correctionDao().getCorrectionsBySessionId(session.id)
                                    val chatMessages = com.stratum.chat.ChatManager.getInstance(context).messages.value
                                    val result = exportManager.exportPdf(session, corrections, chatMessages)
                                    result.onSuccess { file ->
                                        db.sessionDao().markAsExported(session.id)
                                        Toast.makeText(context, "PDF saved: ${file.name}", Toast.LENGTH_LONG).show()
                                        exportManager.shareFile(file)
                                    }.onFailure { e ->
                                        Toast.makeText(context, "Export failed: ${e.message}", Toast.LENGTH_LONG).show()
                                    }
                                    isExporting = false
                                }
                            },
                            onExportCsv = {
                                isExporting = true
                                scope.launch {
                                    val corrections = db.correctionDao().getCorrectionsBySessionId(session.id)
                                    val chatMessages = com.stratum.chat.ChatManager.getInstance(context).messages.value
                                    val result = exportManager.exportCsv(session, corrections, chatMessages)
                                    result.onSuccess { file ->
                                        db.sessionDao().markAsExported(session.id)
                                        Toast.makeText(context, "CSV saved: ${file.name}", Toast.LENGTH_LONG).show()
                                        exportManager.shareFile(file)
                                    }.onFailure { e ->
                                        Toast.makeText(context, "Export failed: ${e.message}", Toast.LENGTH_LONG).show()
                                    }
                                    isExporting = false
                                }
                            },
                            onUploadGateway = { uploadSessionPdfToGateway(session) },
                            onEndSession = {
                                scope.launch(Dispatchers.IO) {
                                    db.sessionDao().getSessionById(session.id)?.let {
                                        db.sessionDao().update(it.copy(endTime = System.currentTimeMillis()))
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionCard(
    session: SessionEntity,
    dateFormat: SimpleDateFormat,
    isExporting: Boolean,
    onExportPdf: () -> Unit,
    onExportCsv: () -> Unit,
    onUploadGateway: () -> Unit,
    onEndSession: () -> Unit
) {
    val isActive = session.endTime == null

    Surface(
        color = NeutralCard,
        shape = AppTokens.ShapeCard,
        border = BorderStroke(1.dp, if (isActive) SuccessGreen else NeutralBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(AppTokens.Spacing16)) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        dateFormat.format(Date(session.startTime)),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        color = NeutralText
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "Inspector: ${session.workerId}",
                        style = MaterialTheme.typography.labelSmall,
                        color = NeutralMuted
                    )
                }
                if (isActive) {
                    StatusBadge(status = DefectBadgeStatus.CONFIRMED, label = "Active")
                } else if (session.exported) {
                    StatusBadge(status = DefectBadgeStatus.CONFIRMED, label = "Exported")
                } else {
                    StatusBadge(status = DefectBadgeStatus.REJECTED, label = "Completed")
                }
            }

            Spacer(Modifier.height(AppTokens.Spacing12))

            // Stats grid
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(AppTokens.Spacing8)
            ) {
                StatItem(
                    modifier = Modifier.weight(1f),
                    label = "Images",
                    value = session.imageCount.toString(),
                    icon = Icons.Outlined.Image
                )
                StatItem(
                    modifier = Modifier.weight(1f),
                    label = "Detections",
                    value = session.detectionCount.toString(),
                    icon = Icons.Outlined.Search
                )
                StatItem(
                    modifier = Modifier.weight(1f),
                    label = "Corrections",
                    value = session.correctionCount.toString(),
                    icon = Icons.Outlined.Edit
                )
            }

            // Location
            if (session.latitude != null && session.longitude != null) {
                Spacer(Modifier.height(AppTokens.Spacing8))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Outlined.LocationOn,
                        contentDescription = null,
                        tint = NeutralMuted,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "GPS: %.4f, %.4f".format(session.latitude, session.longitude),
                        style = MaterialTheme.typography.labelSmall,
                        color = NeutralMuted
                    )
                }
            }

            Spacer(Modifier.height(AppTokens.Spacing12))
            Divider(color = NeutralBorder)
            Spacer(Modifier.height(AppTokens.Spacing12))

            // Actions - Single-tap reachable export summary actions (52dp gloved target)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(AppTokens.TargetMinGap)
            ) {
                if (isActive) {
                    OutlinedButton(
                        onClick = onEndSession,
                        modifier = Modifier
                            .weight(1f)
                            .height(AppTokens.TargetPrimary),
                        shape = AppTokens.ShapePill,
                        border = BorderStroke(1.dp, DangerRed),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = DangerRed),
                        contentPadding = PaddingValues(horizontal = AppTokens.Spacing8, vertical = 2.dp)
                    ) {
                        Icon(Icons.Outlined.Stop, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("End", fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium)
                    }
                }

                Button(
                    onClick = onExportPdf,
                    modifier = Modifier
                        .weight(1.2f)
                        .height(AppTokens.TargetPrimary),
                    enabled = !isExporting,
                    shape = AppTokens.ShapePill,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = SuccessGreen,
                        contentColor = NeutralBg
                    ),
                    contentPadding = PaddingValues(horizontal = AppTokens.Spacing8, vertical = 2.dp)
                ) {
                    Icon(Icons.Outlined.PictureAsPdf, null, modifier = Modifier.size(16.dp), tint = NeutralBg)
                    Spacer(Modifier.width(4.dp))
                    Text("PDF", fontWeight = FontWeight.Medium, color = NeutralBg, style = MaterialTheme.typography.bodyMedium)
                }

                OutlinedButton(
                    onClick = onExportCsv,
                    modifier = Modifier
                        .weight(1.1f)
                        .height(AppTokens.TargetPrimary),
                    enabled = !isExporting,
                    shape = AppTokens.ShapePill,
                    border = BorderStroke(1.dp, NeutralBorder),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = NeutralText),
                    contentPadding = PaddingValues(horizontal = AppTokens.Spacing8, vertical = 2.dp)
                ) {
                    Icon(Icons.Outlined.TableChart, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("CSV", fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium)
                }

                OutlinedButton(
                    onClick = onUploadGateway,
                    modifier = Modifier
                        .weight(1.2f)
                        .height(AppTokens.TargetPrimary),
                    enabled = !isExporting,
                    shape = AppTokens.ShapePill,
                    border = BorderStroke(1.dp, NeutralBorder),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = NeutralText),
                    contentPadding = PaddingValues(horizontal = AppTokens.Spacing8, vertical = 2.dp)
                ) {
                    Icon(Icons.Outlined.Wifi, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Sync GW", fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun StatItem(
    modifier: Modifier = Modifier,
    label: String,
    value: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector
) {
    Surface(
        modifier = modifier,
        color = NeutralBg,
        shape = AppTokens.ShapeCard,
        border = BorderStroke(1.dp, NeutralBorder)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(vertical = AppTokens.Spacing8, horizontal = 4.dp)
        ) {
            Icon(icon, null, modifier = Modifier.size(18.dp), tint = NeutralMuted)
            Spacer(Modifier.height(4.dp))
            Text(value, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.titleMedium, color = NeutralText)
            Text(label, style = MaterialTheme.typography.labelSmall, color = NeutralMuted)
        }
    }
}
