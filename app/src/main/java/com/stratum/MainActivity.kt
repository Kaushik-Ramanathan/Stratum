package com.stratum

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.ui.Modifier
import androidx.navigation.compose.rememberNavController
import com.stratum.navigation.AppNavigation
import com.stratum.navigation.Routes
import com.stratum.ui.theme.StratumTheme
import com.stratum.ui.theme.StitchBlack

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Chat
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.stratum.alert.AlertManager
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import com.stratum.alert.DropDetector
import com.stratum.alert.NotificationHelper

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

        enableEdgeToEdge(
            statusBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.BLACK),
            navigationBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.BLACK)
        )

        setContent {
            StratumTheme {
                val context = LocalContext.current
                val navController = rememberNavController()
                val alertManager = remember { AlertManager.getInstance(context) }
                val activeAlert by alertManager.activeAlert.collectAsState()
                val sosCountdown by alertManager.sosCountdown.collectAsState()

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(StitchBlack)
                ) {
                    AppNavigation(
                        navController = navController
                    )

                        // Critical Safety Alert Banner (Design Doc Section 1 & 5a: Non-blocking top banner across all screens)
                        activeAlert?.let { alert ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .statusBarsPadding()
                                    .padding(horizontal = com.stratum.ui.theme.AppTokens.Spacing12, vertical = com.stratum.ui.theme.AppTokens.Spacing8)
                                    .align(Alignment.TopCenter),
                                shape = com.stratum.ui.theme.AppTokens.ShapeCard,
                                color = Color(0xFF1E0A0A),
                                border = BorderStroke(1.5.dp, com.stratum.ui.theme.DangerRed),
                                tonalElevation = 8.dp
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(com.stratum.ui.theme.AppTokens.Spacing12)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            androidx.compose.material.icons.Icons.Outlined.Warning,
                                            contentDescription = null,
                                            tint = com.stratum.ui.theme.DangerRed,
                                            modifier = Modifier.size(22.dp)
                                        )
                                        Spacer(Modifier.width(com.stratum.ui.theme.AppTokens.Spacing8))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                if (alert.isRemote) "Gateway safety broadcast" else "Critical defect detected",
                                                fontWeight = FontWeight.Medium,
                                                fontSize = 15.sp,
                                                color = com.stratum.ui.theme.DangerRed
                                            )
                                            Text(
                                                if (alert.isRemote) "From: ${alert.senderWorkerId}" else "On-device AI safety trigger",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = com.stratum.ui.theme.NeutralMuted
                                            )
                                        }
                                        com.stratum.ui.theme.StatusBadge(
                                            status = com.stratum.ui.theme.DefectBadgeStatus.CRITICAL,
                                            customLabel = alert.defectClass.ifEmpty { "Critical" }
                                        )
                                    }

                                    Spacer(Modifier.height(com.stratum.ui.theme.AppTokens.Spacing8))

                                    Text(
                                        alert.message,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = com.stratum.ui.theme.NeutralText
                                    )

                                    Spacer(Modifier.height(com.stratum.ui.theme.AppTokens.Spacing12))

                                    // Action buttons (sized >= 52dp primary, >= 44dp secondary, >= 8dp gap)
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(com.stratum.ui.theme.AppTokens.Spacing8)
                                    ) {
                                        OutlinedButton(
                                            onClick = {
                                                alertManager.dismissAlert()
                                                navController.navigate(Routes.CHAT)
                                            },
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(com.stratum.ui.theme.AppTokens.TargetSecondary),
                                            shape = com.stratum.ui.theme.AppTokens.ShapeCard,
                                            border = BorderStroke(1.dp, com.stratum.ui.theme.NeutralBorder),
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = com.stratum.ui.theme.NeutralText)
                                        ) {
                                            Icon(androidx.compose.material.icons.Icons.Outlined.Chat, null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(com.stratum.ui.theme.AppTokens.Spacing8))
                                            Text("View in chat", style = MaterialTheme.typography.bodyMedium)
                                        }

                                        Button(
                                            onClick = { alertManager.dismissAlert() },
                                            modifier = Modifier
                                                .weight(1.2f)
                                                .height(com.stratum.ui.theme.AppTokens.TargetPrimary),
                                            shape = com.stratum.ui.theme.AppTokens.ShapeCard,
                                            colors = ButtonDefaults.buttonColors(containerColor = com.stratum.ui.theme.DangerRed)
                                        ) {
                                            Icon(androidx.compose.material.icons.Icons.Outlined.Check, null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(com.stratum.ui.theme.AppTokens.Spacing8))
                                            Text("Acknowledge", style = MaterialTheme.typography.bodyMedium, color = Color.White)
                                        }
                                    }
                                }
                            }
                        }

                        // 5-Second Emergency SOS Countdown Modal (like Android Emergency SOS with Cross option)
                        sosCountdown?.let { countdown ->
                            Dialog(
                                onDismissRequest = { alertManager.cancelSosCountdown() },
                                properties = DialogProperties(
                                    dismissOnBackPress = true,
                                    dismissOnClickOutside = false,
                                    usePlatformDefaultWidth = false
                                )
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(Color.Black.copy(alpha = 0.88f))
                                        .statusBarsPadding()
                                        .padding(com.stratum.ui.theme.AppTokens.Spacing16),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Surface(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = com.stratum.ui.theme.AppTokens.ShapeCard,
                                        color = Color(0xFF1B0B0B),
                                        border = BorderStroke(2.dp, com.stratum.ui.theme.DangerRed),
                                        tonalElevation = 16.dp
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(20.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally
                                        ) {
                                            // Header: Emergency Title
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.Center
                                            ) {
                                                Icon(
                                                    androidx.compose.material.icons.Icons.Outlined.Warning,
                                                    contentDescription = null,
                                                    tint = com.stratum.ui.theme.DangerRed,
                                                    modifier = Modifier.size(24.dp)
                                                )
                                                Spacer(Modifier.width(com.stratum.ui.theme.AppTokens.Spacing8))
                                                Text(
                                                    "EMERGENCY SOS",
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 16.sp,
                                                    color = com.stratum.ui.theme.DangerRed,
                                                    fontFamily = com.stratum.ui.theme.AppTokens.FontMono
                                                )
                                            }

                                            Spacer(Modifier.height(20.dp))

                                            // Big Circular Countdown Display
                                            Box(
                                                modifier = Modifier
                                                    .size(96.dp)
                                                    .background(Color(0xFF2C0E0E), CircleShape)
                                                    .border(3.dp, com.stratum.ui.theme.DangerRed, CircleShape),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = "${countdown.secondsRemaining}",
                                                    fontWeight = FontWeight.Black,
                                                    fontSize = 48.sp,
                                                    color = Color.White,
                                                    fontFamily = com.stratum.ui.theme.AppTokens.FontMono
                                                )
                                            }

                                            Spacer(Modifier.height(com.stratum.ui.theme.AppTokens.Spacing16))

                                            Text(
                                                text = "Broadcasting SOS in ${countdown.secondsRemaining}s",
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 18.sp,
                                                color = Color.White,
                                                textAlign = TextAlign.Center
                                            )

                                            Spacer(Modifier.height(com.stratum.ui.theme.AppTokens.Spacing8))

                                            Text(
                                                text = "${countdown.triggerReason}.\nIf this is a false alarm, click the cross button below to cancel.",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = com.stratum.ui.theme.NeutralMuted,
                                                textAlign = TextAlign.Center
                                            )

                                            Spacer(Modifier.height(com.stratum.ui.theme.AppTokens.Spacing24))

                                            // Single Prominent Cross Bar / Cancel Button
                                            Button(
                                                onClick = { alertManager.cancelSosCountdown() },
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(54.dp),
                                                shape = com.stratum.ui.theme.AppTokens.ShapeButton,
                                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF333333)),
                                                border = BorderStroke(1.dp, Color(0xFF555555))
                                            ) {
                                                Icon(
                                                    androidx.compose.material.icons.Icons.Outlined.Close,
                                                    contentDescription = "Cancel",
                                                    tint = Color.White,
                                                    modifier = Modifier.size(22.dp)
                                                )
                                                Spacer(Modifier.width(com.stratum.ui.theme.AppTokens.Spacing8))
                                                Text(
                                                    "CANCEL (FALSE ALARM)",
                                                    fontFamily = com.stratum.ui.theme.AppTokens.FontMono,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 14.sp,
                                                    color = Color.White
                                                )
                                            }
                                        }
                                    }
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
