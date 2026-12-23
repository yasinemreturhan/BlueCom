package com.bluecom.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.bluecom.app.ui.home.HomeScreen
import com.bluecom.app.ui.home.HomeViewModel
import com.bluecom.app.ui.lobby.LobbyScreen
import com.bluecom.app.ui.lobby.LobbyViewModel
import com.bluecom.app.ui.nearby.NearbyScreen
import com.bluecom.app.ui.qr.QrScanScreen
import com.bluecom.app.ui.session.SessionScreen
import com.bluecom.app.ui.settings.SettingsScreen

private object Routes {
    const val HOME = "home"
    const val NEARBY = "nearby"
    const val SETTINGS = "settings"
    const val LOBBY = "lobby/{mode}"
    const val SESSION = "session"
    const val SCAN = "scan/{mode}"

    fun lobby(mode: Char) = "lobby/$mode"
    fun scan(mode: Char) = "scan/$mode"
}

@Composable
fun BlueComNavHost() {
    val navController = rememberNavController()
    NavHost(navController = navController, startDestination = Routes.HOME) {
        composable(Routes.HOME) {
            val home: HomeViewModel = hiltViewModel()
            val connected by home.connectedCount.collectAsStateWithLifecycle()
            val active by home.activeSessionName.collectAsStateWithLifecycle()
            val recent by home.recent.collectAsStateWithLifecycle()
            HomeScreen(
                connectedCount = connected,
                activeSessionName = active,
                recent = recent,
                onOpenWalkie = { navController.navigate(if (active != null) Routes.SESSION else Routes.lobby('W')) },
                onOpenTour = { navController.navigate(if (active != null) Routes.SESSION else Routes.lobby('T')) },
                onOpenSession = { navController.navigate(Routes.SESSION) },
                onOpenNearby = { navController.navigate(Routes.NEARBY) },
                onOpenSettings = { navController.navigate(Routes.SETTINGS) },
            )
        }
        composable(Routes.LOBBY) { entry ->
            val mode = entry.arguments?.getString("mode")?.firstOrNull() ?: 'W'
            LobbyScreen(
                onBack = navController::popBackStack,
                onScanQr = { navController.navigate(Routes.scan(mode)) },
                onActive = { navController.toSession() },
            )
        }
        composable(Routes.SCAN) { entry ->
            val lobbyEntry = navController.previousBackStackEntry ?: entry
            val lobby: LobbyViewModel = hiltViewModel(lobbyEntry)
            QrScanScreen(
                onBack = navController::popBackStack,
                onInvite = { invite ->
                    lobby.joinWithInvite(invite)
                    navController.popBackStack()
                },
            )
        }
        composable(Routes.SESSION) {
            SessionScreen(onExit = { navController.popBackStack(Routes.HOME, inclusive = false) })
        }
        composable(Routes.NEARBY) {
            NearbyScreen(onBack = navController::popBackStack)
        }
        composable(Routes.SETTINGS) {
            SettingsScreen(onBack = navController::popBackStack)
        }
    }
}

private fun NavHostController.toSession() {
    navigate(Routes.SESSION) {
        popUpTo(Routes.HOME)
        launchSingleTop = true
    }
}
