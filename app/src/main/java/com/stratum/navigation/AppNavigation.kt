package com.stratum.navigation

import androidx.compose.runtime.Composable
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable

/** Route constants */
object Routes {
    const val HOME = "home"
    const val CAMERA = "camera"
    const val CORRECTION_HISTORY = "correction_history"
    const val TRAINING = "training"
    const val SYNC = "sync"
    const val SESSION = "session"
    const val CHAT = "chat"
}

@Composable
fun AppNavigation(navController: NavHostController) {
    fun navigateTab(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    NavHost(
        navController = navController,
        startDestination = Routes.HOME
    ) {
        composable(Routes.HOME) {
            com.stratum.ui.home.HomeScreen(
                onNavigateToCamera = { navigateTab(Routes.CAMERA) },
                onNavigateToCorrectionHistory = { navigateTab(Routes.CORRECTION_HISTORY) },
                onNavigateToTraining = { navigateTab(Routes.TRAINING) },
                onNavigateToSync = { navigateTab(Routes.SYNC) },
                onNavigateToSession = { navController.navigate(Routes.SESSION) },
                onNavigateToChat = { navigateTab(Routes.CHAT) }
            )
        }

        composable(Routes.CAMERA) {
            com.stratum.ui.camera.CameraScreen(
                onBack = { navController.popBackStack() },
                onNavigateToHome = { navigateTab(Routes.HOME) },
                onOpenCorrections = { navigateTab(Routes.CORRECTION_HISTORY) },
                onNavigateToTraining = { navigateTab(Routes.TRAINING) },
                onNavigateToSync = { navigateTab(Routes.SYNC) },
                onNavigateToChat = { navigateTab(Routes.CHAT) }
            )
        }

        composable(Routes.CORRECTION_HISTORY) {
            com.stratum.ui.correction.CorrectionHistoryScreen(
                onBack = { navController.popBackStack() },
                onNavigateToHome = { navigateTab(Routes.HOME) },
                onNavigateToCamera = { navigateTab(Routes.CAMERA) },
                onNavigateToTraining = { navigateTab(Routes.TRAINING) },
                onNavigateToSync = { navigateTab(Routes.SYNC) },
                onNavigateToChat = { navigateTab(Routes.CHAT) }
            )
        }

        composable(Routes.TRAINING) {
            com.stratum.ui.training.TrainingScreen(
                onBack = { navController.popBackStack() },
                onNavigateToHome = { navigateTab(Routes.HOME) },
                onNavigateToCamera = { navigateTab(Routes.CAMERA) },
                onNavigateToLogs = { navigateTab(Routes.CORRECTION_HISTORY) },
                onNavigateToSync = { navigateTab(Routes.SYNC) },
                onNavigateToChat = { navigateTab(Routes.CHAT) }
            )
        }

        composable(Routes.SYNC) {
            com.stratum.ui.sync.SyncScreen(
                onBack = { navController.popBackStack() },
                onNavigateToHome = { navigateTab(Routes.HOME) },
                onNavigateToCamera = { navigateTab(Routes.CAMERA) },
                onNavigateToLogs = { navigateTab(Routes.CORRECTION_HISTORY) },
                onNavigateToTraining = { navigateTab(Routes.TRAINING) },
                onNavigateToChat = { navigateTab(Routes.CHAT) }
            )
        }

        composable(Routes.SESSION) {
            com.stratum.ui.session.SessionScreen(
                onBack = { navController.popBackStack() }
            )
        }

        composable(Routes.CHAT) {
            com.stratum.ui.chat.ChatScreen(
                onBack = { navController.popBackStack() },
                onNavigateToHome = { navigateTab(Routes.HOME) },
                onNavigateToCamera = { navigateTab(Routes.CAMERA) },
                onNavigateToLogs = { navigateTab(Routes.CORRECTION_HISTORY) },
                onNavigateToTraining = { navigateTab(Routes.TRAINING) },
                onNavigateToSync = { navigateTab(Routes.SYNC) }
            )
        }
    }
}
