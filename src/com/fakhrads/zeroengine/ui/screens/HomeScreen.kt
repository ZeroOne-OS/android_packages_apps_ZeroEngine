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
import androidx.compose.material.icons.filled.DoNotDisturbOn
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Monitor
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.ViewQuilt
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import com.fakhrads.zeroengine.ui.components.Choice
import com.fakhrads.zeroengine.ui.components.ChoiceList
import com.fakhrads.zeroengine.ui.components.FeatureTileGrid
import com.fakhrads.zeroengine.ui.components.FeatureTileItem
import com.fakhrads.zeroengine.ui.components.HeroCard
import com.fakhrads.zeroengine.ui.components.HeroStat
import com.fakhrads.zeroengine.ui.components.NavRow
import com.fakhrads.zeroengine.ui.components.SettingsCard
import com.fakhrads.zeroengine.ui.components.TabScaffold
import com.fakhrads.zeroengine.ui.kprofilesLabel
import com.fakhrads.zeroengine.ui.rememberGamesVersion
import com.fakhrads.zeroengine.ui.rememberPolled
import com.fakhrads.zeroengine.ui.rememberPrefsVersion
import com.fakhrads.zeroengine.ui.thermalLabel
import com.fakhrads.zeroengine.wifi.WifiPowerSave

private const val HERO_REFRESH_MS = 3000L

@Composable
fun HomeScreen(tabs: TabNav, open: (String) -> Unit, onTouchTest: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { EnginePrefs(context) }
    val registry = remember { GameRegistry(context) }
    // Read on every change so the hero and the tiles follow the engine and the game panel
    rememberPrefsVersion()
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
                    kprofilesLabel(KProfiles.forThermalMode(prefs.thermalMode) ?: prefs.kprofilesMode)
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
                    Icons.Default.Thermostat to stringResource(thermalLabel(prefs.thermalMode)),
                    Icons.Default.SportsEsports to
                        context.resources.getQuantityString(R.plurals.home_games_count, gameCount, gameCount),
                )
            )
        }

        item {
            FeatureTileGrid(
                title = stringResource(R.string.home_game_tools),
                onLabel = stringResource(R.string.tile_on),
                offLabel = stringResource(R.string.tile_off),
                tiles = listOf(
                    FeatureTileItem(Icons.Default.ViewQuilt, stringResource(R.string.overlay_enable_title),
                        prefs.overlayEnabled) { prefs.overlayEnabled = it },
                    FeatureTileItem(Icons.Default.DoNotDisturbOn, stringResource(R.string.overlay_dnd),
                        prefs.autoDnd) { prefs.autoDnd = it },
                    FeatureTileItem(Icons.Default.Lock, stringResource(R.string.overlay_lock_status_bar),
                        prefs.autoLockStatusBar) { prefs.autoLockStatusBar = it },
                    FeatureTileItem(Icons.Default.Lock, stringResource(R.string.overlay_lock_navigation),
                        prefs.autoLockNavigation) { prefs.autoLockNavigation = it },
                    FeatureTileItem(Icons.Default.Chat, stringResource(R.string.overlay_danmaku),
                        prefs.danmakuEnabled) { prefs.danmakuEnabled = it },
                    FeatureTileItem(Icons.Default.NotificationsOff, stringResource(R.string.home_block_headsup),
                        prefs.blockHeadsUp) { prefs.blockHeadsUp = it },
                    FeatureTileItem(Icons.Default.Wifi, stringResource(R.string.home_wifi_low_latency),
                        prefs.wifiLowLatency) {
                        prefs.wifiLowLatency = it
                        WifiPowerSave.apply(context, it)
                    },
                )
            )
        }

        item {
            // The resting HUD style lives here as well as in the in-game panel, because Off hides
            // every on-screen handle: without a door in the app itself the style would be a one way
            // trip, and the Quick Settings tile is not always in the shade.
            SettingsCard(title = stringResource(R.string.home_hud), icon = Icons.Default.ViewQuilt) {
                ChoiceList(
                    choices = listOf(
                        Choice(
                            value = EnginePrefs.HUD_BEACON,
                            title = stringResource(R.string.overlay_hud_beacon),
                            summary = stringResource(R.string.home_hud_beacon_summary)
                        ),
                        Choice(
                            value = EnginePrefs.HUD_STRIP,
                            title = stringResource(R.string.overlay_hud_strip),
                            summary = stringResource(R.string.home_hud_strip_summary)
                        ),
                        Choice(
                            value = EnginePrefs.HUD_OFF,
                            title = stringResource(R.string.overlay_hud_off),
                            summary = stringResource(R.string.home_hud_off_summary)
                        )
                    ),
                    selected = prefs.hudStyle,
                    onSelect = { prefs.hudStyle = it }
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
