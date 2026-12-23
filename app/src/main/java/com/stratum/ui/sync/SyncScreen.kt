package com.stratum.ui.sync

import android.Manifest
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.stratum.StratumApp
import com.stratum.data.model.SyncStatus
import com.stratum.sync.SyncManager
import com.stratum.transport.ConnectivityState
import com.stratum.transport.GatewayAddressValidator
import com.stratum.transport.GatewayValidationResult
import com.stratum.transport.NearbyWifiNetwork
import com.stratum.transport.PreviousWifiDisplayItem
import com.stratum.transport.WifiScanUtils
import com.stratum.transport.WifiSecurity
import com.stratum.ui.components.StratumBottomNav
import com.stratum.ui.components.StratumBrandLogo
import com.stratum.ui.components.NavTab
import com.stratum.ui.theme.*
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberMultiplePermissionsState
import kotlinx.coroutines.launch

/**
 * Simple Wi-Fi Sync Screen:
 * Works just like standard device Wi-Fi settings — select nearby Wi-Fi networks,
 * view and reconnect to previously connected networks, and sync seamlessly.
 */
@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun SyncScreen(
    onBack: () -> Unit,
    onNavigateToHome: () -> Unit = onBack,
    onNavigateToCamera: () -> Unit = {},
    onNavigateToLogs: () -> Unit = {},
    onNavigateToTraining: () -> Unit = {},
    onNavigateToChat: () -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val app = remember { StratumApp.instance }
    val syncManager = remember { SyncManager.getInstance(context) }
    val wifiManager = remember { syncManager.wifiNetworkManager }
    val scope = rememberCoroutineScope()

    val wifiScanPermissions = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.NEARBY_WIFI_DEVICES
            )
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }
    val scanPermissionState = rememberMultiplePermissionsState(wifiScanPermissions)
    val hasLocationPermission = scanPermissionState.permissions.any {
        it.permission == Manifest.permission.ACCESS_FINE_LOCATION && it.status.isGranted
    }

    val isWifiEnabled by wifiManager.isWifiEnabled.collectAsState()
    val isLocationEnabled by wifiManager.isLocationEnabled.collectAsState()
    val isScanning by wifiManager.isScanning.collectAsState()
    val connectedSsid by wifiManager.connectedSsid.collectAsState()
    val connectedRssi by wifiManager.connectedRssi.collectAsState()
    val connectedGatewayIp by wifiManager.connectedGatewayIp.collectAsState()
    val isAppManagedConnection by wifiManager.isAppManagedConnection.collectAsState()
    val connectingSsid by wifiManager.connectingSsid.collectAsState()
    val feedbackMessage by wifiManager.feedbackMessage.collectAsState()
    val passwordPromptNeeded by wifiManager.passwordPromptNeeded.collectAsState()
    val partitioned by wifiManager.partitionedNetworks.collectAsState()

    val connectivityState by syncManager.connectivityState.collectAsState()
    val syncStatus by syncManager.syncStatus.collectAsState()
    val pendingQueueCount by syncManager.pendingQueueCount.collectAsState()
    val connectedDevices by syncManager.connectedDevices.collectAsState()
    val gatewaySettings by syncManager.gatewaySettings.collectAsState()

    var passwordDialogTarget by remember { mutableStateOf<Pair<String, WifiSecurity>?>(null) }
    var forgetDialogSsid by remember { mutableStateOf<String?>(null) }
    var showServerDialog by remember { mutableStateOf(false) }
    var isSyncingNow by remember { mutableStateOf(false) }

    val isGatewayConnected = connectivityState == ConnectivityState.CONNECTED
    val isWifiConnected = isWifiEnabled && !connectedSsid.isNullOrBlank()
    val otherDevicesCount = connectedDevices.count { it.deviceId != app.deviceId }

    // Refresh Wi-Fi state and start scan on entry and when permission is granted
    LaunchedEffect(hasLocationPermission) {
        syncManager.startSync()
        wifiManager.refreshWifiState()
        if (hasLocationPermission) {
            wifiManager.startScan()
        }
    }

    // Re-check Wi-Fi/Location state whenever user returns from system settings panel
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                wifiManager.refreshWifiState()
                if (wifiManager.hasScanPermission()) {
                    wifiManager.startScan()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Open password prompt if reconnecting to a saved network requires credentials
    LaunchedEffect(passwordPromptNeeded) {
        passwordPromptNeeded?.let { target ->
            passwordDialogTarget = target
            wifiManager.consumePasswordPromptNeeded()
        }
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
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            IconButton(onClick = onBack, modifier = Modifier.size(32.dp)) {
                                Icon(
                                    Icons.AutoMirrored.Outlined.ArrowBack,
                                    contentDescription = "Back",
                                    tint = StitchWhite,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            StratumBrandLogo(modifier = Modifier.size(28.dp))
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = "WI-FI SYNC",
                                    color = StitchWhite,
                                    fontFamily = AppTokens.FontSans,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.sp
                                )
                                Text(
                                    text = when {
                                        connectingSsid != null -> "CONNECTING..."
                                        isWifiConnected && isGatewayConnected -> "CONNECTED · SYNC READY"
                                        isWifiConnected -> "CONNECTED · ${connectedSsid?.uppercase()}"
                                        !isWifiEnabled -> "WI-FI OFF"
                                        else -> "SELECT A WI-FI NETWORK"
                                    },
                                    color = if (isWifiConnected) StitchEmerald else StitchTextMuted,
                                    fontFamily = AppTokens.FontMono,
                                    fontSize = 9.sp,
                                    letterSpacing = 0.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            IconButton(
                                onClick = {
                                    if (!hasLocationPermission) {
                                        scanPermissionState.launchMultiplePermissionRequest()
                                    } else {
                                        wifiManager.refreshWifiState()
                                        wifiManager.startScan()
                                    }
                                },
                                enabled = !isScanning && isWifiEnabled,
                                modifier = Modifier.size(36.dp)
                            ) {
                                if (isScanning) {
                                    CircularProgressIndicator(
                                        color = StitchWhite,
                                        strokeWidth = 1.5.dp,
                                        modifier = Modifier.size(16.dp)
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Outlined.Refresh,
                                        contentDescription = "Scan Wi-Fi",
                                        tint = if (isWifiEnabled) StitchWhite else StitchTextDim,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }

                            IconButton(
                                onClick = { showServerDialog = true },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Tune,
                                    contentDescription = "Sync server settings",
                                    tint = StitchTextMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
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
                currentTab = NavTab.MESH,
                onTabSelected = { tab ->
                    when (tab) {
                        NavTab.HOME -> onNavigateToHome()
                        NavTab.INSPECT -> onNavigateToCamera()
                        NavTab.LOGS -> onNavigateToLogs()
                        NavTab.CHAT -> onNavigateToChat()
                        NavTab.ADAPT -> onNavigateToTraining()
                        NavTab.MESH -> { /* already here */ }
                    }
                },
                meshBadgeCount = if (pendingQueueCount > 0) pendingQueueCount else otherDevicesCount.takeIf { it > 0 }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(StitchBlack)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 1. Prerequisite prompt (only shown when Wi-Fi or Location scanning permission is off)
            if (!isWifiEnabled) {
                ActionNoticeCard(
                    icon = Icons.Outlined.WifiOff,
                    title = "Wi-Fi is turned off",
                    subtitle = "Turn on Wi-Fi to view and connect to nearby networks.",
                    buttonLabel = "TURN ON WI-FI",
                    onAction = { wifiManager.requestEnableWifi(context) }
                )
            } else if (!hasLocationPermission) {
                ActionNoticeCard(
                    icon = Icons.Outlined.LocationOn,
                    title = "Allow location access",
                    subtitle = "Android requires location permission to scan nearby Wi-Fi networks.",
                    buttonLabel = "ALLOW ACCESS",
                    onAction = { scanPermissionState.launchMultiplePermissionRequest() }
                )
            } else if (!isLocationEnabled) {
                ActionNoticeCard(
                    icon = Icons.Outlined.LocationOn,
                    title = "Turn on Location",
                    subtitle = "Enable Location in phone settings to discover nearby Wi-Fi networks.",
                    buttonLabel = "OPEN LOCATION",
                    onAction = { wifiManager.openLocationSettings(context) }
                )
            }

            // 2. Connecting progress banner
            connectingSsid?.let { target ->
                Surface(
                    color = StitchPanel,
                    border = BorderStroke(1.dp, StitchAmber.copy(alpha = 0.6f)),
                    shape = RectangleShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            color = StitchAmber,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "Connecting to $target...",
                            color = StitchWhite,
                            fontFamily = AppTokens.FontSans,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            // 3. Brief feedback banner (success / error)
            feedbackMessage?.let { msg ->
                Surface(
                    color = if (msg.isError) Color(0xFF1F0C0C) else Color(0xFF0A1F14),
                    border = BorderStroke(1.dp, if (msg.isError) StitchRed.copy(alpha = 0.7f) else StitchEmerald.copy(alpha = 0.6f)),
                    shape = RectangleShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = msg.text,
                            color = if (msg.isError) StitchRed else StitchEmerald,
                            fontFamily = AppTokens.FontMono,
                            fontSize = 10.5.sp,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { wifiManager.clearFeedback() },
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "Dismiss",
                                tint = StitchTextMuted,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }

            // 4. Currently Connected Network Card (when connected to Wi-Fi)
            if (isWifiConnected && connectedSsid != null) {
                val signalBars = connectedRssi?.let { WifiScanUtils.rssiToLevel(it) } ?: 4
                Surface(
                    color = StitchPanel,
                    border = BorderStroke(1.dp, StitchEmerald.copy(alpha = 0.55f)),
                    shape = RectangleShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Surface(
                                    color = StitchEmerald.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, StitchEmerald.copy(alpha = 0.5f)),
                                    shape = RectangleShape,
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = wifiSignalIcon(signalBars, inRange = true),
                                            contentDescription = null,
                                            tint = StitchEmerald,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = connectedSsid!!,
                                        color = StitchWhite,
                                        fontFamily = AppTokens.FontSans,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .background(StitchEmerald, CircleShape)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = when {
                                                isSyncingNow || syncStatus == SyncStatus.TRANSFERRING -> "Syncing..."
                                                isGatewayConnected && otherDevicesCount > 0 ->
                                                    "Connected · $otherDevicesCount other device(s)"
                                                isGatewayConnected -> "Connected · Sync active"
                                                pendingQueueCount > 0 -> "Connected · $pendingQueueCount queued"
                                                else -> "Connected"
                                            },
                                            color = StitchEmerald,
                                            fontFamily = AppTokens.FontMono,
                                            fontSize = 10.sp
                                        )
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    isSyncingNow = true
                                    scope.launch {
                                        val ok = syncManager.syncNow()
                                        isSyncingNow = false
                                        wifiManager.setInfoMessage(
                                            message = if (ok) {
                                                "Sync complete"
                                            } else {
                                                "Connected to Wi-Fi · No sync server found on this network"
                                            },
                                            isError = !ok
                                        )
                                    }
                                },
                                enabled = !isSyncingNow,
                                shape = AppTokens.ShapeButton,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = StitchWhite,
                                    contentColor = StitchBlack
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Sync,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = if (isSyncingNow) "SYNCING..." else "SYNC NOW",
                                    fontFamily = AppTokens.FontMono,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.sp,
                                    letterSpacing = 0.8.sp
                                )
                            }

                            OutlinedButton(
                                onClick = { wifiManager.disconnect(context) },
                                shape = AppTokens.ShapeButton,
                                border = BorderStroke(1.dp, StitchBorderBright),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = StitchWhite),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp)
                            ) {
                                Text(
                                    text = if (isAppManagedConnection) "DISCONNECT" else "CHANGE WI-FI",
                                    fontFamily = AppTokens.FontMono,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.sp,
                                    letterSpacing = 0.8.sp
                                )
                            }
                        }
                    }
                }
            }

            // 5. PREVIOUSLY CONNECTED NETWORKS
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "PREVIOUSLY CONNECTED",
                        color = StitchWhite,
                        fontFamily = AppTokens.FontMono,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp
                    )
                    Text(
                        text = "${partitioned.previousNetworks.size}",
                        color = StitchTextMuted,
                        fontFamily = AppTokens.FontMono,
                        fontSize = 10.sp
                    )
                }

                Surface(
                    color = StitchPanel,
                    border = BorderStroke(1.dp, StitchBorder),
                    shape = RectangleShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (partitioned.previousNetworks.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 18.dp)
                        ) {
                            Text(
                                text = "Networks you connect to will appear here for quick reconnect.",
                                color = StitchTextMuted,
                                fontFamily = AppTokens.FontSans,
                                fontSize = 12.sp
                            )
                        }
                    } else {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            partitioned.previousNetworks.forEachIndexed { idx, item ->
                                PreviousWifiRow(
                                    item = item,
                                    isConnecting = connectingSsid == item.saved.ssid,
                                    onClick = {
                                        when {
                                            item.isConnected -> {
                                                wifiManager.setInfoMessage("Already connected to ${item.saved.ssid}")
                                            }
                                            !isWifiEnabled -> {
                                                wifiManager.requestEnableWifi(context)
                                            }
                                            !item.inRange -> {
                                                wifiManager.setInfoMessage(
                                                    "${item.saved.ssid} is currently out of range",
                                                    isError = true
                                                )
                                            }
                                            !item.effectiveSecurity.isSecured || item.saved.hasSavedPassword -> {
                                                wifiManager.connectToNetwork(
                                                    ssid = item.saved.ssid,
                                                    security = item.effectiveSecurity,
                                                    password = null
                                                )
                                            }
                                            !item.effectiveSecurity.supportsDirectPassphrase -> {
                                                wifiManager.connectToNetwork(
                                                    ssid = item.saved.ssid,
                                                    security = item.effectiveSecurity,
                                                    password = null
                                                )
                                            }
                                            else -> {
                                                passwordDialogTarget = item.saved.ssid to item.effectiveSecurity
                                            }
                                        }
                                    },
                                    onForget = { forgetDialogSsid = item.saved.ssid }
                                )
                                if (idx < partitioned.previousNetworks.lastIndex) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(1.dp)
                                            .background(StitchBorder)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 6. NEARBY WI-FI NETWORKS
            if (isWifiEnabled) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "NEARBY NETWORKS",
                            color = StitchWhite,
                            fontFamily = AppTokens.FontMono,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp
                        )
                        Text(
                            text = if (isScanning) "SCANNING..." else "SCAN",
                            color = if (isScanning) StitchAmber else StitchEmerald,
                            fontFamily = AppTokens.FontMono,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clickable(enabled = !isScanning) {
                                    if (!hasLocationPermission) {
                                        scanPermissionState.launchMultiplePermissionRequest()
                                    } else {
                                        wifiManager.startScan()
                                    }
                                }
                                .padding(vertical = 2.dp, horizontal = 4.dp)
                        )
                    }

                    Surface(
                        color = StitchPanel,
                        border = BorderStroke(1.dp, StitchBorder),
                        shape = RectangleShape,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (partitioned.nearbyNetworks.isEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 20.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                if (isScanning) {
                                    CircularProgressIndicator(
                                        color = StitchWhite,
                                        strokeWidth = 1.5.dp,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "Searching for nearby Wi-Fi networks...",
                                        color = StitchTextMuted,
                                        fontFamily = AppTokens.FontSans,
                                        fontSize = 12.sp
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Outlined.Wifi,
                                        contentDescription = null,
                                        tint = StitchTextDim,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = if (!hasLocationPermission || !isLocationEnabled) {
                                            "Enable location access above to discover nearby Wi-Fi."
                                        } else {
                                            "No other nearby Wi-Fi networks found. Tap SCAN to refresh."
                                        },
                                        color = StitchTextMuted,
                                        fontFamily = AppTokens.FontSans,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        } else {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                partitioned.nearbyNetworks.forEachIndexed { idx, network ->
                                    NearbyWifiRow(
                                        network = network,
                                        isConnecting = connectingSsid == network.ssid,
                                        onClick = {
                                            if (!network.security.isSecured || !network.security.supportsDirectPassphrase) {
                                                wifiManager.connectToNetwork(
                                                    ssid = network.ssid,
                                                    security = network.security,
                                                    password = null
                                                )
                                            } else {
                                                passwordDialogTarget = network.ssid to network.security
                                            }
                                        }
                                    )
                                    if (idx < partitioned.nearbyNetworks.lastIndex) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(1.dp)
                                                .background(StitchBorder)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 7. System Wi-Fi fallback button
            OutlinedButton(
                onClick = { wifiManager.openWifiPanel(context) },
                shape = AppTokens.ShapeButton,
                border = BorderStroke(1.dp, StitchBorder),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = StitchTextMuted),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Wifi,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "OPEN SYSTEM WI-FI SETTINGS",
                    fontFamily = AppTokens.FontMono,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp
                )
            }
        }
    }

    // Password Dialog for Secured Wi-Fi Networks
    passwordDialogTarget?.let { (ssid, security) ->
        WifiPasswordDialog(
            ssid = ssid,
            security = security,
            onDismiss = { passwordDialogTarget = null },
            onConnect = { password ->
                passwordDialogTarget = null
                wifiManager.connectToNetwork(ssid = ssid, security = security, password = password)
            }
        )
    }

    // Forget Network Confirmation Dialog
    forgetDialogSsid?.let { ssid ->
        ForgetWifiDialog(
            ssid = ssid,
            onDismiss = { forgetDialogSsid = null },
            onConfirm = {
                forgetDialogSsid = null
                wifiManager.forgetNetwork(ssid)
            }
        )
    }

    // Optional Advanced Sync Server Dialog (only opened via top-bar Tune icon)
    if (showServerDialog) {
        SyncServerSettingsDialog(
            initialHost = gatewaySettings.host.ifBlank { connectedGatewayIp.orEmpty() },
            initialPort = gatewaySettings.port.toString(),
            initialWorkerName = gatewaySettings.workerDisplayName.ifBlank { "Worker ${app.workerId.takeLast(4)}" },
            onDismiss = { showServerDialog = false },
            onSave = { host, port, workerName, useHttps ->
                showServerDialog = false
                scope.launch {
                    val res = syncManager.saveGatewayConfig(host, port, workerName, useHttps)
                    wifiManager.setInfoMessage(
                        message = if (res.reachable) {
                            "Sync server connected (${res.latencyMs}ms)"
                        } else {
                            "Saved server $host:$port (will sync when reachable)"
                        },
                        isError = false
                    )
                }
            }
        )
    }
}

@Composable
private fun ActionNoticeCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    buttonLabel: String,
    onAction: () -> Unit
) {
    Surface(
        color = StitchPanel,
        border = BorderStroke(1.dp, StitchBorderBright),
        shape = RectangleShape,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = StitchAmber,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        color = StitchWhite,
                        fontFamily = AppTokens.FontSans,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        color = StitchTextMuted,
                        fontFamily = AppTokens.FontSans,
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    )
                }
            }

            Button(
                onClick = onAction,
                shape = AppTokens.ShapeButton,
                colors = ButtonDefaults.buttonColors(
                    containerColor = StitchWhite,
                    contentColor = StitchBlack
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp)
            ) {
                Text(
                    text = buttonLabel,
                    fontFamily = AppTokens.FontMono,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.5.sp,
                    letterSpacing = 0.8.sp
                )
            }
        }
    }
}

@Composable
private fun PreviousWifiRow(
    item: PreviousWifiDisplayItem,
    isConnecting: Boolean,
    onClick: () -> Unit,
    onForget: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = wifiSignalIcon(item.signalLevel, item.inRange),
            contentDescription = null,
            tint = when {
                item.isConnected -> StitchEmerald
                item.inRange -> StitchWhite
                else -> StitchTextDim
            },
            modifier = Modifier.size(20.dp)
        )

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.saved.ssid,
                color = if (item.inRange || item.isConnected) StitchWhite else StitchTextMuted,
                fontFamily = AppTokens.FontSans,
                fontSize = 14.sp,
                fontWeight = if (item.isConnected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = when {
                    isConnecting -> "Connecting..."
                    item.isConnected -> "Connected"
                    item.inRange && (item.saved.hasSavedPassword || !item.effectiveSecurity.isSecured) ->
                        "Saved · Tap to connect"
                    item.inRange -> "Saved · Enter password to connect"
                    else -> "Saved · Out of range"
                },
                color = when {
                    isConnecting -> StitchAmber
                    item.isConnected -> StitchEmerald
                    item.inRange -> StitchTextMuted
                    else -> StitchTextDim
                },
                fontFamily = AppTokens.FontMono,
                fontSize = 10.sp
            )
        }

        if (item.effectiveSecurity.isSecured) {
            Icon(
                imageVector = Icons.Outlined.Lock,
                contentDescription = "Secured",
                tint = StitchTextDim,
                modifier = Modifier.size(14.dp)
            )
            Spacer(Modifier.width(6.dp))
        }

        IconButton(
            onClick = onForget,
            modifier = Modifier.size(30.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Close,
                contentDescription = "Forget ${item.saved.ssid}",
                tint = StitchTextDim,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun NearbyWifiRow(
    network: NearbyWifiNetwork,
    isConnecting: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = wifiSignalIcon(network.signalLevel, inRange = true),
            contentDescription = null,
            tint = StitchWhite,
            modifier = Modifier.size(20.dp)
        )

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = network.ssid,
                color = StitchWhite,
                fontFamily = AppTokens.FontSans,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = if (isConnecting) "Connecting..." else network.security.displayName,
                color = if (isConnecting) StitchAmber else StitchTextMuted,
                fontFamily = AppTokens.FontMono,
                fontSize = 10.sp
            )
        }

        if (network.security.isSecured) {
            Icon(
                imageVector = Icons.Outlined.Lock,
                contentDescription = "Secured",
                tint = StitchTextMuted,
                modifier = Modifier.size(15.dp)
            )
        }
    }
}

private fun wifiSignalIcon(signalLevel: Int, inRange: Boolean): ImageVector {
    if (!inRange) return Icons.Outlined.WifiOff
    return when {
        signalLevel <= 1 -> Icons.Outlined.Wifi1Bar
        signalLevel == 2 -> Icons.Outlined.Wifi2Bar
        else -> Icons.Outlined.Wifi
    }
}

@Composable
private fun WifiPasswordDialog(
    ssid: String,
    security: WifiSecurity,
    onDismiss: () -> Unit,
    onConnect: (String) -> Unit
) {
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            color = StitchPanel,
            border = BorderStroke(1.dp, StitchBorderBright),
            shape = RectangleShape,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column {
                    Text(
                        text = ssid,
                        color = StitchWhite,
                        fontFamily = AppTokens.FontSans,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "${security.displayName} · Enter Wi-Fi password",
                        color = StitchTextMuted,
                        fontFamily = AppTokens.FontMono,
                        fontSize = 10.sp
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .background(Color(0xFF0A0A0C))
                        .border(BorderStroke(1.dp, StitchBorderBright))
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (password.isEmpty()) {
                            Text(
                                text = "Password",
                                color = Color(0xFF52525B),
                                fontFamily = AppTokens.FontMono,
                                fontSize = 12.sp
                            )
                        }
                        BasicTextField(
                            value = password,
                            onValueChange = {
                                password = it
                                errorText = null
                            },
                            textStyle = TextStyle(
                                color = StitchWhite,
                                fontFamily = AppTokens.FontMono,
                                fontSize = 13.sp
                            ),
                            cursorBrush = SolidColor(StitchWhite),
                            singleLine = true,
                            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    IconButton(
                        onClick = { showPassword = !showPassword },
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(
                            imageVector = if (showPassword) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = if (showPassword) "Hide password" else "Show password",
                            tint = StitchTextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                errorText?.let { err ->
                    Text(
                        text = err,
                        color = StitchRed,
                        fontFamily = AppTokens.FontMono,
                        fontSize = 10.sp
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = AppTokens.ShapeButton,
                        border = BorderStroke(1.dp, StitchBorderBright),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = StitchWhite),
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                    ) {
                        Text(
                            text = "CANCEL",
                            fontFamily = AppTokens.FontMono,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.5.sp
                        )
                    }

                    Button(
                        onClick = {
                            val validation = WifiScanUtils.validatePassphrase(security, password)
                            if (validation != null) {
                                errorText = validation
                            } else {
                                onConnect(password)
                            }
                        },
                        shape = AppTokens.ShapeButton,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = StitchWhite,
                            contentColor = StitchBlack
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                    ) {
                        Text(
                            text = "CONNECT",
                            fontFamily = AppTokens.FontMono,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.5.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ForgetWifiDialog(
    ssid: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            color = StitchPanel,
            border = BorderStroke(1.dp, StitchBorderBright),
            shape = RectangleShape,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Forget \"$ssid\"?",
                    color = StitchWhite,
                    fontFamily = AppTokens.FontSans,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "This removes the network from your previously connected list.",
                    color = StitchTextMuted,
                    fontFamily = AppTokens.FontSans,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = AppTokens.ShapeButton,
                        border = BorderStroke(1.dp, StitchBorderBright),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = StitchWhite),
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp)
                    ) {
                        Text("CANCEL", fontFamily = AppTokens.FontMono, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                    }
                    Button(
                        onClick = onConfirm,
                        shape = AppTokens.ShapeButton,
                        colors = ButtonDefaults.buttonColors(containerColor = StitchRed, contentColor = StitchWhite),
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp)
                    ) {
                        Text("FORGET", fontFamily = AppTokens.FontMono, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncServerSettingsDialog(
    initialHost: String,
    initialPort: String,
    initialWorkerName: String,
    onDismiss: () -> Unit,
    onSave: (String, Int, String, Boolean) -> Unit
) {
    var hostInput by remember { mutableStateOf(initialHost) }
    var portInput by remember { mutableStateOf(initialPort) }
    var workerInput by remember { mutableStateOf(initialWorkerName) }
    var errorText by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            color = StitchPanel,
            border = BorderStroke(1.dp, StitchBorderBright),
            shape = RectangleShape,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "SYNC SERVER (OPTIONAL)",
                    color = StitchWhite,
                    fontFamily = AppTokens.FontMono,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                )
                Text(
                    text = "Hotspot gateways are detected automatically. Only edit this if your laptop is on a shared router.",
                    color = StitchTextMuted,
                    fontFamily = AppTokens.FontSans,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(modifier = Modifier.weight(1.7f)) {
                        Text("HOST IP", color = StitchTextMuted, fontFamily = AppTokens.FontMono, fontSize = 9.sp)
                        Spacer(Modifier.height(4.dp))
                        SimpleInputField(
                            value = hostInput,
                            onValueChange = { hostInput = it; errorText = null },
                            placeholder = "192.168.137.1",
                            keyboardType = KeyboardType.Uri
                        )
                    }
                    Column(modifier = Modifier.weight(0.8f)) {
                        Text("PORT", color = StitchTextMuted, fontFamily = AppTokens.FontMono, fontSize = 9.sp)
                        Spacer(Modifier.height(4.dp))
                        SimpleInputField(
                            value = portInput,
                            onValueChange = { portInput = it.filter(Char::isDigit).take(5); errorText = null },
                            placeholder = "8000",
                            keyboardType = KeyboardType.Number
                        )
                    }
                }

                Column {
                    Text("DEVICE NAME", color = StitchTextMuted, fontFamily = AppTokens.FontMono, fontSize = 9.sp)
                    Spacer(Modifier.height(4.dp))
                    SimpleInputField(
                        value = workerInput,
                        onValueChange = { workerInput = it },
                        placeholder = "Inspector Phone"
                    )
                }

                errorText?.let { err ->
                    Text(text = err, color = StitchRed, fontFamily = AppTokens.FontMono, fontSize = 10.sp)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = AppTokens.ShapeButton,
                        border = BorderStroke(1.dp, StitchBorderBright),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = StitchWhite),
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp)
                    ) {
                        Text("CANCEL", fontFamily = AppTokens.FontMono, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                    }
                    Button(
                        onClick = {
                            val validated = GatewayAddressValidator.validate(hostInput, portInput)
                            if (validated is GatewayValidationResult.Invalid) {
                                errorText = validated.reason
                            } else {
                                val valid = validated as GatewayValidationResult.Valid
                                onSave(valid.normalizedHost, valid.port, workerInput.trim(), valid.useHttps)
                            }
                        },
                        shape = AppTokens.ShapeButton,
                        colors = ButtonDefaults.buttonColors(containerColor = StitchWhite, contentColor = StitchBlack),
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp)
                    ) {
                        Text("SAVE", fontFamily = AppTokens.FontMono, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun SimpleInputField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    keyboardType: KeyboardType = KeyboardType.Text
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(40.dp)
            .background(Color(0xFF0A0A0C))
            .border(BorderStroke(1.dp, StitchBorderBright))
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        if (value.isEmpty()) {
            Text(
                text = placeholder,
                color = Color(0xFF52525B),
                fontFamily = AppTokens.FontMono,
                fontSize = 11.sp
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            textStyle = TextStyle(
                color = StitchWhite,
                fontFamily = AppTokens.FontMono,
                fontSize = 12.sp
            ),
            cursorBrush = SolidColor(StitchWhite),
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
            modifier = Modifier.fillMaxWidth()
        )
    }
}
