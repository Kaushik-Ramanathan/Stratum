package com.stratum.ui.home

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.stratum.StratumApp
import com.stratum.sync.SyncManager
import com.stratum.transport.ConnectedGatewayDevice
import com.stratum.ui.session.SessionScreen
import com.stratum.ui.theme.*

@Composable
fun HomeScreen(onInspect: () -> Unit, onSync: () -> Unit) {
    val app = StratumApp.instance
    val sync = remember { SyncManager.getInstance(app) }
    val devices by sync.connectedDevices.collectAsState()
    val settings by sync.gatewaySettings.collectAsState()
    val team = remember(devices) { devices.filter { it.deviceId != app.deviceId } }
    var inviting by remember { mutableStateOf(false) }
    var member by remember { mutableStateOf<ConnectedGatewayDevice?>(null) }

    SessionScreen(onInspect, onSync) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState(), flingBehavior = smoothFling()),
            horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            Column(Modifier.clickable { inviting = true }, horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(52.dp).background(Panel, CircleShape).drawBehind {
                    val edge = 1.3.dp.toPx()
                    drawCircle(MutedInk, size.minDimension / 2 - edge,
                        style = Stroke(edge, pathEffect = PathEffect.dashPathEffect(
                            floatArrayOf(5.dp.toPx(), 4.dp.toPx()))))
                }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Add, null, Modifier.size(26.dp))
                }
                Detail("Add member", Modifier.padding(top = 6.dp))
            }
            Column(Modifier.width(60.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(52.dp).background(Raised, CircleShape)
                    .border(1.dp, ControlEdge, CircleShape), contentAlignment = Alignment.Center) {
                    val name = settings.workerDisplayName.trim()
                    if (name.isEmpty()) Icon(Icons.Filled.Person, null, Modifier.size(28.dp), tint = MutedInk)
                    else Text(name.take(1).uppercase(), style = MaterialTheme.typography.titleLarge)
                }
                Detail("You", Modifier.padding(top = 6.dp))
            }
            team.forEach { device ->
                val name = device.workerName.ifBlank { device.workerId }
                Column(Modifier.width(60.dp).clickable { member = device },
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(52.dp).background(Selection, CircleShape)
                        .border(1.dp, ControlEdge, CircleShape), contentAlignment = Alignment.Center) {
                        Text(name.split(' ').filter { it.isNotBlank() }.take(2)
                            .joinToString("") { it.take(1) }.uppercase(), color = Signal,
                            style = MaterialTheme.typography.titleMedium)
                    }
                    Text(name, Modifier.padding(top = 6.dp), color = Steel, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    if (inviting) {
        AlertDialog(onDismissRequest = { inviting = false }, title = { Text("Add member") },
            text = {
                Column(Modifier.smoothScroll(), verticalArrangement = Arrangement.spacedBy(Gap)) {
                    Text("On the other device, connect to the same Wi-Fi and open Sync in Stratum. Both devices must use the same gateway.")
                    if (settings.host.isNotBlank()) Detail("${settings.host}:${settings.port}")
                }
            }, confirmButton = { TextButton(onClick = { inviting = false; onSync() }) { Text("Open Sync") } },
            dismissButton = { TextButton(onClick = { inviting = false }) { Text("Close") } })
    }
    member?.let { peer ->
        AlertDialog(onDismissRequest = { member = null },
            title = { Text(peer.workerName.ifBlank { peer.workerId }) },
            text = { Text("${peer.deviceName}  ·  ${peer.status.replace('_', ' ').lowercase()}") },
            confirmButton = { TextButton(onClick = { member = null }) { Text("Done") } })
    }
}
