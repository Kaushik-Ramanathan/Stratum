package com.stratum

import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.navigation.compose.rememberNavController
import com.stratum.alert.AlertManager
import com.stratum.alert.DropDetector
import com.stratum.alert.NotificationHelper
import com.stratum.navigation.AppNavigation
import com.stratum.navigation.Routes
import com.stratum.ui.theme.*

class MainActivity : ComponentActivity() {

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        android.util.Log.i("MainActivity", "POST_NOTIFICATIONS granted: $isGranted")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Initialize high-priority emergency notification channel
        NotificationHelper.initChannel(this)

        // Start offline-first local Wi-Fi gateway coordinator
        com.stratum.sync.SyncManager.getInstance(this).startSync()

        // Ask for notification permission on Android 13+ (API 33+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        enableEdgeToEdge()
        setContent {
            StratumTheme {
                val nav = rememberNavController()
                val alerts = remember { AlertManager.getInstance(this) }
                val active by alerts.activeAlert.collectAsState()
                val countdown by alerts.sosCountdown.collectAsState()

                Column(Modifier.fillMaxSize().background(Workspace)) {
                    active?.let { alert ->
                        Column(Modifier.background(Workspace).statusBarsPadding().fillMaxWidth()
                            .background(DangerFill).padding(horizontal = 16.dp, vertical = Gap)
                            .semantics { liveRegion = LiveRegionMode.Assertive }) {
                            Text(if (alert.isRemote) "Safety alert · ${alert.senderWorkerId}" else "Safety alert",
                                color = Danger, style = MaterialTheme.typography.titleMedium)
                            if (alert.isRemote && alert.defectClass.isNotBlank()) Detail(alert.defectClass, color = Danger)
                            Text(alert.message, Modifier.heightIn(max = 112.dp).verticalScroll(rememberScrollState())
                                .padding(vertical = 6.dp), color = Ink, style = MaterialTheme.typography.bodyMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(Gap)) {
                                Secondary("Chat", Modifier.weight(1f)) {
                                    alerts.dismissAlert()
                                    nav.navigate(Routes.CHAT) { launchSingleTop = true }
                                }
                                Primary("Acknowledge", Modifier.weight(1.3f), color = Danger) { alerts.dismissAlert() }
                            }
                        }
                    }
                    Box(Modifier.weight(1f).then(if (active != null)
                        Modifier.consumeWindowInsets(WindowInsets.statusBars) else Modifier)) {
                        AppNavigation(nav)
                    }
                }

                countdown?.let { sos ->
                    Dialog(onDismissRequest = { alerts.cancelSosCountdown() },
                        properties = DialogProperties(dismissOnClickOutside = false)) {
                        Column(Modifier.background(Panel, MaterialTheme.shapes.large).padding(Gutter),
                            verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            Text("Emergency SOS", color = Danger, style = MaterialTheme.typography.titleLarge)
                            Text("Broadcast in ${sos.secondsRemaining} s", color = Ink,
                                style = MaterialTheme.typography.headlineMedium)
                            LinearProgressIndicator(progress = { (sos.secondsRemaining / 5f).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(), color = Danger, trackColor = DangerFill)
                            Text(sos.triggerReason, Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                                color = Steel)
                            Primary("Cancel SOS", Modifier.fillMaxWidth(), Icons.Outlined.Close, color = Danger) {
                                alerts.cancelSosCountdown()
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        DropDetector.getInstance(this).startListening()
        com.stratum.sync.SyncManager.getInstance(this).startSync()
        com.stratum.location.LocationTracker.getInstance(this).refreshLocation()
    }

    override fun onPause() {
        super.onPause()
        DropDetector.getInstance(this).stopListening()
    }
}
