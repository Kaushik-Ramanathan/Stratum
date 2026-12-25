package com.stratum.navigation

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.stratum.ui.theme.Motion
import com.stratum.ui.theme.LocalTabReselection
import kotlinx.coroutines.flow.MutableSharedFlow
import com.stratum.ui.theme.Ink
import com.stratum.ui.theme.ambientSurface
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.*
import com.stratum.alert.AlertManager
import com.stratum.data.db.StratumDatabase
import com.stratum.sync.SyncManager
import com.stratum.ui.camera.CameraScreen
import com.stratum.ui.chat.ChatScreen
import com.stratum.ui.components.NavTab
import com.stratum.ui.components.StratumBottomNav
import com.stratum.ui.correction.CorrectionHistoryScreen
import com.stratum.ui.home.HomeScreen
import com.stratum.ui.sync.SyncScreen
import com.stratum.ui.training.TrainingScreen

object Routes {
    const val HOME = "home"
    const val CAMERA = "camera"
    const val CORRECTION_HISTORY = "correction_history"
    const val TRAINING = "training"
    const val SYNC = "sync"
    const val CHAT = "chat"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppNavigation(navController: NavHostController) {
    val context = LocalContext.current
    val entry by navController.currentBackStackEntryAsState()
    val current = NavTab.entries.find { it.route == entry?.destination?.route }
    val pending by remember { SyncManager.getInstance(context).pendingQueueCount }.collectAsState()
    val alert by remember { AlertManager.getInstance(context).activeAlert }.collectAsState()
    val staged by remember { StratumDatabase.getInstance(context).correctionDao().observeUnusedCount() }
        .collectAsState(initial = 0)

    val repeats = remember { MutableSharedFlow<String>(extraBufferCapacity = 1) }
    fun navigateTab(tab: NavTab) {
        if (tab == current) {
            repeats.tryEmit(tab.route)
            return
        }
        navController.navigate(tab.route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }
    val back: () -> Unit = { navController.popBackStack() }
    Scaffold(
        modifier = Modifier.ambientSurface(), containerColor = Color.Transparent, contentColor = Ink,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (current != null && !WindowInsets.isImeVisible) {
                StratumBottomNav(current, pending, alert != null, staged, ::navigateTab)
            }
        }
    ) { padding ->
        CompositionLocalProvider(LocalTabReselection provides repeats) {
            NavHost(navController, startDestination = Routes.HOME,
                modifier = Modifier.padding(padding).consumeWindowInsets(padding).imePadding(),
                enterTransition = {
                    val direction = slideDirection(initialState.destination.route, targetState.destination.route)
                    fadeIn(tween(Motion.Shift)) + slideInHorizontally(tween(Motion.Shift)) { direction * it / 14 }
                },
                exitTransition = {
                    val direction = slideDirection(initialState.destination.route, targetState.destination.route)
                    fadeOut(tween(Motion.Quick)) + slideOutHorizontally(tween(Motion.Shift)) { -direction * it / 18 }
                }
            ) {
                composable(Routes.HOME) {
                    HomeScreen(
                        onInspect = { navigateTab(NavTab.CAMERA) },
                        onSync = { navigateTab(NavTab.SYNC) }
                    )
                }
                composable(Routes.CAMERA) { CameraScreen(back) }
                composable(Routes.CORRECTION_HISTORY) {
                    CorrectionHistoryScreen(onAdapt = { navController.navigate(Routes.TRAINING) })
                }
                composable(Routes.TRAINING) { TrainingScreen(back) }
                composable(Routes.SYNC) { SyncScreen() }
                composable(Routes.CHAT) { ChatScreen(onBack = back, onInspect = { navigateTab(NavTab.CAMERA) }) }
            }
        }
    }
}

// Drill into inspection and training from the right, return to their parent from the left.
private fun slideDirection(from: String?, to: String?): Int {
    val start = NavTab.entries.firstOrNull { it.route == from }?.ordinal ?: NavTab.entries.size
    val end = NavTab.entries.firstOrNull { it.route == to }?.ordinal ?: NavTab.entries.size
    return end.compareTo(start)
}
