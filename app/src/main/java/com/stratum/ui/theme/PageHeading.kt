package com.stratum.ui.theme

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.stratum.R
import com.stratum.StratumApp
import com.stratum.sync.SyncManager

@Composable
fun PageHeading(
    first: String, second: String, modifier: Modifier = Modifier,
    leading: @Composable () -> Unit = { WorkerProfile() },
    actions: @Composable RowScope.() -> Unit
) {
    Column(modifier.fillMaxWidth().padding(top = 18.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            leading()
            Spacer(Modifier.weight(1f))
            actions()
        }
        Spacer(Modifier.height(24.dp))
        Column(Modifier.semantics(mergeDescendants = true) { heading() }) {
            Text(first, style = MaterialTheme.typography.displaySmall, color = Ink)
            Text(second, style = MaterialTheme.typography.headlineLarge, color = Ink)
        }
    }
}

@Composable
fun WorkerProfile() {
    var show by remember { mutableStateOf(false) }
    Box(Modifier.size(52.dp).clip(CircleShape)
        .clickable(role = Role.Button, onClickLabel = "View profile") { show = true }
        .border(1.5.dp, ProfileGold, CircleShape).padding(3.dp).clip(CircleShape).background(ProfileGold)) {
        Icon(painterResource(R.drawable.ic_inspector), "Worker profile", Modifier.fillMaxSize(), tint = Color.Unspecified)
    }
    if (show) {
        val app = StratumApp.instance
        val settings by remember { SyncManager.getInstance(app).gatewaySettings }.collectAsState()
        AlertDialog(onDismissRequest = { show = false },
            title = { Text(settings.workerDisplayName.ifBlank { "This device" }) },
            text = { Column(Modifier.smoothScroll(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(app.workerId)
                Detail("Edit your device name in Sync settings.")
            } },
            confirmButton = { TextButton(onClick = { show = false }) { Text("Done") } })
    }
}
