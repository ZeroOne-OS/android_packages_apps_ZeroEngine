/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.ViewQuilt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import org.zeroone.support.expressive.LocalAnimationsEnabled
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.ui.components.NavItem
import com.fakhrads.zeroengine.ui.screens.AboutScreen
import com.fakhrads.zeroengine.ui.screens.AddGameScreen
import com.fakhrads.zeroengine.ui.screens.AiSummaryScreen
import com.fakhrads.zeroengine.ui.screens.AppProfilesScreen
import com.fakhrads.zeroengine.ui.screens.DebugScreen
import com.fakhrads.zeroengine.ui.screens.DeviceAiScreen
import com.fakhrads.zeroengine.ui.screens.ExpertScreen
import com.fakhrads.zeroengine.ui.screens.FloatingAppsScreen
import com.fakhrads.zeroengine.ui.screens.GameScreen
import com.fakhrads.zeroengine.ui.screens.GamesScreen
import com.fakhrads.zeroengine.ui.screens.MonitorScreen
import com.fakhrads.zeroengine.ui.screens.PanelScreen
import com.fakhrads.zeroengine.ui.screens.PerformanceScreen
import com.fakhrads.zeroengine.ui.screens.TemperatureScreen
import com.fakhrads.zeroengine.ui.screens.WetTouchScreen

object Routes {
    const val GAMES = "games"
    const val AI = "ai"
    const val PERFORMANCE = "performance"

    /** Not a page of this app: BypassCharging has all of it, see [openCharging]. */
    const val CHARGING = "charging"
    const val GAME = "game/{pkg}"
    const val ADD_GAME = "add_game"
    const val FLOATING_APPS = "floating_apps"
    const val AI_SUMMARY = "ai_summary"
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

/** The tab the app opens with. */
private const val HOME = Routes.PERFORMANCE

private val TAB_ROUTES = setOf(Routes.PERFORMANCE, Routes.GAMES, Routes.PANEL, Routes.AI)
private val NavSlideSpec = tween<IntOffset>(durationMillis = 260, easing = FastOutSlowInEasing)
private val NavFadeSpec = tween<Float>(durationMillis = 260, easing = FastOutSlowInEasing)

/** The app that controls the charger, or the Battery page of Settings where it is missing. */
private fun openCharging(context: Context) {
    val app = ComponentName("dev.fakhrads.bypasscharging", "dev.fakhrads.bypasscharging.MainActivity")
    for (intent in listOf(Intent().setComponent(app), Intent(Intent.ACTION_POWER_USAGE_SUMMARY))) {
        if (runCatching { context.startActivity(intent) }.isSuccess) return
    }
}

/** What the main screens need to draw the toolbar and move between each other. */
class TabNav(val items: List<NavItem>, val current: String, val navigate: (String) -> Unit)

@Composable
private fun rememberTabNav(nav: NavHostController): TabNav {
    val entry by nav.currentBackStackEntryAsState()
    val items = listOf(
        NavItem(Routes.PERFORMANCE, Icons.Default.Smartphone, stringResource(R.string.nav_device)),
        NavItem(Routes.GAMES, Icons.Default.SportsEsports, stringResource(R.string.nav_games)),
        NavItem(Routes.PANEL, Icons.Default.ViewQuilt, stringResource(R.string.nav_panel)),
        NavItem(Routes.AI, Icons.Default.AutoAwesome, stringResource(R.string.nav_ai)),
    )
    return TabNav(items, entry?.destination?.route ?: HOME) { route ->
        nav.navigate(route) {
            popUpTo(HOME) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }
}

@Composable
fun ZeroNavHost(onTouchTest: () -> Unit, initialRoute: String? = null) {
    val nav = rememberNavController()
    // A tab asked for from outside the app (the Quick Settings tile), opened once
    LaunchedEffect(initialRoute) {
        if (initialRoute == Routes.PANEL) {
            nav.navigate(initialRoute) {
                popUpTo(HOME) { saveState = true }
                launchSingleTop = true
            }
        }
    }
    val back: () -> Unit = { nav.popBackStack() }
    val context = LocalContext.current
    val open: (String) -> Unit = { route ->
        if (route == Routes.CHARGING) {
            openCharging(context)
        } else {
            nav.navigate(route) { launchSingleTop = true }
        }
    }
    val animate = LocalAnimationsEnabled.current
    // Four tabs: the phone, its games, what shows over a game, and the assistant
    NavHost(
        navController = nav,
        startDestination = HOME,
        enterTransition = {
            if (!animate) {
                EnterTransition.None
            } else if (initialState.destination.route in TAB_ROUTES && targetState.destination.route in TAB_ROUTES) {
                fadeIn(tween(180))
            } else {
                slideIntoContainer(
                    towards = AnimatedContentTransitionScope.SlideDirection.Start,
                    animationSpec = NavSlideSpec,
                )
            }
        },
        exitTransition = {
            if (!animate) {
                ExitTransition.None
            } else if (initialState.destination.route in TAB_ROUTES && targetState.destination.route in TAB_ROUTES) {
                fadeOut(tween(100))
            } else {
                slideOutOfContainer(
                    towards = AnimatedContentTransitionScope.SlideDirection.Start,
                    animationSpec = NavSlideSpec,
                    targetOffset = { it / 4 },
                ) + fadeOut(animationSpec = NavFadeSpec, targetAlpha = 0.65f)
            }
        },
        popEnterTransition = {
            if (!animate) {
                EnterTransition.None
            } else if (initialState.destination.route in TAB_ROUTES && targetState.destination.route in TAB_ROUTES) {
                fadeIn(tween(180))
            } else {
                slideIntoContainer(
                    towards = AnimatedContentTransitionScope.SlideDirection.End,
                    animationSpec = NavSlideSpec,
                    initialOffset = { it / 4 },
                ) + fadeIn(animationSpec = NavFadeSpec, initialAlpha = 0.65f)
            }
        },
        popExitTransition = {
            if (!animate) {
                ExitTransition.None
            } else if (initialState.destination.route in TAB_ROUTES && targetState.destination.route in TAB_ROUTES) {
                fadeOut(tween(100))
            } else {
                slideOutOfContainer(
                    towards = AnimatedContentTransitionScope.SlideDirection.End,
                    animationSpec = NavSlideSpec,
                )
            }
        },
    ) {
        composable(Routes.GAMES) { GamesScreen(rememberTabNav(nav), open) }
        composable(Routes.AI) { DeviceAiScreen(rememberTabNav(nav), open) }
        composable(Routes.PANEL) { PanelScreen(open = open, tabs = rememberTabNav(nav)) }
        composable(Routes.PERFORMANCE) { PerformanceScreen(rememberTabNav(nav), open, onTouchTest) }
        composable(Routes.GAME) { entry ->
            val pkg = entry.arguments?.getString("pkg")
            if (pkg == null) back() else GameScreen(pkg, back)
        }
        composable(Routes.ADD_GAME) { AddGameScreen(back) }
        composable(Routes.FLOATING_APPS) { FloatingAppsScreen(back) }
        composable(Routes.AI_SUMMARY) { AiSummaryScreen(back) }
        composable(Routes.APP_PROFILES) { AppProfilesScreen(back) }
        composable(Routes.TEMPERATURES) { TemperatureScreen(back) }
        composable(Routes.MONITOR) { MonitorScreen(back, open) }
        composable(Routes.EXPERT) { ExpertScreen(back) }
        composable(Routes.WET_TOUCH) { WetTouchScreen(back) }
        composable(Routes.DEBUG) { DebugScreen(back) }
        composable(Routes.ABOUT) { AboutScreen(back, open) }
    }
}
