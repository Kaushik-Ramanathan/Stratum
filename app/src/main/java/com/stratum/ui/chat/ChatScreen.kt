package com.stratum.ui.chat

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stratum.alert.AlertManager
import com.stratum.audio.VoicePlayer
import com.stratum.audio.VoiceRecorder
import com.stratum.chat.ChatManager
import com.stratum.chat.ChatMessage
import com.stratum.sync.SyncManager
import com.stratum.ui.components.StratumBottomNav
import com.stratum.ui.components.NavTab
import com.stratum.ui.theme.*
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Stitch Stratum Mesh Comms Screen:
 * Strict Visual Reproduction of stitch_cross_platform_mobile_app (1).zip (code.html & DESIGN.md).
 *
 * Design Movement: Rugged High-Contrast Utility / Swiss Monochromatic
 * - Monospace telemetry and uppercase tracking (+0.08em)
 * - Broadcast Alert symbolises WORKER IN DANGER (Emergency SOS Beacon)
 * - Seamless 6-destination bottom navigation bar with HOME, INSPECT, LOGS, CHAT, ADAPT, MESH
 * - Interactive voice messages with own-voice playback support
 * - Keyboard-adaptive elevated chatbox dock with generous upward clearance
 */
@OptIn(ExperimentalPermissionsApi::class, ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(
    onBack: () -> Unit,
    onNavigateToHome: () -> Unit = onBack,
    onNavigateToCamera: () -> Unit = {},
    onNavigateToLogs: () -> Unit = {},
    onNavigateToTraining: () -> Unit = {},
    onNavigateToSync: () -> Unit = {}
) {
    val context = LocalContext.current
    val chatManager = remember { ChatManager.getInstance(context) }
    val syncManager = remember { SyncManager.getInstance(context) }
    val alertManager = remember { AlertManager.getInstance(context) }
    val voiceRecorder = remember { VoiceRecorder(context) }
    val voicePlayer = remember { VoicePlayer() }

    val messages by chatManager.messages.collectAsState()
    val peers by syncManager.peers.collectAsState()
    val connectedDevices by syncManager.connectedDevices.collectAsState()
    val connectivityState by syncManager.connectivityState.collectAsState()
    val pendingQueueCount by syncManager.pendingQueueCount.collectAsState()
    val activeAlert by alertManager.activeAlert.collectAsState()
    val playingMessageId by voicePlayer.playingMessageId.collectAsState()
    val isGatewayConnected = connectivityState == com.stratum.transport.ConnectivityState.CONNECTED
    val selfDeviceId = remember { com.stratum.StratumApp.instance.deviceId }
    val remoteDevices = remember(connectedDevices, selfDeviceId) {
        connectedDevices.filter { it.deviceId != selfDeviceId }
    }

    var selectedRecipientId by remember { mutableStateOf(ChatManager.BROADCAST_RECIPIENT) }
    var selectedRecipientLabel by remember { mutableStateOf("ALL DEVICES") }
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
    val currentTime = remember { SimpleDateFormat("HH:mm", Locale.US).format(Date()) }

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

    Scaffold(
        containerColor = Color.Black,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            // While typing with soft keyboard open, hide bottom navigation bar so chat view remains spacious and unconstrained
            if (!isImeOpen) {
                StratumBottomNav(
                    currentTab = NavTab.CHAT,
                    onTabSelected = { tab ->
                        when (tab) {
                            NavTab.HOME -> onNavigateToHome()
                            NavTab.INSPECT -> onNavigateToCamera()
                            NavTab.LOGS -> onNavigateToLogs()
                            NavTab.CHAT -> { /* Already in Chat */ }
                            NavTab.ADAPT -> onNavigateToTraining()
                            NavTab.MESH -> onNavigateToSync()
                        }
                    },
                    chatBadgeCount = if (activeAlert != null) 1 else null,
                    meshBadgeCount = peers.size.coerceAtLeast(0)
                )
            }
        },
        modifier = Modifier
            .fillMaxSize()
            .imePadding() // Automatically pushes the entire content upwards above the keyboard!
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(Color.Black)
        ) {
            // -------------------------------------------------------------
            // Top Status Bar: Time, MESH P2P, mesh antenna icon
            // -------------------------------------------------------------
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black)
                    .statusBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = currentTime,
                    fontFamily = AppTokens.FontMono,
                    fontSize = 12.sp,
                    color = Color(0xFF888888),
                    letterSpacing = (-0.5).sp
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (isGatewayConnected) StitchEmerald else if (pendingQueueCount > 0) StitchAmber else StitchRed)
                    )
                    Text(
                        text = if (isGatewayConnected) "WI-FI GATEWAY" else "OFFLINE QUEUE",
                        fontFamily = AppTokens.FontMono,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.5.sp,
                        color = if (isGatewayConnected) StitchEmerald else Color(0xFFCCCCCC)
                    )
                    Icon(
                        imageVector = if (isGatewayConnected) Icons.Outlined.Wifi else Icons.Outlined.WifiOff,
                        contentDescription = "Wi-Fi Gateway",
                        tint = if (isGatewayConnected) StitchEmerald else Color(0xFFCCCCCC),
                        modifier = Modifier.size(15.dp)
                    )
                }
            }

            // -------------------------------------------------------------
            // Swiss Header: FIELD COMMS // CH-04 & BROADCAST Button
            // -------------------------------------------------------------
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xF0000000))
                    .border(BorderStroke(1.dp, Color(0xFF18181B)))
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(Color.White)
                        )
                        Text(
                            text = "FIELD COMMS // CH-04",
                            fontFamily = AppTokens.FontSans,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.5.sp,
                            color = Color.White,
                            letterSpacing = 0.5.sp
                        )
                    }

                    Text(
                        text = "LOCAL WI-FI · ${remoteDevices.size} PEER(S) · $pendingQueueCount QUEUED",
                        fontFamily = AppTokens.FontMono,
                        fontSize = 9.5.sp,
                        color = Color(0xFF71717A),
                        letterSpacing = 1.sp
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (messages.isNotEmpty()) {
                        Surface(
                            color = Color.Transparent,
                            border = BorderStroke(1.dp, Color(0xFF27272A)),
                            modifier = Modifier.clickable { showDeleteAllDialog = true }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                            ) {
                                Icon(
                                    Icons.Outlined.DeleteOutline,
                                    contentDescription = "Clear chats",
                                    tint = Color(0xFFA1A1AA),
                                    modifier = Modifier.size(13.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = "CLEAR",
                                    color = Color(0xFFA1A1AA),
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    letterSpacing = 1.sp
                                )
                            }
                        }
                    }

                    // Broadcast Danger Button (symbolises someone is in danger)
                    Surface(
                        color = if (activeAlert != null) Color(0x33EF4444) else Color.Transparent,
                        border = BorderStroke(
                            1.dp,
                            if (activeAlert != null) StitchRed else Color(0xFF27272A)
                        ),
                        modifier = Modifier.clickable {
                            if (postNotificationPermission?.status?.isGranted == false) {
                                postNotificationPermission.launchPermissionRequest()
                            }
                            showDangerBroadcastDialog = true
                        }
                    ) {
                        Text(
                            text = if (activeAlert != null) "🚨 SOS ACTIVE" else "BROADCAST",
                            color = if (activeAlert != null) StitchRed else Color.White,
                            fontFamily = AppTokens.FontMono,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 1.8.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            // -------------------------------------------------------------
            // Chat Messages Stream
            // -------------------------------------------------------------
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color.Black)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (messages.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 80.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .border(BorderStroke(1.dp, Color(0xFF27272A)))
                                        .background(Color(0xFF0F0F12)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.WifiTethering,
                                        contentDescription = null,
                                        tint = Color(0xFFA1A1AA),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                Text(
                                    text = "LOCAL WI-FI FIELD COMMS // CH-04",
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    letterSpacing = 1.sp
                                )
                                Text(
                                    text = "Messages relay through your laptop Wi-Fi gateway and queue locally when offline.\nTap BROADCAST to transmit an emergency SOS alert.",
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 10.sp,
                                    color = Color(0xFF71717A),
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                    lineHeight = 15.sp
                                )
                            }
                        }
                    }
                } else {
                    // Session air-gapped marker
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "LOCAL WI-FI DTN SESSION // $currentTime",
                                fontFamily = AppTokens.FontMono,
                                fontSize = 9.sp,
                                color = Color(0xFF52525B),
                                letterSpacing = 2.sp
                            )
                        }
                    }
                }

                items(messages, key = { it.id }) { msg ->
                    when {
                        // 1. Worker In Danger Distress / Priority Alert
                        msg.isAlert || msg.isWorkerInDanger -> {
                            DistressAlertCard(
                                msg = msg,
                                timeFormat = timeFormat,
                                onAcknowledge = {
                                    chatManager.acknowledgeAlert(msg.id)
                                    alertManager.dismissAlert()
                                },
                                onDelete = {
                                    chatManager.deleteMessage(msg.id)
                                }
                            )
                        }

                        // 2. Audio Voice Note Message (Both own voice memos AND peer voice notes!)
                        msg.isVoiceNote -> {
                            VoiceNoteCard(
                                msg = msg,
                                timeFormat = timeFormat,
                                isPlaying = playingMessageId == msg.id,
                                onTogglePlay = {
                                    voicePlayer.play(
                                        messageId = msg.id,
                                        filePath = msg.audioFilePath,
                                        durationSec = msg.voiceDurationSec
                                    )
                                },
                                onDelete = {
                                    chatManager.deleteMessage(msg.id)
                                }
                            )
                        }

                        // 3. Regular User Text Message (Right-aligned)
                        msg.isMine -> {
                            UserMessageCard(
                                msg = msg,
                                timeFormat = timeFormat,
                                onDelete = {
                                    chatManager.deleteMessage(msg.id)
                                }
                            )
                        }

                        // 4. Standard Peer Text Message (with optional defect card)
                        else -> {
                            PeerMessageCard(
                                msg = msg,
                                timeFormat = timeFormat,
                                onInspectDefect = onNavigateToCamera,
                                onDelete = {
                                    chatManager.deleteMessage(msg.id)
                                }
                            )
                        }
                    }
                }
            }

            // -------------------------------------------------------------
            // Live Voice Recording Overlay (when mic active)
            // -------------------------------------------------------------
            AnimatedVisibility(
                visible = isRecording,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Surface(
                    color = Color(0xFF0A0A0A),
                    border = BorderStroke(1.dp, StitchRed.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(9.dp)
                                        .clip(CircleShape)
                                        .background(StitchRed)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "RECORDING VOICE NOTE",
                                    fontFamily = AppTokens.FontMono,
                                    color = StitchRed,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp,
                                    letterSpacing = 1.sp
                                )
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    text = String.format(Locale.US, "%02d:%02d", recordingDuration / 60, recordingDuration % 60),
                                    fontFamily = AppTokens.FontMono,
                                    color = Color.White,
                                    fontSize = 12.sp
                                )
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Surface(
                                    color = Color.Transparent,
                                    border = BorderStroke(1.dp, Color(0xFF333333)),
                                    modifier = Modifier.clickable {
                                        voiceRecorder.cancelRecording()
                                        isRecording = false
                                        liveTranscript = ""
                                    }
                                ) {
                                    Text(
                                        text = "DISCARD",
                                        fontFamily = AppTokens.FontMono,
                                        fontSize = 10.sp,
                                        color = Color(0xFFA1A1AA),
                                        letterSpacing = 1.sp,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }

                                Surface(
                                    color = StitchGreen.copy(alpha = 0.2f),
                                    border = BorderStroke(1.dp, StitchGreen),
                                    modifier = Modifier.clickable {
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
                                        liveTranscript = ""
                                    }
                                ) {
                                    Text(
                                        text = "SEND AUDIO",
                                        fontFamily = AppTokens.FontMono,
                                        fontSize = 10.sp,
                                        color = StitchGreen,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.sp,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }

                        // Live audio transcript box
                        Surface(
                            color = Color.Black,
                            border = BorderStroke(1.dp, Color(0xFF222222)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            val transcriptDisplay = if (liveTranscript.isNotBlank()) "\"" + liveTranscript + "\"" else "Listening... speak clearly into microphone."
                            Text(
                                text = transcriptDisplay,
                                color = if (liveTranscript.isNotBlank()) Color.White else Color(0xFF71717A),
                                fontFamily = AppTokens.FontMono,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }
            }

            // -------------------------------------------------------------
            // Bottom Input & Action Dock (Stitch Swiss Technical Dock)
            // Pushed upwards with generous clearance when keyboard is open
            // -------------------------------------------------------------
            if (!isRecording) {
                val keyboardGap = if (isImeOpen) 14.dp else 4.dp

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = keyboardGap) // Push chatbox layout upwards with clear gap!
                        .background(Color(0xFF0A0A0A))
                        .border(BorderStroke(1.dp, if (isImeOpen) Color(0xFF3F3F46) else Color(0xFF18181B)))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Top Action Bar: + ATTACH DEFECT & AIR-MESH READY
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.clickable {
                                attachedDefect = if (attachedDefect == null) "CRACK #044-B · 0.32mm" else null
                            },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (attachedDefect != null) "✓ DEFECT ATTACHED" else "+ ATTACH DEFECT",
                                fontFamily = AppTokens.FontMono,
                                fontSize = 10.sp,
                                color = if (attachedDefect != null) StitchAmber else Color(0xFFA1A1AA),
                                letterSpacing = 1.5.sp,
                                fontWeight = if (attachedDefect != null) FontWeight.Bold else FontWeight.Normal
                            )
                        }

                        Row(
                            modifier = Modifier.clickable {
                                if (remoteDevices.isEmpty()) {
                                    selectedRecipientId = ChatManager.BROADCAST_RECIPIENT
                                    selectedRecipientLabel = "ALL DEVICES"
                                } else {
                                    val options = listOf(ChatManager.BROADCAST_RECIPIENT to "ALL DEVICES") +
                                        remoteDevices.map { it.workerId to "DM: ${it.workerName}" }
                                    val currentIdx = options.indexOfFirst { it.first == selectedRecipientId }
                                    val next = options[(currentIdx + 1) % options.size]
                                    selectedRecipientId = next.first
                                    selectedRecipientLabel = next.second
                                }
                            },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "TO: ${selectedRecipientLabel.uppercase()}",
                                fontFamily = AppTokens.FontMono,
                                fontSize = 10.sp,
                                color = if (selectedRecipientId == ChatManager.BROADCAST_RECIPIENT) {
                                    if (isGatewayConnected) StitchEmerald else Color(0xFF71717A)
                                } else StitchCyan,
                                letterSpacing = 1.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    // Attached Defect Badge (if selected)
                    attachedDefect?.let { defectRef ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF141414))
                                .border(BorderStroke(1.dp, StitchAmber.copy(alpha = 0.6f)))
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(5.dp)
                                        .background(StitchAmber)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = defectRef,
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 10.sp,
                                    color = Color.White
                                )
                            }
                            Text(
                                text = "✕",
                                color = Color(0xFF71717A),
                                fontSize = 11.sp,
                                modifier = Modifier.clickable { attachedDefect = null }
                            )
                        }
                    }

                    // Input Row: Text Field + Mic Button + Send Button
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Monospace Technical Input Box
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .background(Color(0xFF121214))
                                .border(BorderStroke(1.dp, if (isImeOpen) Color(0xFF52525B) else Color(0xFF27272A)))
                                .padding(horizontal = 12.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            if (inputText.isEmpty()) {
                                Text(
                                    text = "Field note...",
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 12.sp,
                                    color = Color(0xFF52525B)
                                )
                            }
                            BasicTextField(
                                value = inputText,
                                onValueChange = { inputText = it },
                                textStyle = TextStyle(
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 12.sp,
                                    color = Color.White
                                ),
                                cursorBrush = SolidColor(Color.White),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        // Mic Button (40dp square)
                        Surface(
                            color = Color(0xFF141416),
                            border = BorderStroke(1.dp, Color(0xFF27272A)),
                            modifier = Modifier
                                .size(40.dp)
                                .clickable {
                                    if (!recordAudioPermission.status.isGranted) {
                                        recordAudioPermission.launchPermissionRequest()
                                    } else {
                                        val file = voiceRecorder.startRecording()
                                        if (file != null) {
                                            isRecording = true
                                        } else {
                                            android.widget.Toast
                                                .makeText(context, "Microphone unavailable", android.widget.Toast.LENGTH_SHORT)
                                                .show()
                                        }
                                    }
                                }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Outlined.Mic,
                                    contentDescription = "Voice Note",
                                    tint = Color.White,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }

                        // Send Button (40dp square)
                        Surface(
                            color = if (inputText.isNotBlank() || attachedDefect != null) Color.White else Color(0xFF141416),
                            border = BorderStroke(1.dp, Color(0xFF27272A)),
                            modifier = Modifier
                                .size(40.dp)
                                .clickable {
                                    if (inputText.isNotBlank() || attachedDefect != null) {
                                        val textToSend = if (inputText.isNotBlank()) inputText else "Captured Inspection Attachment"
                                        chatManager.sendMessage(
                                            text = textToSend,
                                            defectReference = attachedDefect,
                                            recipientId = selectedRecipientId
                                        )
                                        inputText = ""
                                        attachedDefect = null
                                    }
                                }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Outlined.Send,
                                    contentDescription = "Send",
                                    tint = if (inputText.isNotBlank() || attachedDefect != null) Color.Black else Color(0xFF71717A),
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // -------------------------------------------------------------
    // Worker In Danger Distress Broadcast Modal Dialog
    // -------------------------------------------------------------
    if (showDangerBroadcastDialog) {
        val locTracker = remember { com.stratum.location.LocationTracker.getInstance(context) }
        val initialLocation = remember {
            locTracker.refreshLocation()
            locTracker.currentSnapshot().formattedCoords()?.let { "GPS $it" } ?: ""
        }
        var distressLocation by remember { mutableStateOf(initialLocation) }
        var distressNotes by remember { mutableStateOf("Emergency assistance required at current position.") }

        AlertDialog(
            onDismissRequest = { showDangerBroadcastDialog = false },
            containerColor = Color(0xFF0C0C0C),
            shape = RectangleShape,
            tonalElevation = 0.dp,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(StitchRed)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "EMERGENCY // WORKER IN DANGER",
                        fontFamily = AppTokens.FontMono,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        color = StitchRed,
                        letterSpacing = 1.sp
                    )
                }
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "This broadcast alert signals that a worker is in danger. It preempts routine DTN queues at CRITICAL_SOS priority and relays through the local Wi-Fi gateway to every connected device.",
                        fontFamily = AppTokens.FontSans,
                        fontSize = 11.5.sp,
                        color = Color(0xFFD4D4D8),
                        lineHeight = 16.sp
                    )

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(Color(0xFF222222))
                    )

                    Text(
                        text = "LOCATION / SECTOR",
                        fontFamily = AppTokens.FontMono,
                        fontSize = 9.sp,
                        color = Color(0xFF888888),
                        letterSpacing = 1.sp
                    )

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(BorderStroke(1.dp, Color(0xFF27272A)))
                            .padding(8.dp)
                    ) {
                        BasicTextField(
                            value = distressLocation,
                            onValueChange = { distressLocation = it },
                            textStyle = TextStyle(fontFamily = AppTokens.FontMono, fontSize = 12.sp, color = Color.White),
                            cursorBrush = SolidColor(Color.White),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    Text(
                        text = "DISTRESS DETAILS",
                        fontFamily = AppTokens.FontMono,
                        fontSize = 9.sp,
                        color = Color(0xFF888888),
                        letterSpacing = 1.sp
                    )

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(BorderStroke(1.dp, Color(0xFF27272A)))
                            .padding(8.dp)
                    ) {
                        BasicTextField(
                            value = distressNotes,
                            onValueChange = { distressNotes = it },
                            textStyle = TextStyle(fontFamily = AppTokens.FontMono, fontSize = 12.sp, color = Color.White),
                            cursorBrush = SolidColor(Color.White),
                            maxLines = 3,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            },
            confirmButton = {
                Surface(
                    color = StitchRed,
                    shape = RectangleShape,
                    modifier = Modifier.clickable {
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
                        android.widget.Toast
                            .makeText(context, "🚨 Distress beacon broadcasted: Worker in danger!", android.widget.Toast.LENGTH_LONG)
                            .show()
                    }
                ) {
                    Text(
                        text = "BROADCAST SOS ALERT",
                        fontFamily = AppTokens.FontMono,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.Black,
                        letterSpacing = 1.5.sp,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                    )
                }
            },
            dismissButton = {
                Surface(
                    color = Color.Transparent,
                    border = BorderStroke(1.dp, Color(0xFF333333)),
                    shape = RectangleShape,
                    modifier = Modifier.clickable { showDangerBroadcastDialog = false }
                ) {
                    Text(
                        text = "CANCEL",
                        fontFamily = AppTokens.FontMono,
                        fontSize = 11.sp,
                        color = Color(0xFFA1A1AA),
                        letterSpacing = 1.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }
        )
    }

    if (showDeleteAllDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteAllDialog = false },
            containerColor = Color(0xFF141416),
            shape = RectangleShape,
            title = {
                Text(
                    text = "DELETE ALL CHATS?",
                    fontFamily = AppTokens.FontMono,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    letterSpacing = 1.sp,
                    color = Color.White
                )
            },
            text = {
                Text(
                    text = "Permanently clear all messages and voice notes in this field comms session? This cannot be undone.",
                    fontFamily = AppTokens.FontSans,
                    fontSize = 12.sp,
                    color = Color(0xFFA1A1AA),
                    lineHeight = 17.sp
                )
            },
            confirmButton = {
                Surface(
                    color = StitchRed,
                    shape = RectangleShape,
                    modifier = Modifier.clickable {
                        chatManager.clearAllMessages()
                        showDeleteAllDialog = false
                    }
                ) {
                    Text(
                        text = "DELETE ALL",
                        fontFamily = AppTokens.FontMono,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.Black,
                        letterSpacing = 1.sp,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                    )
                }
            },
            dismissButton = {
                Surface(
                    color = Color.Transparent,
                    border = BorderStroke(1.dp, Color(0xFF333333)),
                    shape = RectangleShape,
                    modifier = Modifier.clickable { showDeleteAllDialog = false }
                ) {
                    Text(
                        text = "CANCEL",
                        fontFamily = AppTokens.FontMono,
                        fontSize = 11.sp,
                        color = Color(0xFFA1A1AA),
                        letterSpacing = 1.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }
        )
    }
}

// =========================================================================
// CHAT BUBBLE COMPONENTS (STRICT STITCH SPECIFICATION)
// =========================================================================

/**
 * Priority / Worker In Danger Distress Broadcast Card:
 * Displays emergency SOS message completely and clearly inside the app with delete action.
 */
@Composable
private fun DistressAlertCard(
    msg: ChatMessage,
    timeFormat: SimpleDateFormat,
    onAcknowledge: () -> Unit,
    onDelete: () -> Unit = {}
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(BorderStroke(1.5.dp, StitchRed))
            .background(Color(0xFF1E0A0A))
            .padding(14.dp)
    ) {
        // Danger Title Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(StitchRed)
                )
                Text(
                    text = if (msg.senderName.contains("WORKER IN DANGER", ignoreCase = true))
                        msg.senderName.uppercase()
                    else
                        "🚨 PRIORITY // WORKER IN DANGER",
                    fontFamily = AppTokens.FontMono,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = StitchRed,
                    letterSpacing = 1.sp
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = timeFormat.format(Date(msg.timestamp)),
                    fontFamily = AppTokens.FontMono,
                    fontSize = 9.sp,
                    color = Color(0xFF71717A)
                )
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.size(22.dp)
                ) {
                    Icon(
                        Icons.Outlined.DeleteOutline,
                        contentDescription = "Delete message",
                        tint = Color(0xFFA1A1AA),
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Complete SOS Danger Message Text - clearly visible, fully rendered without truncation
        Text(
            text = msg.text,
            fontFamily = AppTokens.FontSans,
            fontSize = 13.5.sp,
            color = Color.White,
            lineHeight = 20.sp,
            fontWeight = FontWeight.Medium
        )

        Spacer(Modifier.height(12.dp))

        // Acknowledge Action Button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (msg.isAcknowledged) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "✓ ACKNOWLEDGED BY UNIT",
                        fontFamily = AppTokens.FontMono,
                        fontSize = 9.5.sp,
                        color = StitchEmerald,
                        letterSpacing = 1.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            } else {
                Text(
                    text = "ACKNOWLEDGE SOS →",
                    fontFamily = AppTokens.FontMono,
                    fontSize = 10.sp,
                    color = StitchRed,
                    letterSpacing = 1.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clickable { onAcknowledge() }
                        .padding(vertical = 4.dp)
                )
            }

            msg.defectReference?.let { ref ->
                Text(
                    text = ref,
                    fontFamily = AppTokens.FontMono,
                    fontSize = 9.sp,
                    color = Color(0xFF888888)
                )
            }
        }
    }
}

/**
 * Regular Peer Message Card with optional technical defect attachment
 */
@Composable
private fun PeerMessageCard(
    msg: ChatMessage,
    timeFormat: SimpleDateFormat,
    onInspectDefect: () -> Unit,
    onDelete: () -> Unit = {}
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        // Sender and Distance
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = msg.senderName.uppercase(),
                fontFamily = AppTokens.FontMono,
                fontWeight = FontWeight.Bold,
                fontSize = 10.sp,
                color = Color.White,
                letterSpacing = 1.sp
            )

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "${timeFormat.format(Date(msg.timestamp))} · ${msg.distance ?: "WI-FI GW"}",
                    fontFamily = AppTokens.FontMono,
                    fontSize = 9.sp,
                    color = Color(0xFF52525B)
                )
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.size(20.dp)
                ) {
                    Icon(
                        Icons.Outlined.DeleteOutline,
                        contentDescription = "Delete message",
                        tint = Color(0xFF71717A),
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
        }

        // Message text
        Text(
            text = msg.text,
            fontFamily = AppTokens.FontSans,
            fontSize = 12.sp,
            color = Color(0xFFD4D4D8),
            lineHeight = 18.sp
        )

        // Technical defect attachment (matching code.html)
        if (!msg.defectReference.isNullOrBlank()) {
            Spacer(Modifier.height(2.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(BorderStroke(1.dp, Color(0xFF1E1E1E)))
                    .background(Color(0xFF0A0A0A))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(4.dp)
                            .background(Color.White)
                    )
                    Text(
                        text = msg.defectReference,
                        fontFamily = AppTokens.FontMono,
                        fontWeight = FontWeight.Medium,
                        fontSize = 10.sp,
                        color = Color.White,
                        letterSpacing = 0.5.sp
                    )
                    Text(
                        text = "CONF 91%",
                        fontFamily = AppTokens.FontMono,
                        fontSize = 9.sp,
                        color = Color(0xFF71717A)
                    )
                }

                Text(
                    text = "VIEW →",
                    fontFamily = AppTokens.FontMono,
                    fontWeight = FontWeight.Medium,
                    fontSize = 9.sp,
                    color = Color.White,
                    letterSpacing = 1.sp,
                    modifier = Modifier.clickable { onInspectDefect() }
                )
            }
        }
    }
}

/**
 * User Outgoing Message Card (Right-aligned)
 */
@Composable
private fun UserMessageCard(
    msg: ChatMessage,
    timeFormat: SimpleDateFormat,
    onDelete: () -> Unit = {}
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            IconButton(
                onClick = onDelete,
                modifier = Modifier.size(18.dp)
            ) {
                Icon(
                    Icons.Outlined.DeleteOutline,
                    contentDescription = "Delete message",
                    tint = Color(0xFF52525B),
                    modifier = Modifier.size(13.dp)
                )
            }
            Text(
                text = "${timeFormat.format(Date(msg.timestamp))} · ${msg.deliveryStatus.uppercase()}",
                fontFamily = AppTokens.FontMono,
                fontSize = 9.sp,
                color = if (msg.deliveryStatus.contains("Delivered")) StitchEmerald else StitchAmber
            )
            Text(
                text = if (msg.isPrivate) "YOU (PRIVATE)" else "YOU",
                fontFamily = AppTokens.FontMono,
                fontWeight = FontWeight.Bold,
                fontSize = 10.sp,
                color = if (msg.isPrivate) StitchCyan else Color.White,
                letterSpacing = 1.sp
            )
        }

        Text(
            text = msg.text,
            fontFamily = AppTokens.FontSans,
            fontSize = 12.sp,
            color = Color.White,
            lineHeight = 18.sp,
            modifier = Modifier.padding(start = 48.dp)
        )
    }
}

/**
 * Audio Voice Note Message Card with waveform bars & own voice listening:
 * Supports listening to own sent voice notes AND peer voice notes!
 */
@Composable
private fun VoiceNoteCard(
    msg: ChatMessage,
    timeFormat: SimpleDateFormat,
    isPlaying: Boolean,
    onTogglePlay: () -> Unit,
    onDelete: () -> Unit = {}
) {
    val isMine = msg.isMine
    val alignment = if (isMine) Alignment.End else Alignment.Start

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = alignment,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        // Sender Header Row
        if (isMine) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.size(18.dp)
                ) {
                    Icon(
                        Icons.Outlined.DeleteOutline,
                        contentDescription = "Delete voice memo",
                        tint = Color(0xFF52525B),
                        modifier = Modifier.size(13.dp)
                    )
                }
                Text(
                    text = "${timeFormat.format(Date(msg.timestamp))} · ${msg.deliveryStatus.uppercase()}",
                    fontFamily = AppTokens.FontMono,
                    fontSize = 9.sp,
                    color = if (msg.deliveryStatus.contains("Delivered")) StitchEmerald else StitchAmber
                )
                Text(
                    text = "YOU (VOICE MEMO)",
                    fontFamily = AppTokens.FontMono,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                    color = StitchGreen,
                    letterSpacing = 1.sp
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = msg.senderName.uppercase(),
                    fontFamily = AppTokens.FontMono,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                    color = Color.White,
                    letterSpacing = 1.sp
                )

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "${timeFormat.format(Date(msg.timestamp))} · ${msg.distance ?: "WI-FI GW"}",
                        fontFamily = AppTokens.FontMono,
                        fontSize = 9.sp,
                        color = Color(0xFF52525B)
                    )
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.size(20.dp)
                    ) {
                        Icon(
                            Icons.Outlined.DeleteOutline,
                            contentDescription = "Delete message",
                            tint = Color(0xFF71717A),
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
            }
        }

        // Inline Audio Player Card — Click to play/pause recorded audio!
        Row(
            modifier = Modifier
                .border(
                    BorderStroke(
                        1.dp,
                        if (isPlaying) StitchGreen else if (isMine) Color(0xFF27272A) else Color(0xFF1E1E1E)
                    )
                )
                .background(if (isPlaying) Color(0xFF0C1910) else Color(0xFF0A0A0A))
                .clickable { onTogglePlay() }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Play/Pause icon button
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .background(if (isPlaying) StitchGreen else Color(0xFF1A1A1E), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                    contentDescription = if (isPlaying) "Pause voice memo" else "Listen to voice memo",
                    tint = if (isPlaying) Color.Black else Color.White,
                    modifier = Modifier.size(14.dp)
                )
            }

            // Waveform bars simulation
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.5.dp),
                modifier = Modifier.height(14.dp)
            ) {
                val heights = listOf(6.dp, 12.dp, 8.dp, 4.dp, 10.dp, 6.dp, 14.dp, 4.dp, 9.dp)
                heights.forEachIndexed { i, h ->
                    val isLight = i % 2 == 0
                    Box(
                        modifier = Modifier
                            .width(2.5.dp)
                            .height(h)
                            .background(
                                if (isPlaying) StitchGreen
                                else if (isLight) Color.White
                                else Color(0xFF52525B)
                            )
                    )
                }
            }

            // Duration & Status text
            Column {
                Text(
                    text = String.format(Locale.US, "0:%02d", msg.voiceDurationSec.coerceAtLeast(1)),
                    fontFamily = AppTokens.FontMono,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isPlaying) StitchGreen else Color(0xFFA1A1AA)
                )
                Text(
                    text = if (isPlaying) "PLAYING" else "CLICK TO LISTEN",
                    fontFamily = AppTokens.FontMono,
                    fontSize = 8.sp,
                    color = if (isPlaying) StitchGreen else Color(0xFF71717A),
                    letterSpacing = 0.5.sp
                )
            }
        }

        // Voice Transcript Text
        Text(
            text = msg.text,
            fontFamily = AppTokens.FontMono,
            fontSize = 11.sp,
            color = if (isMine) Color(0xFFD4D4D8) else Color(0xFFA1A1AA),
            lineHeight = 16.sp,
            modifier = if (isMine) Modifier.padding(start = 24.dp) else Modifier
        )
    }
}