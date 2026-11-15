/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui

import android.net.Uri
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.ui.components.NavItem
import com.fakhrads.zeroengine.ui.screens.AboutScreen
import com.fakhrads.zeroengine.ui.screens.AddGameScreen
import com.fakhrads.zeroengine.ui.screens.AppProfilesScreen
import com.fakhrads.zeroengine.ui.screens.ChargingScreen
import com.fakhrads.zeroengine.ui.screens.DebugScreen
import com.fakhrads.zeroengine.ui.screens.FloatingAppsScreen
import com.fakhrads.zeroengine.ui.screens.ExpertScreen
import com.fakhrads.zeroengine.ui.screens.GameScreen
import com.fakhrads.zeroengine.ui.screens.GamesScreen
import com.fakhrads.zeroengine.ui.screens.HomeScreen
import com.fakhrads.zeroengine.ui.screens.MonitorScreen
import com.fakhrads.zeroengine.ui.screens.PanelScreen
import com.fakhrads.zeroengine.ui.screens.PerformanceScreen
import com.fakhrads.zeroengine.ui.screens.TemperatureScreen
import com.fakhrads.zeroengine.ui.screens.WetTouchScreen

object Routes {
    const val HOME = "home"
    const val GAMES = "games"
    const val PERFORMANCE = "performance"
    const val CHARGING = "charging"
    const val GAME = "game/{pkg}"
    const val ADD_GAME = "add_game"
    const val FLOATING_APPS = "floating_apps"
    const val APP_PROFILES = "app_profiles"
    const val TEMPERATURES = "temperatures"
    const val MONITOR = "monitor"
    const val PANEL = "panel"
    const val EXPERT = "expert"
    const val WET_TOUCH = "wet_touch"
    const val DEBUG = "debug"
    const val ABOUT = "about"

    fun game(pkg: String) = "game/" + Uri.encode(pkg)
}

/** What the main screens need to draw the toolbar and move between each other. */
class TabNav(val items: List<NavItem>, val current: String, val navigate: (String) -> Unit)

@Composable
private fun rememberTabNav(nav: NavHostController): TabNav {
    val entry by nav.currentBackStackEntryAsState()
    val items = listOf(
        NavItem(Routes.HOME, Icons.Default.Home, stringResource(R.string.nav_home)),
        NavItem(Routes.GAMES, Icons.Default.SportsEsports, stringResource(R.string.nav_games)),
        NavItem(Routes.PERFORMANCE, Icons.Default.Speed, stringResource(R.string.nav_performance)),
        NavItem(Routes.CHARGING, Icons.Default.BatteryChargingFull, stringResource(R.string.nav_charging)),
    )
    return TabNav(items, entry?.destination?.route ?: Routes.HOME) { route ->
        nav.navigate(route) {
            popUpTo(Routes.HOME) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }
}

@Composable
fun ZeroNavHost(onTouchTest: () -> Unit, initialRoute: String? = null) {
    val nav = rememberNavController()
    // A screen asked for from outside the app (the Quick Settings tile), opened over Home once
    LaunchedEffect(initialRoute) {
        if (initialRoute == Routes.PANEL) nav.navigate(initialRoute) { launchSingleTop = true }
    }
    val back: () -> Unit = { nav.popBackStack() }
    val open: (String) -> Unit = { nav.navigate(it) { launchSingleTop = true } }
    NavHost(navController = nav, startDestination = Routes.HOME) {
        composable(Routes.HOME) { HomeScreen(rememberTabNav(nav), open, onTouchTest) }
        composable(Routes.GAMES) { GamesScreen(rememberTabNav(nav), open) }
        composable(Routes.PERFORMANCE) { PerformanceScreen(rememberTabNav(nav), open) }
        composable(Routes.CHARGING) { ChargingScreen(rememberTabNav(nav)) }
        composable(Routes.GAME) { entry ->
            val pkg = entry.arguments?.getString("pkg")
            if (pkg == null) back() else GameScreen(pkg, back)
        }
        composable(Routes.ADD_GAME) { AddGameScreen(back) }
        composable(Routes.FLOATING_APPS) { FloatingAppsScreen(back) }
        composable(Routes.APP_PROFILES) { AppProfilesScreen(back) }
        composable(Routes.TEMPERATURES) { TemperatureScreen(back) }
        composable(Routes.MONITOR) { MonitorScreen(back, open) }
        composable(Routes.PANEL) { PanelScreen(back, open) }
        composable(Routes.EXPERT) { ExpertScreen(back) }
        composable(Routes.WET_TOUCH) { WetTouchScreen(back) }
        composable(Routes.DEBUG) { DebugScreen(back) }
        composable(Routes.ABOUT) { AboutScreen(back) }
    }
}
