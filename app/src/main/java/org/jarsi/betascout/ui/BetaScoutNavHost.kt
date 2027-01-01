package org.jarsi.betascout.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.hilt.navigation.compose.hiltViewModel
import org.jarsi.betascout.ui.scan.ScanDestination
import org.jarsi.betascout.ui.scan.ScanStatusViewModel
import org.jarsi.betascout.R
import org.jarsi.betascout.ui.account.AccountScreen
import org.jarsi.betascout.ui.appdetail.AppDetailScreen
import org.jarsi.betascout.ui.applist.AppListScreen
import org.jarsi.betascout.ui.watchlist.WatchlistScreen

object Routes {
    const val SCAN = "scan/{attemptId}"
    const val APPS = "apps"
    const val WATCHLIST = "watchlist"
    const val ACCOUNT = "account"
    const val APP_DETAIL = "apps/{packageName}"
    fun appDetail(packageName: String) = "apps/$packageName"
}

private data class TopLevelDestination(
    val route: String,
    val icon: ImageVector,
    val labelRes: Int,
)

private val topLevelDestinations = listOf(
    TopLevelDestination(Routes.APPS, Icons.AutoMirrored.Filled.List, R.string.tab_apps),
    TopLevelDestination(Routes.WATCHLIST, Icons.Filled.Star, R.string.tab_watchlist),
)

/**
 * @param signInRequested someone asked for the sign-in page (the "sign in again"
 *   notification, or the main screen's "session expired" line through
 *   [onRequestSignIn]): go to the account screen, which opens the page and then
 *   reports back through [onSignInRequestConsumed].
 */
@Composable
fun BetaScoutNavHost(
    signInRequested: Boolean = false,
    onRequestSignIn: () -> Unit = {},
    onSignInRequestConsumed: () -> Unit = {},
) {
    val scan: ScanStatusViewModel = hiltViewModel()
    val navController = rememberNavController()
    fun open(token: String) {
        val top = navController.currentBackStackEntry
        if (top?.arguments?.getString("attemptId") == token ||
            top?.savedStateHandle?.get<String>("bound") == token) return
        navController.navigate("scan/$token")
    }
    val fromStrip: (String) -> Unit = { if (scan.live(it)) open(it) }
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val showBottomBar = topLevelDestinations.any { it.route == currentRoute }

    Scaffold(
        bottomBar = {
            if (showBottomBar) {
                NavigationBar {
                    topLevelDestinations.forEach { destination ->
                        NavigationBarItem(
                            selected = currentRoute == destination.route,
                            onClick = {
                                navController.navigate(destination.route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(destination.icon, contentDescription = null) },
                            label = { Text(stringResource(destination.labelRes)) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = Routes.APPS,
            // padding() alone does not tell children the insets are taken: the
            // screens with their own Scaffold and top bar would add the status
            // and navigation bar heights a second time.
            modifier = Modifier.padding(padding).consumeWindowInsets(padding),
        ) {
            composable(Routes.APPS) {
                AppListScreen(
                    scanViewModel = scan,
                    onOpenScan = fromStrip,
                    onAppClick = { navController.navigate(Routes.appDetail(it)) },
                    onAccountClick = { navController.navigate(Routes.ACCOUNT) },
                    onSignInClick = onRequestSignIn,
                )
            }
            composable(Routes.ACCOUNT) {
                AccountScreen(
                    scanViewModel = scan,
                    onOpenScan = fromStrip,
                    onBack = { navController.popBackStack() },
                    signInRequested = signInRequested,
                    onSignInRequestConsumed = onSignInRequestConsumed,
                )
            }
            composable(Routes.WATCHLIST) {
                WatchlistScreen(
                    onAppClick = { navController.navigate(Routes.appDetail(it)) },
                    scanViewModel = scan,
                    onOpenScan = fromStrip,
                )
            }
            composable(Routes.SCAN) { entry ->
                ScanDestination(scan, onBound = { entry.savedStateHandle["bound"] = it }, openDetail = { pkg ->
                    if (navController.currentBackStackEntry == entry) navController.navigate(Routes.appDetail(pkg))
                }, back = {
                    if (navController.currentBackStackEntry == entry) navController.popBackStack()
                })
            }
            composable(Routes.APP_DETAIL) {
                AppDetailScreen(onBack = { navController.popBackStack() })
            }
        }
        // Declared after NavHost on purpose: NavHost attaches the graph during
        // composition, and navigating before that throws. singleTop keeps a
        // second tap (or a tap while already in settings) from stacking copies.
        val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
        val admitted by scan.admitted.collectAsState()
        val owner by scan.state.collectAsState()
        val tap by scan.taps.collectAsState()
        LaunchedEffect(admitted, owner.sessionGeneration, lifecycle, signInRequested, tap) {
            if (!signInRequested && lifecycle == Lifecycle.State.RESUMED) {
                val auto = scan.automaticOpen(resumed = true)
                (scan.takeTap() ?: auto)?.let(::open)
            }
        }
        LaunchedEffect(signInRequested) {
            if (signInRequested) {
                navController.navigate(Routes.ACCOUNT) { launchSingleTop = true }
            }
        }
    }
}
