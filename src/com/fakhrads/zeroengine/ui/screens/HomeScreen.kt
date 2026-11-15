/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Monitor
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.ViewQuilt
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.games.GameRegistry
import com.fakhrads.zeroengine.kprofiles.KProfiles
import com.fakhrads.zeroengine.thermal.Temperatures
import com.fakhrads.zeroengine.ui.Routes
import com.fakhrads.zeroengine.ui.TabNav
import com.fakhrads.zeroengine.ui.components.HeroCard
import com.fakhrads.zeroengine.ui.components.HeroStat
import com.fakhrads.zeroengine.ui.components.NavRow
import com.fakhrads.zeroengine.ui.components.StatusChip
import com.fakhrads.zeroengine.ui.components.SettingsCard
import com.fakhrads.zeroengine.ui.components.TabScaffold
import com.fakhrads.zeroengine.ui.kprofilesLabel
import com.fakhrads.zeroengine.ui.rememberGamesVersion
import com.fakhrads.zeroengine.ui.rememberPolled
import com.fakhrads.zeroengine.ui.rememberPrefsVersion
import com.fakhrads.zeroengine.ui.thermalLabel

private const val HERO_REFRESH_MS = 3000L

@Composable
fun HomeScreen(tabs: TabNav, open: (String) -> Unit, onTouchTest: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { EnginePrefs(context) }
    val registry = remember { GameRegistry(context) }
    // Read on every change so the hero and the tiles follow the engine and the game panel
    rememberPrefsVersion()
    // Read here, in the screen's own scope, and used below by name. Read inside the items they
    // were not subscribed to anything, so a tile followed a tap only when the temperature poll
    // happened to recompose the screen, up to three seconds later.
    val thermalMode = prefs.thermalMode
    val kprofilesMode = prefs.kprofilesMode
    val overlayOn = prefs.overlayEnabled
    val gamesVersion = rememberGamesVersion(registry)
    val gameCount = remember(gamesVersion) { registry.games().size }
    val temps = rememberPolled(HERO_REFRESH_MS, Temperatures.Summary(null, null, null)) {
        Temperatures.summary(context.applicationContext)
    }
    val unknown = stringResource(R.string.temp_unknown)
    var menu by remember { mutableStateOf(false) }

    TabScaffold(
        title = stringResource(R.string.app_name),
        navItems = tabs.items,
        currentRoute = tabs.current,
        onNavigate = tabs.navigate,
        actions = {
            IconButton(onClick = { open(Routes.ABOUT) }) {
                Icon(Icons.Default.Info, contentDescription = stringResource(R.string.about_title))
            }
            IconButton(onClick = { menu = true }) {
                Icon(Icons.Default.MoreVert, contentDescription = null)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.touch_test_title)) },
                    leadingIcon = { Icon(Icons.Default.TouchApp, contentDescription = null) },
                    onClick = {
                        menu = false
                        onTouchTest()
                    }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.debug_title)) },
                    leadingIcon = { Icon(Icons.Default.Tune, contentDescription = null) },
                    onClick = {
                        menu = false
                        open(Routes.DEBUG)
                    }
                )
            }
        }
    ) {
        item {
            HeroCard(
                title = stringResource(
                    kprofilesLabel(KProfiles.forThermalMode(thermalMode) ?: kprofilesMode)
                ),
                subtitle = stringResource(R.string.hero_status_subtitle),
                icon = Icons.Default.Memory,
                active = true,
                stats = listOf(
                    HeroStat(stringResource(R.string.hero_stat_battery), Temperatures.format(temps.battery, unknown)),
                    HeroStat(stringResource(R.string.hero_stat_board), Temperatures.format(temps.board, unknown)),
                    HeroStat(stringResource(R.string.hero_stat_cpu), Temperatures.format(temps.cpu, unknown)),
                ),
                chips = listOf(
                    Icons.Default.Thermostat to stringResource(thermalLabel(thermalMode)),
                    Icons.Default.SportsEsports to
                        context.resources.getQuantityString(R.plurals.home_games_count, gameCount, gameCount),
                )
            )
        }

        item {
            SettingsCard(title = stringResource(R.string.overlay_enable_title), icon = Icons.Default.ViewQuilt) {
                if (!overlayOn) {
                    StatusChip(
                        icon = Icons.Default.Info,
                        label = stringResource(R.string.home_panel_off),
                        contentColor = MaterialTheme.colorScheme.error,
                    )
                }
                NavRow(
                    title = stringResource(R.string.overlay_enable_title),
                    summary = stringResource(R.string.home_panel_summary),
                    icon = Icons.Default.ViewQuilt,
                    onClick = { open(Routes.PANEL) }
                )
            }
        }

        item {
            SettingsCard(title = stringResource(R.string.home_shortcuts), icon = Icons.Default.Bolt) {
                NavRow(
                    title = stringResource(R.string.floating_apps_title),
                    summary = stringResource(R.string.floating_apps_summary),
                    icon = Icons.Default.Apps,
                    onClick = { open(Routes.FLOATING_APPS) }
                )
                NavRow(
                    title = stringResource(R.string.monitor_title),
                    summary = stringResource(R.string.monitor_summary),
                    icon = Icons.Default.Monitor,
                    onClick = { open(Routes.MONITOR) }
                )
                NavRow(
                    title = stringResource(R.string.temp_title),
                    summary = stringResource(R.string.temp_summary),
                    icon = Icons.Default.Whatshot,
                    onClick = { open(Routes.TEMPERATURES) }
                )
                NavRow(
                    title = stringResource(R.string.touch_settings_title),
                    summary = stringResource(R.string.touch_settings_summary),
                    icon = Icons.Default.WaterDrop,
                    onClick = { open(Routes.WET_TOUCH) }
                )
                NavRow(
                    title = stringResource(R.string.nav_performance),
                    summary = stringResource(R.string.home_performance_summary),
                    icon = Icons.Default.Speed,
                    onClick = { tabs.navigate(Routes.PERFORMANCE) }
                )
            }
        }
    }
}
