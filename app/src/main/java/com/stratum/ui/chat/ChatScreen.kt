package com.stratum.ui.chat

import android.os.Build
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.accompanist.permissions.*
import com.stratum.alert.AlertManager
import com.stratum.audio.VoicePlayer
import com.stratum.audio.VoiceRecorder
import com.stratum.chat.ChatManager
import com.stratum.chat.ChatMessage
import com.stratum.data.db.StratumDatabase
import com.stratum.sync.SyncManager
import com.stratum.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

@OptIn(ExperimentalPermissionsApi::class, ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(onInspect: () -> Unit) {
    val context = LocalContext.current
    val chatManager = remember { ChatManager.getInstance(context) }
    val syncManager = remember { SyncManager.getInstance(context) }
    val alertManager = remember { AlertManager.getInstance(context) }
    val voiceRecorder = remember { VoiceRecorder(context) }
    val voicePlayer = remember { VoicePlayer() }

    val messages by chatManager.messages.collectAsState()
    val connectedDevices by syncManager.connectedDevices.collectAsState()
    val connectivityState by syncManager.connectivityState.collectAsState()
    val pendingQueueCount by syncManager.pendingQueueCount.collectAsState()
    val playingMessageId by voicePlayer.playingMessageId.collectAsState()
    val isGatewayConnected = connectivityState == com.stratum.transport.ConnectivityState.CONNECTED
    val selfDeviceId = remember { com.stratum.StratumApp.instance.deviceId }
    val remoteDevices = remember(connectedDevices, selfDeviceId) {
        connectedDevices.filter { it.deviceId != selfDeviceId }
    }

    var selectedRecipientId by remember { mutableStateOf(ChatManager.BROADCAST_RECIPIENT) }
    var selectedRecipientLabel by remember { mutableStateOf("All devices") }
    var inputText by remember { mutableStateOf("") }
    var attachedDefect by remember { mutableStateOf<String?>(null) }
    var isRecording by remember { mutableStateOf(false) }
    var recordingDuration by remember { mutableIntStateOf(0) }
    var liveTranscript by remember { mutableStateOf("") }
    var showDangerBroadcastDialog by remember { mutableStateOf(false) }
    var showDeleteAllDialog by remember { mutableStateOf(false) }

    val recordAudioPermission = rememberPermissionState(android.Manifest.permission.RECORD_AUDIO)
    val postNotificationPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        rememberPermissionState(android.Manifest.permission.POST_NOTIFICATIONS)
    } else null

    val listState = rememberLazyListState()
    val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.US) }
    var pickingRecipient by remember { mutableStateOf(false) }
    var pickingReference by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<ChatMessage?>(null) }
    var recordingError by remember { mutableStateOf<String?>(null) }
    // Detect soft keyboard status
    val isImeOpen = WindowInsets.isImeVisible

    // Wire speech recognition live updates & start local Wi-Fi gateway sync
    LaunchedEffect(Unit) {
        voiceRecorder.onTranscriptUpdated = { text ->
            liveTranscript = text
        }
        syncManager.startSync()
    }

    // Clean up on leave
    DisposableEffect(Unit) {
        onDispose {
            voiceRecorder.cancelRecording()
            voicePlayer.stop()
        }
    }

    // Recording timer tick
    LaunchedEffect(isRecording) {
        if (isRecording) {
            recordingDuration = 0
            while (isRecording) {
                delay(1000)
                recordingDuration = voiceRecorder.getElapsedSeconds()
            }
        }
    }

    // Auto-scroll on new messages or when keyboard appears
    LaunchedEffect(messages.size, isImeOpen) {
        if (messages.isNotEmpty()) {
            delay(100)
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    Column(Modifier.fillMaxSize()) {
        WorkspaceHeader("Team chat", subtitle = when {
            pendingQueueCount > 0 -> "$pendingQueueCount queued"
            !isGatewayConnected -> "Offline"
            else -> null
        }) {
            if (messages.isNotEmpty()) ToolIcon(Icons.Outlined.DeleteSweep, "Clear chat", { showDeleteAllDialog = true })
            TextButton(colors = ButtonDefaults.textButtonColors(contentColor = Danger, containerColor = DangerFill),
                onClick = {
                    if (postNotificationPermission?.status?.isGranted == false) postNotificationPermission.launchPermissionRequest()
                    showDangerBroadcastDialog = true
                }) { Text("SOS") }
        }

        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState,
            contentPadding = PaddingValues(vertical = Gap, horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(Gap, if (messages.isEmpty()) Alignment.CenterVertically else Alignment.Bottom)) {
            if (messages.isEmpty()) item {
                BlankSlate(Icons.Outlined.ChatBubbleOutline, "No messages yet", "Messages sync when you reconnect.")
            }
            items(messages, key = { it.id }) { msg ->
                MessageRow(msg, timeFormat.format(Date(msg.timestamp)), playingMessageId == msg.id,
                    onDelete = { deleting = msg }, onInspect = onInspect,
                    onAcknowledge = {
                        chatManager.acknowledgeAlert(msg.id)
                        alertManager.dismissAlert()
                    }, onPlay = { voicePlayer.play(msg.id, msg.audioFilePath, msg.voiceDurationSec) })
            }
        }
        recordingError?.let { Notice(it, Tone.Urgent) { recordingError = null } }
        HorizontalDivider(color = Line)
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { pickingRecipient = true }, enabled = !isRecording, modifier = Modifier.weight(1f)) {
                    Text(selectedRecipientLabel, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(Icons.Outlined.ExpandMore, null)
                }
                if (!isRecording) ToolIcon(Icons.Outlined.AttachFile, "Attach defect", { pickingReference = true }, Steel)
            }
            attachedDefect?.let { reference ->
                Notice(reference, Tone.Info) { attachedDefect = null }
            }
            if (isRecording) {
                Text("Recording  ·  %02d:%02d".format(recordingDuration / 60, recordingDuration % 60),
                    color = Danger, style = MaterialTheme.typography.titleMedium)
                if (liveTranscript.isNotBlank()) Text(liveTranscript, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(Gap)) {
                    Secondary("Discard", Modifier.weight(1f)) {
                        voiceRecorder.cancelRecording()
                        isRecording = false
                    }
                    Primary("Send audio", Modifier.weight(1f)) {
                        val (audioFile, duration, transcript) = voiceRecorder.stopRecording()
                        isRecording = false
                        val finalTranscript = if (transcript.isNotBlank()) transcript
                        else if (liveTranscript.isNotBlank()) liveTranscript
                        else "Voice memo (${duration}s)"

                        chatManager.sendVoiceNote(
                            durationSec = duration,
                            transcript = finalTranscript,
                            audioFilePath = audioFile?.absolutePath,
                            defectReference = attachedDefect,
                            recipientId = selectedRecipientId
                        )
                        attachedDefect = null
                    }
                }
            } else {
                Row(Modifier.padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    ToolIcon(Icons.Outlined.Mic, "Record voice note", {
                        if (!recordAudioPermission.status.isGranted) recordAudioPermission.launchPermissionRequest()
                        else {
                            liveTranscript = ""
                            if (voiceRecorder.startRecording() == null) recordingError = "Could not start recording. Check microphone access."
                            else isRecording = true
                        }
                    }, Action)
                    OutlinedTextField(inputText, { inputText = it }, modifier = Modifier.weight(1f),
                        shape = MaterialTheme.shapes.large,
                        colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = Panel, unfocusedContainerColor = Panel,
                            unfocusedBorderColor = Line),
                        placeholder = { Text("Message") }, maxLines = 3)
                    Spacer(Modifier.width(8.dp))
                    FilledIconButton(onClick = {
                        chatManager.sendMessage(text = inputText.ifBlank { "Inspection reference" },
                            defectReference = attachedDefect, recipientId = selectedRecipientId)
                        inputText = ""
                        attachedDefect = null
                    }, modifier = Modifier.size(Touch), shape = androidx.compose.foundation.shape.CircleShape,
                        enabled = inputText.isNotBlank() || attachedDefect != null) {
                        Icon(Icons.AutoMirrored.Outlined.Send, "Send message")
                    }
                }
            }
        }
    }

    if (pickingRecipient) {
        val options = listOf(ChatManager.BROADCAST_RECIPIENT to "All devices") +
            remoteDevices.map { it.workerId to it.workerName.ifBlank { it.workerId } }
        Picker("Send to", { pickingRecipient = false }) {
            items(options) { (id, name) ->
                Choice(name, selectedRecipientId == id, Modifier.fillMaxWidth()) {
                    selectedRecipientId = id
                    selectedRecipientLabel = name
                    pickingRecipient = false
                }
            }
            if (remoteDevices.isEmpty()) item { Detail("Connect to a gateway with another device to send a private message.") }
        }
    }
    if (pickingReference) {
        val records by remember { StratumDatabase.getInstance(context).correctionDao().getAllCorrections() }
            .collectAsState(initial = null)
        val references = (messages.filterNot { it.isWorkerInDanger }.mapNotNull { it.defectReference } +
            records.orEmpty().map { "${it.correctedClass ?: it.originalClass} · ${it.id.take(8)}" }).distinct()
        Picker("Attach defect", { pickingReference = false }) {
            if (records == null) item { Loading("Loading references…") }
            else if (references.isEmpty()) item { Detail("Verify a finding or save a correction in Inspect to attach it here.") }
            items(references) { reference ->
                Choice(reference, reference == attachedDefect, Modifier.fillMaxWidth()) {
                    attachedDefect = reference
                    pickingReference = false
                }
            }
        }
    }
    deleting?.let { msg ->
        ConfirmAction("Delete message?", "Remove this message from the local chat.", "Delete", { deleting = null }) {
            if (playingMessageId == msg.id) voicePlayer.stop()
            chatManager.deleteMessage(msg.id)
            deleting = null
        }
    }
    if (showDeleteAllDialog) {
        ConfirmAction("Clear chat?", "Remove all local messages and voice notes permanently.", "Clear chat",
            { showDeleteAllDialog = false }) {
            voicePlayer.stop()
            chatManager.clearAllMessages()
            showDeleteAllDialog = false
        }
    }
    if (showDangerBroadcastDialog) {
        val locTracker = remember { com.stratum.location.LocationTracker.getInstance(context) }
        val initialLocation = remember {
            locTracker.refreshLocation()
            locTracker.currentSnapshot().formattedCoords()?.let { "GPS $it" } ?: ""
        }
        var distressLocation by remember { mutableStateOf(initialLocation) }
        var distressNotes by remember { mutableStateOf("Emergency assistance required at current position.") }
        val cancel = { showDangerBroadcastDialog = false }
        AlertDialog(onDismissRequest = cancel, title = {
            Text("Broadcast SOS", style = MaterialTheme.typography.titleLarge, color = Danger)
        }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Gap)) {
                Text(if (isGatewayConnected) "Alert all devices through the gateway."
                    else "Gateway offline. The alert will queue until reconnection.", color = Danger)
                Entry("Location or sector", distressLocation) { distressLocation = it }
                Entry("Details", distressNotes, lines = 4) { distressNotes = it }
            }
        }, confirmButton = {
            Primary("Send SOS", color = Danger) {
                if (postNotificationPermission?.status?.isGranted == false) {
                    postNotificationPermission.launchPermissionRequest()
                }
                val resolvedLocation = distressLocation.trim().ifBlank {
                    locTracker.currentSnapshot().formattedLabel("GPS unavailable")
                }
                val resolvedWorker = com.stratum.transport.GatewayConfig.getInstance(context)
                    .settings.value.workerDisplayName.ifBlank {
                        com.stratum.StratumApp.instance.workerId
                    }
                alertManager.broadcastWorkerInDangerAlert(
                    location = resolvedLocation,
                    workerName = resolvedWorker,
                    notes = distressNotes
                )
                showDangerBroadcastDialog = false
                android.widget.Toast.makeText(context, "SOS queued for broadcast", android.widget.Toast.LENGTH_LONG).show()
            }
        }, dismissButton = { TextButton(onClick = cancel) { Text("Cancel") } })
    }
}

@Composable
private fun Picker(title: String, close: () -> Unit, options: LazyListScope.() -> Unit) {
    DialogWindow(close) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp), content = options)
        TextButton(onClick = close, modifier = Modifier.align(Alignment.End)) { Text("Cancel") }
    }
}

@Composable
private fun DialogWindow(close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = close) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().padding(Gutter),
                verticalArrangement = Arrangement.spacedBy(Gap), content = content)
        }
    }
}

@Composable
private fun MessageRow(msg: ChatMessage, time: String, playing: Boolean, onDelete: () -> Unit,
    onInspect: () -> Unit, onAcknowledge: () -> Unit, onPlay: () -> Unit) {
    val urgent = msg.isAlert || msg.isWorkerInDanger
    val fill = when {
        urgent -> DangerFill
        msg.isMine -> Selection
        else -> Panel
    }
    val sender = if (msg.isMine) "You" else msg.senderName
    val reference = msg.defectReference?.takeIf { it.isNotBlank() }
    val repeatedReference = reference != null && msg.text.contains(reference.substringBefore(" · "), ignoreCase = true)
    Column(Modifier.fillMaxWidth().padding(start = if (msg.isMine && !urgent) 28.dp else 0.dp,
        end = if (!msg.isMine && !urgent) 28.dp else 0.dp)
        .background(fill, MaterialTheme.shapes.small).padding(start = 14.dp, end = 6.dp, bottom = Gap)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(sender + if (msg.isPrivate) "  ·  Private" else "",
                    style = MaterialTheme.typography.titleSmall, color = if (urgent) Danger else Ink)
                val delivery = msg.deliveryStatus.removePrefix("✓ ").removePrefix("⚠ ")
                Detail(listOfNotNull(time, if (msg.isMine) delivery else msg.distance).joinToString("  ·  "))
            }
            var options by remember { mutableStateOf(false) }
            Box {
                ToolIcon(Icons.Outlined.MoreHoriz, "Message options", { options = true }, Steel)
                DropdownMenu(options, { options = false }) {
                    if (repeatedReference) Detail(reference.orEmpty(), Modifier.padding(16.dp))
                    DropdownMenuItem(text = { Text("Delete message", color = Danger) },
                        onClick = { options = false; onDelete() })
                }
            }
        }
        if (msg.isVoiceNote) {
            val duration = if (msg.voiceDurationSec > 0)
                " · %d:%02d".format(msg.voiceDurationSec / 60, msg.voiceDurationSec % 60) else ""
            if (msg.audioFilePath.isNullOrBlank()) Detail("Audio unavailable$duration")
            else TextButton(onClick = onPlay) {
                Icon(if (playing) Icons.Outlined.Stop else Icons.Outlined.PlayArrow, null)
                Text(if (playing) "Stop playback" else "Play voice note$duration")
            }
        }
        Text(msg.text, Modifier.padding(end = 8.dp, top = 6.dp), style = MaterialTheme.typography.bodyMedium)
        reference?.let {
            if (!repeatedReference) Detail(it, Modifier.padding(top = 8.dp))
            if (!msg.isMine && !urgent) TextButton(onClick = onInspect) { Text("Open inspection") }
        }
        if (urgent) {
            if (msg.isAcknowledged) {
                Spacer(Modifier.height(8.dp))
                Status("Acknowledged", Tone.Good)
            }
            else Primary("Acknowledge", Modifier.padding(top = Gap), color = Danger, onClick = onAcknowledge)
        }
    }
}
