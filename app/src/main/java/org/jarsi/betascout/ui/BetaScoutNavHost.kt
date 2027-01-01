package org.jarsi.betascout.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.testTag
import org.jarsi.betascout.ui.search.SearchModel
import org.jarsi.betascout.ui.search.SearchScreen
import org.jarsi.betascout.ui.account.AccountViewModel
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import org.jarsi.betascout.ui.theme.cappedText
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
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.flow.first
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
    const val SEARCH = "search"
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
    TopLevelDestination(Routes.SEARCH, Icons.Filled.Search, R.string.tab_search),
    TopLevelDestination(Routes.ACCOUNT, Icons.Filled.Settings, R.string.account_title),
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
    // The selected tab changes before the previous destination leaves.
    // Expose route patterns only, never package names or scan tokens.
    val visible by navController.visibleEntries.collectAsState()
    fun openDetail(entry: NavBackStackEntry, pkg: String) {
        if (navController.currentBackStackEntry == entry) navController.navigate(Routes.appDetail(pkg))
    }
    fun open(token: String) {
        val top = navController.currentBackStackEntry
        if (top?.arguments?.getString("attemptId") == token ||
            top?.savedStateHandle?.get<String>("bound") == token) return
        navController.navigate("scan/$token")
    }
    val fromStrip: (String) -> Unit = { if (scan.live(it)) open(it) }
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val search: SearchModel = hiltViewModel()
    val account = backStackEntry?.takeIf { currentRoute == Routes.ACCOUNT }?.let {
        hiltViewModel<AccountViewModel>(it)
    }
    val login = account?.state?.collectAsState()?.value?.showLogin == true
    fun select(route: String) {
        // A notification can arrive above several pushed destinations.
        // Never save those as part of the departing tab.
        while (topLevelDestinations.none { it.route == navController.currentDestination?.route }) {
            if (!navController.popBackStack()) return
        }
        if (route == navController.currentDestination?.route) return
        if (route == Routes.SEARCH) search.session.openedTab()
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    Scaffold(
        bottomBar = {
            if (!login && topLevelDestinations.any { it.route == currentRoute }) {
                TabBar(currentRoute, ::select)
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = Routes.APPS,
            // padding() alone does not tell children the insets are taken: the
            // screens with their own Scaffold and top bar would add the status
            // and navigation bar heights a second time.
            modifier = Modifier.padding(padding).consumeWindowInsets(padding)
                .testTag("destinations:" + visible.joinToString(",") { it.destination.route.orEmpty() }),
        ) {
            composable(Routes.APPS) { entry ->
                AppListScreen(
                    scanViewModel = scan,
                    onOpenScan = fromStrip,
                    onAppClick = { pkg -> openDetail(entry, pkg) },
                    onSignInClick = onRequestSignIn,
                )
            }
            composable(Routes.SEARCH) { entry ->
                SearchScreen(search.session) { pkg ->
                    openDetail(entry, pkg)
                }
            }
            composable(Routes.ACCOUNT) { entry ->
                AccountScreen(
                    search = search,
                    scanViewModel = scan,
                    onOpenScan = fromStrip,
                    onBack = null,
                    signInRequested = signInRequested && entry == backStackEntry,
                    onSignInRequestConsumed = onSignInRequestConsumed,
                )
            }
            composable(Routes.WATCHLIST) { entry ->
                WatchlistScreen(
                    onAppClick = { pkg -> openDetail(entry, pkg) },
                    scanViewModel = scan,
                    onOpenScan = fromStrip,
                )
            }
            composable(Routes.SCAN) { entry ->
                ScanDestination(scan, onBound = { entry.savedStateHandle["bound"] = it }, openDetail = { pkg ->
                    openDetail(entry, pkg)
                }, back = {
                    if (navController.currentBackStackEntry == entry) navController.popBackStack()
                })
            }
            composable(Routes.APP_DETAIL) { entry ->
                AppDetailScreen(onBack = {
                    if (navController.currentBackStackEntry == entry) navController.popBackStack()
                })
            }
        }
        // Declared after NavHost on purpose: NavHost attaches the graph during
        // composition, and navigating before that throws. singleTop keeps a
        // second tap (or a tap while already in settings) from stacking copies.
        val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
        val admitted by scan.admitted.collectAsState()
        val owner by scan.state.collectAsState()
        val tap by scan.taps.collectAsState()
        LaunchedEffect(admitted, owner.sessionGeneration, lifecycle, signInRequested, login, tap) {
            if (!signInRequested && !login && lifecycle == Lifecycle.State.RESUMED) {
                val auto = scan.automaticOpen(resumed = true)
                (scan.takeTap() ?: auto)?.let(::open)
            }
        }
        LaunchedEffect(signInRequested) {
            if (signInRequested) {
                select(Routes.ACCOUNT)
                // Settings normally consumes this on resume. A tab change
                // or Back can discard that entry before it ever resumes.
                navController.currentBackStackEntryFlow.first { it.destination.route != Routes.ACCOUNT }
                onSignInRequestConsumed()
            }
        }
    }
}

@Composable
internal fun TabBar(currentRoute: String?, select: (String) -> Unit) {
    NavigationBar(modifier = Modifier.testTag("tabs")) {
        topLevelDestinations.forEach { destination ->
            NavigationBarItem(
                modifier = Modifier.testTag("tab:" + destination.route),
                selected = currentRoute == destination.route,
                onClick = { select(destination.route) },
                icon = { Icon(destination.icon, contentDescription = null) },
                label = {
                    CompositionLocalProvider(LocalDensity provides LocalDensity.current.cappedText(tabLabel = true)) {
                        Text(stringResource(destination.labelRes), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
            )
        }
    }
}
