package com.stratum.ui.home

import androidx.compose.foundation.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.stratum.StratumApp
import com.stratum.sync.SyncManager
import com.stratum.ui.components.StratumBrandLogo
import com.stratum.ui.session.SessionScreen
import com.stratum.ui.theme.*

@Composable
fun HomeScreen(onInspect: () -> Unit, onSync: () -> Unit) {
    val state by remember { SyncManager.getInstance(StratumApp.instance).connectivityState }.collectAsState()
    Column(Modifier.fillMaxSize()) {
        WorkspaceHeader("Stratum", leading = { StratumBrandLogo() }) {
            Box(Modifier.heightIn(min = Touch).clip(CircleShape).clickable(onClickLabel = "Open sync", onClick = onSync)
                .padding(horizontal = 6.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                Box(Modifier.background(Field, CircleShape).border(1.dp, Line, CircleShape)
                    .padding(horizontal = 13.dp, vertical = 8.dp)) {
                    GatewayStatus(state)
                }
            }
        }
        SessionScreen(onInspect)
    }
}
