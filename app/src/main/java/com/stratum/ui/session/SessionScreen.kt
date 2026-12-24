package com.stratum.ui.session

import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.sp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.stratum.StratumApp
import com.stratum.data.db.StratumDatabase
import com.stratum.data.model.SessionEntity
import com.stratum.data.repository.SessionRepository
import com.stratum.export.ExportManager
import com.stratum.sync.SyncManager
import com.stratum.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Composable
fun SessionScreen(onInspect: () -> Unit) {
    val context = LocalContext.current
    val app = StratumApp.instance
    val db = remember { StratumDatabase.getInstance(app, app.deviceId) }
    val repository = remember(db) { SessionRepository(db.sessionDao()) }
    val exportManager = remember { ExportManager(context) }
    val syncManager = remember { SyncManager.getInstance(context) }
    val scope = rememberCoroutineScope()
    val dateFormat = remember { SimpleDateFormat("MMM d, yyyy  ·  HH:mm", Locale.US) }

    val sessions by remember(repository) { repository.getAllSessions() }.collectAsState(initial = null)
    var isExporting by remember { mutableStateOf(false) }
    var isDeleting by remember { mutableStateOf(false) }
    val canEdit = !isExporting && !isDeleting
    var ending by remember { mutableStateOf<SessionEntity?>(null) }

    fun export(session: SessionEntity, pdf: Boolean, upload: Boolean = false) {
        isExporting = true
        scope.launch {
            try {
                val corrections = db.correctionDao().getCorrectionsBySessionId(session.id)
                val messages = com.stratum.chat.ChatManager.getInstance(context).messages.value
                val result = if (pdf) exportManager.exportPdf(session, corrections, messages)
                    else exportManager.exportCsv(session, corrections, messages)
                val file = result.getOrThrow()
                db.sessionDao().markAsExported(session.id)
                val notice = if (upload) {
                    exportManager.uploadReportToGateway(file, syncManager.localTransport).fold(
                        { "Uploaded ${it.filename}" }, { "Saved ${file.name} locally. Upload failed · ${it.message}" })
                } else {
                    exportManager.shareFile(file)
                    "Saved ${file.name}"
                }
                Toast.makeText(context, notice, Toast.LENGTH_LONG).show()
            } catch (error: Exception) {
                Toast.makeText(context, "Export failed · ${error.message}", Toast.LENGTH_LONG).show()
            } finally {
                isExporting = false
            }
        }
    }

    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }

    fun newSession() {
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
    }

    val records = sessions
    val active = records?.firstOrNull { it.endTime == null }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = Gutter, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)) {
        item {
            InspectionBanner(active, onInspect)
            Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Sessions", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = ::newSession, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                    Text(" New session", style = MaterialTheme.typography.labelMedium)
                }
            }
            if (isExporting) Loading("Preparing report…")
            if (isDeleting) Loading("Deleting session…")
        }
        when {
            records == null -> item { Loading("Loading sessions…") }
            records.isEmpty() -> item {
                EmptyState("No sessions yet", "Your first photo starts a session.")
            }
            else -> items(records, key = { it.id }) { session ->
                val open = session.id == selectedId
                Column(Modifier.fillMaxWidth().darkRow(open)) {
                    Row(Modifier.fillMaxWidth().clickable(onClickLabel = if (open) "Hide details" else "Session actions") {
                        selectedId = if (open) null else session.id
                    }.padding(horizontal = 14.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RowSymbol(Icons.Outlined.FolderOpen, if (session.endTime == null) Action else Signal)
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(dateFormat.format(Date(session.startTime)), style = MaterialTheme.typography.titleSmall)
                            Detail("${countLabel(session.imageCount, "image")}  ·  ${countLabel(session.detectionCount, "finding")}")
                        }
                        if (session.endTime == null) Detail("Active", color = Success)
                        else if (session.exported) Detail("Exported")
                        ExpandArrow(open, Modifier.padding(start = 4.dp))
                    }
                    Reveal(open) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = Gutter).padding(bottom = Gap),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Detail("${session.workerId}  ·  ${session.id.take(8)}  ·  ${countLabel(session.correctionCount, "correction")}")
                            if (session.exported && session.endTime == null) Detail("Exported")
                            session.endTime?.let { Detail("Closed ${dateFormat.format(Date(it))}") }
                            if (session.latitude != null && session.longitude != null)
                                Detail("GPS %.4f, %.4f".format(session.latitude, session.longitude))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Secondary("Share PDF", Modifier.weight(1f), enabled = canEdit) { export(session, true) }
                                Secondary("Share CSV", Modifier.weight(1f), enabled = canEdit) { export(session, false) }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                TextButton(enabled = canEdit, onClick = { export(session, true, upload = true) }) {
                                    Text("Upload PDF")
                                }
                                TextButton(enabled = canEdit, onClick = { ending = session },
                                    colors = ButtonDefaults.textButtonColors(contentColor = Danger)) {
                                    Text(if (session.endTime == null) "End session" else "Delete session")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    ending?.let { session ->
        ConfirmAction(
            title = "Delete this session?",
            detail = "${dateFormat.format(Date(session.startTime))}  ·  ${session.id.take(8)}\n\n" +
                "This permanently deletes the session and its corrections from this device. Exported reports are kept.",
            action = "Delete", onDismiss = { ending = null }
        ) {
            ending = null
            isDeleting = true
            scope.launch {
                try {
                    repository.endSession(session.id)
                    selectedId = null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Toast.makeText(context, "Couldn’t delete session. Try again.", Toast.LENGTH_LONG).show()
                } finally {
                    isDeleting = false
                }
            }
        }
    }
}

@Composable
private fun InspectionBanner(active: SessionEntity?, inspect: () -> Unit) {
    val touches = remember { MutableInteractionSource() }
    Row(Modifier.fillMaxWidth().pressScale(touches).inspectionPanel()
        .drawWithCache {
            val light = Brush.radialGradient(
                listOf(Signal.copy(alpha = .16f), Color.Transparent),
                center = Offset(size.width * .82f, size.height * .46f), radius = size.height * .72f
            )
            val pitch = 13.dp.toPx()
            val grid = Path().apply {
                var x = size.width - pitch
                while (x > size.width * .6f) {
                    var y = pitch
                    while (y < size.height - pitch / 2) {
                        moveTo(x, y)
                        lineTo(x + 1.dp.toPx(), y)
                        y += pitch
                    }
                    x -= pitch
                }
            }
            onDrawBehind {
                drawRect(light)
                drawPath(grid, Signal.copy(alpha = .22f), style = Stroke(1.dp.toPx()))
            }
        }
        .clickable(interactionSource = touches, indication = LocalIndication.current,
            onClickLabel = "Open camera", onClick = inspect)
        .padding(start = 20.dp, top = 22.dp, end = 12.dp, bottom = 22.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(if (active == null) "ON THIS DEVICE" else "CURRENT SESSION",
                style = MaterialTheme.typography.labelSmall, color = Signal)
            Text(if (active == null) "New inspection" else countLabel(active.imageCount, "image"),
                Modifier.padding(top = 5.dp), color = Ink,
                style = MaterialTheme.typography.headlineMedium.copy(fontSize = 25.sp))
            Spacer(Modifier.height(24.dp))
            Row(Modifier.background(Action, CircleShape).heightIn(min = Touch).padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Text(if (active == null) "Open camera" else "Continue", style = MaterialTheme.typography.labelLarge, color = Workspace)
                Icon(Icons.Outlined.NorthEast, null, Modifier.size(18.dp), tint = Workspace)
            }
        }
        ScanMark(Modifier.fillMaxWidth(.29f).aspectRatio(1f))
    }
}

// A viewfinder around Stratum's three inspection layers.
@Composable
private fun ScanMark(modifier: Modifier) {
    Canvas(modifier) {
        val u = size.minDimension / 100f
        val edges = listOf(Action, Signal, Violet)
        for (i in 2 downTo 0) {
            val edge = edges[i]
            val y = (32 + i * 15) * u
            val layer = Path().apply {
                moveTo(12*u, y); lineTo(50*u, y-17*u); lineTo(88*u, y)
                lineTo(50*u, y+17*u); close()
            }
            drawPath(layer, Brush.linearGradient(
                listOf(edge, edge.copy(alpha = .22f).compositeOver(Field), Field),
                Offset(32*u, y-14*u), Offset(56*u, y+24*u)))
            drawPath(layer, edge, style = Stroke(1.35f*u))
        }
        for (x in listOf(1,-1)) for (y in listOf(1,-1)) {
            val corner = Offset((50 + x*43)*u, (48 + y*40)*u)
            drawLine(Signal, corner, corner - Offset(13*u*x, 0f), 1.7f*u)
            drawLine(Signal, corner, corner - Offset(0f, 13*u*y), 1.7f*u)
        }
    }
}
