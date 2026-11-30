package com.azaad.app.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.PermanentDrawerSheet
import androidx.compose.material3.PermanentNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.azaad.app.AppContainer
import com.azaad.app.data.preferences.UserPreferences
import com.azaad.app.ui.screens.ActiveSessionScreen
import com.azaad.app.ui.screens.ActivityScreen
import com.azaad.app.ui.screens.ApplicationsScreen
import com.azaad.app.ui.screens.HomeScreen
import com.azaad.app.ui.screens.SettingsScreen
import com.azaad.app.ui.screens.SetupScreen
import com.azaad.app.ui.screens.SignInScreen

private data class NavDestination(
    val route: String,
    val label: String,
    val icon: ImageVector,
)

private val mainDestinations = listOf(
    NavDestination(Routes.Home.route, "Home", Icons.Default.Home),
    NavDestination(Routes.Applications.route, "Applications", Icons.Default.Apps),
    NavDestination(Routes.Activity.route, "Activity", Icons.Default.History),
    NavDestination(Routes.Settings.route, "Settings", Icons.Default.Settings),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppNavigation(
    container: AppContainer,
    widthSizeClass: WindowWidthSizeClass,
) {
    val navController = rememberNavController()
    val authState by container.authRepository.authState.collectAsState()
    val prefs by container.preferencesRepository.preferencesFlow.collectAsState(initial = UserPreferences())
    val runtime by container.stateController.state.collectAsState()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route

    val startRoute = if (authState.isSignedIn) Routes.Home.route else Routes.SignIn.route
    val showMainChrome = authState.isSignedIn &&
        currentRoute != Routes.SignIn.route &&
        currentRoute != Routes.Setup.route

    val navigateTab: (String) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    val navContent: @Composable (Modifier) -> Unit = { contentModifier ->
        Scaffold(
            modifier = contentModifier,
            topBar = {
                if (showMainChrome) {
                    TopAppBar(
                        title = { Text("Azaad") },
                        actions = {
                            IconButton(
                                onClick = { navigateTab(Routes.Settings.route) },
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Settings,
                                    contentDescription = "Open Settings",
                                )
                            }
                        },
                    )
                }
            },
            bottomBar = {
                if (showMainChrome && widthSizeClass == WindowWidthSizeClass.Compact) {
                    NavigationBar {
                        mainDestinations.forEach { dest ->
                            NavigationBarItem(
                                selected = currentRoute == dest.route,
                                onClick = { navigateTab(dest.route) },
                                icon = { Icon(dest.icon, contentDescription = dest.label) },
                                label = { Text(dest.label) },
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                NavHost(
                    navController = navController,
                    startDestination = startRoute,
                ) {
                    composable(Routes.SignIn.route) {
                        SignInScreen(
                            container = container,
                            hasCompletedIntro = prefs.hasCompletedIntro,
                            onSignInSuccess = {
                                val next = if (runtime.readiness.canStartVoiceSession) {
                                    Routes.Home.route
                                } else {
                                    Routes.Setup.route
                                }
                                navController.navigate(next) {
                                    popUpTo(Routes.SignIn.route) { inclusive = true }
                                }
                            },
                        )
                    }
                    composable(Routes.Setup.route) {
                        SetupScreen(
                            container = container,
                            onContinueToHome = {
                                navController.navigate(Routes.Home.route) {
                                    popUpTo(Routes.Setup.route) { inclusive = true }
                                }
                            },
                        )
                    }
                    composable(Routes.Home.route) {
                        HomeScreen(
                            container = container,
                            isWideLayout = widthSizeClass != WindowWidthSizeClass.Compact,
                            onNavigateToSetup = { navController.navigate(Routes.Setup.route) },
                            onNavigateToActiveSession = { navController.navigate(Routes.ActiveSession.route) },
                            onNavigateToActivity = { navigateTab(Routes.Activity.route) },
                        )
                    }
                    composable(Routes.ActiveSession.route) {
                        ActiveSessionScreen(
                            container = container,
                            onSessionEnded = {
                                navController.navigate(Routes.Home.route) {
                                    popUpTo(Routes.ActiveSession.route) { inclusive = true }
                                }
                            },
                        )
                    }
                    composable(Routes.Applications.route) {
                        ApplicationsScreen(container = container)
                    }
                    composable(Routes.Activity.route) {
                        ActivityScreen(container = container)
                    }
                    composable(Routes.Settings.route) {
                        SettingsScreen(
                            container = container,
                            onSignedOut = {
                                navController.navigate(Routes.SignIn.route) {
                                    popUpTo(0) { inclusive = true }
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    if (showMainChrome && widthSizeClass == WindowWidthSizeClass.Expanded) {
        PermanentNavigationDrawer(
            drawerContent = {
                PermanentDrawerSheet(modifier = Modifier.width(240.dp)) {
                    Text(
                        text = "Azaad",
                        modifier = Modifier.padding(20.dp),
                    )
                    mainDestinations.forEach { dest ->
                        NavigationDrawerItem(
                            selected = currentRoute == dest.route,
                            onClick = { navigateTab(dest.route) },
                            icon = { Icon(dest.icon, contentDescription = dest.label) },
                            label = { Text(dest.label) },
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                    }
                }
            },
        ) {
            navContent(Modifier.fillMaxSize())
        }
    } else if (showMainChrome && widthSizeClass == WindowWidthSizeClass.Medium) {
        Row(modifier = Modifier.fillMaxSize()) {
            NavigationRail {
                mainDestinations.forEach { dest ->
                    NavigationRailItem(
                        selected = currentRoute == dest.route,
                        onClick = { navigateTab(dest.route) },
                        icon = { Icon(dest.icon, contentDescription = dest.label) },
                        label = { Text(dest.label) },
                    )
                }
            }
            navContent(Modifier.weight(1f))
        }
    } else {
        navContent(Modifier.fillMaxSize())
    }
}
