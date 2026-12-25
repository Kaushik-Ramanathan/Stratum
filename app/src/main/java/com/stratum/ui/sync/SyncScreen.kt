package com.stratum.ui.sync

import android.Manifest
import android.os.Build
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.animation.core.tween
import com.stratum.navigation.Routes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.google.accompanist.permissions.*
import com.stratum.StratumApp
import com.stratum.data.model.SyncStatus
import com.stratum.sync.SyncManager
import com.stratum.transport.*
import com.stratum.ui.theme.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun SyncScreen() {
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

    fun scan() {
        if (!hasLocationPermission) scanPermissionState.launchMultiplePermissionRequest()
        else {
            wifiManager.refreshWifiState()
            wifiManager.startScan()
        }
    }

    val scroll = rememberScrollState()
    OnTabReselected(Routes.SYNC) { scroll.animateScrollTo(0, tween(360)) }
    var showNetworks by remember { mutableStateOf(false) }
    var networkTop by remember { mutableIntStateOf(0) }
    val address = gatewaySettings.host.ifBlank { connectedGatewayIp.orEmpty() }
    val connection = when (connectivityState) {
        ConnectivityState.CONNECTED -> "Connected"
        ConnectivityState.OFFLINE -> "Offline"
        ConnectivityState.LIMITED_CONNECTIVITY -> "Limited"
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().smoothScroll(scroll).padding(vertical = 10.dp)) {
        PageHeading("Local Sync", "Gateway", Modifier.padding(horizontal = Gutter)) {
            RoundTool(Icons.Outlined.Settings, "Gateway settings") { showServerDialog = true }
        }
        Spacer(Modifier.height(30.dp))
        Column(Modifier.fillMaxWidth().padding(horizontal = Gutter).inspectionPanel().padding(23.dp)) {
            Text(if (pendingQueueCount == 0) "Nothing queued" else countLabel(pendingQueueCount, "Queued Item"),
                style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(5.dp))
            Text("$connection  ·  " + address.ifBlank { "Local gateway" }, color = Steel,
                style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(24.dp))
            val busy = isSyncingNow || syncStatus == SyncStatus.TRANSFERRING
            Primary(if (busy) "Syncing…" else "Sync Now", Modifier.fillMaxWidth(), Icons.Outlined.Sync, busy = busy) {
                isSyncingNow = true
                scope.launch {
                    try {
                        val ok = syncManager.syncNow()
                        wifiManager.setInfoMessage(
                            message = when {
                                ok -> "Sync complete"
                                !isWifiConnected && !isGatewayConnected -> "Connect to the gateway’s Wi-Fi network."
                                else -> "No sync server found on this network."
                            }, isError = !ok
                        )
                    } finally {
                        isSyncingNow = false
                    }
                }
            }
            Spacer(Modifier.height(Gap))
            Secondary(if (isAppManagedConnection) "Disconnect" else "Change Wi-Fi", Modifier.fillMaxWidth()) {
                if (isAppManagedConnection || isWifiConnected) wifiManager.disconnect(context)
                else wifiManager.openWifiPanel(context)
            }
        }
        connectingSsid?.let { Loading("Connecting to $it…") }
        feedbackMessage?.let { msg ->
            Spacer(Modifier.height(Gap))
            Notice(msg.text, if (msg.isError) Tone.Urgent else Tone.Info) { wifiManager.clearFeedback() }
        }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = Gutter)
            .onGloballyPositioned { networkTop = it.positionInParent().y.toInt() }
            .darkRow(showNetworks).clickable {
                showNetworks = !showNetworks
            }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Wi-Fi Network", style = MaterialTheme.typography.titleMedium)
                Detail(connectedSsid?.takeIf { it.isNotBlank() } ?: if (isWifiEnabled) "View available networks" else "Wi-Fi off")
            }
            ExpandArrow(showNetworks)
        }
        Reveal(showNetworks, onRevealed = {
            if (!scroll.isScrollInProgress) scroll.animateScrollTo(networkTop, tween(350))
        }) {
            Column(Modifier.fillMaxWidth().padding(Gutter), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Detail(if (address.isBlank()) "Automatic gateway discovery" else "$address:${gatewaySettings.port}")
                Detail(countLabel(otherDevicesCount, "other device"))
                connectedRssi?.let { Detail("Signal · $it dBm") }
                Detail(gatewaySettings.workerDisplayName.ifBlank { app.workerId })
            }
            when {
                !isWifiEnabled -> Prerequisite("Enable Wi-Fi to find a local gateway.", "Enable Wi-Fi") {
                    wifiManager.requestEnableWifi(context)
                }
                !hasLocationPermission -> Prerequisite("Android needs location access to scan nearby networks.", "Allow access") {
                    scanPermissionState.launchMultiplePermissionRequest()
                }
                !isLocationEnabled -> Prerequisite("Turn on location services to scan for networks.", "Location settings") {
                    wifiManager.openLocationSettings(context)
                }
            }

            if (partitioned.previousNetworks.isNotEmpty()) SectionTitle("Saved networks")
            partitioned.previousNetworks.forEach { item ->
                val ssid = item.saved.ssid
                val status = when {
                    item.isConnected -> "Connected"
                    !item.inRange -> "Out of range"
                    item.saved.hasSavedPassword || !item.effectiveSecurity.isSecured -> "Tap to reconnect"
                    else -> "Password required"
                }
                NetworkRow(ssid, status, wifiSignalIcon(item.signalLevel, item.inRange),
                    item.effectiveSecurity.isSecured, connectingSsid == ssid, onForget = { forgetDialogSsid = ssid }) {
                    when {
                        item.isConnected -> wifiManager.setInfoMessage("Already connected to $ssid")
                        !isWifiEnabled -> wifiManager.requestEnableWifi(context)
                        !item.inRange -> wifiManager.setInfoMessage("$ssid is out of range", isError = true)
                        item.saved.hasSavedPassword || !item.effectiveSecurity.isSecured ||
                            !item.effectiveSecurity.supportsDirectPassphrase ->
                            wifiManager.connectToNetwork(ssid, item.effectiveSecurity, password = null)
                        else -> passwordDialogTarget = ssid to item.effectiveSecurity
                    }
                }
            }

            if (isWifiEnabled) {
                SectionTitle("Nearby networks") {
                    TextButton(enabled = !isScanning, onClick = ::scan) {
                        Text(if (isScanning) "Scanning…" else "Scan")
                    }
                }
                if (partitioned.nearbyNetworks.isEmpty() && hasLocationPermission && isLocationEnabled) {
                    if (isScanning) Loading("Looking for networks…")
                    else Detail("No networks found. Move closer and scan again.", Modifier.padding(horizontal = Gutter))
                }
                partitioned.nearbyNetworks.forEach { network ->
                    NetworkRow(network.ssid, network.security.displayName, wifiSignalIcon(network.signalLevel, true),
                        network.security.isSecured, connectingSsid == network.ssid) {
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
                }
            }
            Secondary("System Wi-Fi settings", Modifier.fillMaxWidth().padding(Gutter), Icons.AutoMirrored.Outlined.OpenInNew) {
                wifiManager.openWifiPanel(context)
            }
        }
    }

    passwordDialogTarget?.let { (ssid, security) ->
        var password by remember(ssid) { mutableStateOf("") }
        var error by remember(ssid) { mutableStateOf<String?>(null) }
        val close = { passwordDialogTarget = null }
        AlertDialog(onDismissRequest = close,
            title = { Text(ssid, style = MaterialTheme.typography.titleLarge) },
            text = {
                Column(Modifier.smoothScroll(), verticalArrangement = Arrangement.spacedBy(Gap)) {
                    Detail(security.displayName)
                    Entry("Wi-Fi password", password, error = error, keyboard = KeyboardType.Password) {
                        password = it
                        error = null
                    }
                }
            },
            confirmButton = {
                Primary("Connect") {
                    error = WifiScanUtils.validatePassphrase(security, password)
                    if (error == null) {
                        close()
                        wifiManager.connectToNetwork(ssid = ssid, security = security, password = password)
                    }
                }
            }, dismissButton = { TextButton(onClick = close) { Text("Cancel") } })
    }
    forgetDialogSsid?.let { ssid ->
        ConfirmAction("Forget network?", "Remove $ssid and its saved credentials from Stratum.", "Forget",
            { forgetDialogSsid = null }) {
            forgetDialogSsid = null
            wifiManager.forgetNetwork(ssid)
        }
    }
        if (showServerDialog) {
            SyncServerSettingsDialog(
                initialHost = (if (gatewaySettings.useHttps) "https://" else "") + gatewaySettings.host.ifBlank { connectedGatewayIp.orEmpty() },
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
                                "Gateway saved · $host:$port"
                            },
                            isError = false
                        )
                    }
                }
            )
        }
    }

@Composable
private fun Prerequisite(text: String, label: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(CautionFill).padding(horizontal = Gutter, vertical = Gap)) {
        Text(text, color = Caution, style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick) { Text(label) }
    }
}

@Composable
private fun NetworkRow(ssid: String, status: String, signal: ImageVector, secured: Boolean,
    busy: Boolean, onForget: (() -> Unit)? = null, connect: () -> Unit) {
    Row(Modifier.background(Field).fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).clickable(enabled = !busy, onClick = connect)
            .padding(start = Gutter, end = Gap, top = Gap, bottom = Gap), verticalAlignment = Alignment.CenterVertically) {
            Icon(signal, null, tint = Steel)
            Column(Modifier.padding(horizontal = Gap).weight(1f)) {
                Text(ssid, style = MaterialTheme.typography.titleMedium)
                Detail(if (busy) "Connecting…" else status)
            }
            if (secured) Icon(Icons.Outlined.Lock, "Secured", Modifier.size(18.dp), tint = Steel)
        }
        if (onForget != null) ToolIcon(Icons.Outlined.DeleteOutline, "Forget $ssid", onForget, Steel)
    }
    HorizontalDivider(color = Line)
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
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Gateway settings", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(Modifier.smoothScroll(), verticalArrangement = Arrangement.spacedBy(Gap)) {
                Entry("Host or local IP", hostInput) { hostInput = it; errorText = null }
                Entry("Port", portInput, keyboard = KeyboardType.Number) {
                    portInput = it.filter(Char::isDigit).take(5)
                    errorText = null
                }
                Entry("Device name", workerInput) { workerInput = it }
                errorText?.let { Notice(it, Tone.Urgent) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        confirmButton = {
            Primary("Save") {
                val validated = GatewayAddressValidator.validate(hostInput, portInput)
                if (validated is GatewayValidationResult.Invalid) {
                    errorText = validated.reason
                } else {
                    val valid = validated as GatewayValidationResult.Valid
                    onSave(valid.normalizedHost, valid.port, workerInput.trim(), valid.useHttps)
                }
            }
        })
}
