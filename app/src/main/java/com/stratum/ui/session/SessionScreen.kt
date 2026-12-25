package com.stratum.ui.session

import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import com.stratum.navigation.Routes
import com.stratum.transport.ConnectivityState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.shape.CircleShape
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
fun SessionScreen(onInspect: () -> Unit, onSync: () -> Unit, team: @Composable () -> Unit) {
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

    val list = rememberLazyListState()
    OnTabReselected(Routes.HOME) { list.animateScrollToItem(0) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val records = remember(sessions, query) {
        if (query.isBlank()) sessions else sessions?.filter { row ->
            listOfNotNull(row.workerId, row.id, row.locationName, row.notes,
                dateFormat.format(Date(row.startTime)), if (row.endTime == null) "Active" else "Closed",
                if (row.exported) "Exported" else null).any { it.contains(query.trim(), ignoreCase = true) }
        }
    }
    val pending by syncManager.pendingQueueCount.collectAsState()
    val network by syncManager.connectivityState.collectAsState()
    val connection = when (network) {
        ConnectivityState.CONNECTED -> "Connected"
        ConnectivityState.LIMITED_CONNECTIVITY -> "Limited"
        ConnectivityState.OFFLINE -> "Offline"
    }
    val newButton: @Composable () -> Unit = {
        TextButton(onClick = ::newSession, enabled = canEdit) {
            Icon(Icons.Outlined.Add, null, Modifier.size(17.dp))
            Text(" New session", style = MaterialTheme.typography.labelMedium)
        }
    }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), state = list, flingBehavior = smoothFling(),
        contentPadding = PaddingValues(start = Gutter, top = 4.dp, end = Gutter, bottom = Gap),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item("heading") {
            PageHeading("Stratum", "Field Inspection") {
                RoundTool(if (searching) Icons.Outlined.Close else Icons.Outlined.Search,
                    if (searching) "Close search" else "Search sessions") {
                    searching = !searching
                    query = ""
                }
            }
            Spacer(Modifier.height(21.dp))
            if (searching) {
                val focus = remember { FocusRequester() }
                Entry("Search sessions", query, Modifier.focusRequester(focus)) { query = it }
                LaunchedEffect(Unit) { focus.requestFocus() }
            } else {
                team()
                Spacer(Modifier.height(21.dp))
                InspectionBanner(onInspect)
            }
            if (isExporting) Loading("Preparing report…")
            if (isDeleting) Loading("Deleting session…")
        }
        when {
            records == null -> item { Loading("Loading sessions…") }
            records.isEmpty() -> item("empty") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Detail(if (query.isBlank()) "No sessions yet" else "No matching sessions", Modifier.weight(1f))
                    if (!searching) newButton()
                }
            }
            else -> items(records, key = { it.id }) { session ->
                val open = session.id == selectedId
                Column(Modifier.fillMaxWidth().scrollEntry(list, session.id).darkRow(open)) {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp)
                        .heightIn(min = Touch), verticalAlignment = Alignment.CenterVertically) {
                        Detail(when {
                            session.endTime == null -> "Active Session"
                            session.exported -> "Exported Session"
                            else -> "Closed Session"
                        }, Modifier.weight(1f))
                        if (records.first().id == session.id && !searching) newButton()
                    }
                    Row(Modifier.fillMaxWidth().clickable(onClickLabel = if (open) "Hide details" else "Session actions") {
                        selectedId = if (open) null else session.id
                    }.padding(horizontal = 16.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(dateFormat.format(Date(session.startTime)), style = MaterialTheme.typography.titleMedium)
                            Detail("${countLabel(session.imageCount, "image")}  ·  ${countLabel(session.detectionCount, "finding")}")
                        }
                        ExpandArrow(open)
                    }
                    Reveal(open, onRevealed = { list.revealActions(session.id) }) {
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
        if (!searching) item("gateway") {
            Column(Modifier.fillMaxWidth().scrollEntry(list, "gateway").inspectionPanel()
                .clickable(onClick = onSync).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Local Gateway", style = MaterialTheme.typography.titleMedium)
                Detail(if (pending > 0) "$pending queued  ·  $connection" else "$connection  ·  Nothing queued")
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
private fun InspectionBanner(inspect: () -> Unit) {
    val touches = remember { MutableInteractionSource() }
    Column(Modifier.fillMaxWidth().heightIn(min = 154.dp).pressScale(touches).inspectionPanel()
        .clickable(interactionSource = touches, indication = LocalIndication.current,
            onClickLabel = "Open camera", onClick = inspect)
        .padding(16.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Text("Start Inspection", style = MaterialTheme.typography.titleLarge)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.background(Selection, CircleShape).padding(horizontal = 10.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(15.dp), tint = Signal)
                Text("Quick Scan", color = Signal, style = MaterialTheme.typography.labelSmall)
            }
            Spacer(Modifier.weight(1f))
            Box(Modifier.size(36.dp).background(Raised, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.PhotoCamera, null, Modifier.size(19.dp))
            }
        }
    }
}
