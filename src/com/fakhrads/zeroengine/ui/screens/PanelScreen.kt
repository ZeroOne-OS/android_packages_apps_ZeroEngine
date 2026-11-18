/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.screens

import android.content.Intent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.ViewQuilt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.danmaku.DanmakuManager
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.session.SessionReportActivity
import com.fakhrads.zeroengine.ui.Routes
import com.fakhrads.zeroengine.ui.TabNav
import com.fakhrads.zeroengine.ui.components.Choice
import com.fakhrads.zeroengine.ui.components.ChoiceList
import com.fakhrads.zeroengine.ui.components.FooterText
import com.fakhrads.zeroengine.ui.components.NavRow
import com.fakhrads.zeroengine.ui.components.SettingSlider
import com.fakhrads.zeroengine.ui.components.SettingSwitch
import com.fakhrads.zeroengine.ui.components.SettingsCard
import com.fakhrads.zeroengine.ui.components.TabScaffold
import com.fakhrads.zeroengine.ui.rememberPrefsVersion
import kotlin.math.roundToInt

private const val HUD_OFF = 0
private const val HUD_FPS = 1
private const val HUD_MONITOR = 2

/**
 * Everything that shows over a game, in one place: the panel's switch, the handle, the HUD and
 * what ZeroEngine does by itself while a game is in front.
 *
 * The switch used to be one tile among eight on Home, where turning it off by accident took the
 * handle, the panel and the HUD out of every game with nothing to say why.
 */
@Composable
fun PanelScreen(open: (String) -> Unit, tabs: TabNav) {
    val context = LocalContext.current
    val prefs = remember { EnginePrefs(context) }
    rememberPrefsVersion()
    val overlayOn = prefs.overlayEnabled
    val hud =
        when {
            prefs.monitorHud -> HUD_MONITOR
            prefs.fpsCounter -> HUD_FPS
            else -> HUD_OFF
        }
    // Every value the switches show, read here and not inside the list's items: an item that reads
    // a preference itself subscribes to nothing, and the list skips items whose inputs did not
    // change. A tapped switch then went back to the old value until the tab was opened again.
    val handleRight = prefs.handleRight
    val handleY = prefs.handleY
    val quickRail = prefs.quickRail
    val overlayTheme = prefs.overlayTheme
    val overlayShape = prefs.overlayShape
    val panelOpacity = prefs.panelOpacity
    val monitorOpacity = prefs.monitorOpacity
    val autoDnd = prefs.autoDnd
    val blockHeadsUp = prefs.blockHeadsUp
    val autoLockStatusBar = prefs.autoLockStatusBar
    val autoLockNavigation = prefs.autoLockNavigation
    val danmakuEnabled = prefs.danmakuEnabled
    val wifiLowLatency = prefs.wifiLowLatency
    val refreshRatePerGame = prefs.refreshRatePerGame
    val musicPlayer = prefs.musicPlayer
    val autoBoost = prefs.autoBoost
    val autoBypassCharging = prefs.autoBypassCharging
    val pingHost = prefs.pingHost
    val networkNotice = prefs.networkNotice
    val sessionHistory = prefs.sessionHistory

    TabScaffold(
        title = stringResource(R.string.overlay_enable_title),
        navItems = tabs.items,
        currentRoute = tabs.current,
        onNavigate = tabs.navigate,
    ) {
        item {
            SettingsCard(title = stringResource(R.string.overlay_enable_title), icon = Icons.Default.ViewQuilt) {
                SettingSwitch(
                    title = stringResource(R.string.overlay_enable_title),
                    subtitle = stringResource(R.string.overlay_enable_summary),
                    checked = overlayOn,
                    onCheckedChange = { prefs.overlayEnabled = it },
                )
                FooterText(stringResource(R.string.panel_off_footer))
            }
        }

        item {
            SettingsCard(title = stringResource(R.string.panel_handle_title), icon = Icons.Default.DragHandle) {
                ChoiceList(
                    choices =
                        listOf(
                            Choice(false, stringResource(R.string.panel_handle_left)),
                            Choice(true, stringResource(R.string.panel_handle_right)),
                        ),
                    selected = handleRight,
                    onSelect = { prefs.handleRight = it },
                    enabled = overlayOn,
                )
                SettingSlider(
                    title = stringResource(R.string.panel_handle_height),
                    value = (handleY * 100).roundToInt(),
                    min = 5,
                    max = 95,
                    step = 5,
                    enabled = overlayOn,
                    valueLabel = { "$it%" },
                    onValueChange = { prefs.handleY = it / 100f },
                )
                FooterText(stringResource(R.string.panel_handle_footer))
                SettingSwitch(
                    title = stringResource(R.string.panel_quick_rail_title),
                    subtitle = stringResource(R.string.panel_quick_rail_summary),
                    checked = quickRail,
                    onCheckedChange = { prefs.quickRail = it },
                    enabled = overlayOn,
                )
            }
        }

        item {
            SettingsCard(title = stringResource(R.string.overlay_style_title), icon = Icons.Default.Palette) {
                ChoiceList(
                    choices =
                        listOf(
                            Choice(EnginePrefs.THEME_DYNAMIC, stringResource(R.string.overlay_theme_dynamic)),
                            Choice(EnginePrefs.THEME_CYBER, stringResource(R.string.overlay_theme_cyber)),
                            Choice(EnginePrefs.THEME_CRIMSON, stringResource(R.string.overlay_theme_crimson)),
                            Choice(EnginePrefs.THEME_EMERALD, stringResource(R.string.overlay_theme_emerald)),
                            Choice(EnginePrefs.THEME_VIOLET, stringResource(R.string.overlay_theme_violet)),
                            Choice(EnginePrefs.THEME_GOLD, stringResource(R.string.overlay_theme_gold)),
                        ),
                    selected = overlayTheme,
                    onSelect = { prefs.overlayTheme = it },
                    enabled = overlayOn,
                )
                ChoiceList(
                    choices =
                        listOf(
                            Choice(EnginePrefs.SHAPE_ROUNDED, stringResource(R.string.overlay_shape_rounded)),
                            Choice(EnginePrefs.SHAPE_SHARP, stringResource(R.string.overlay_shape_sharp)),
                            Choice(EnginePrefs.SHAPE_PILL, stringResource(R.string.overlay_shape_pill)),
                        ),
                    selected = overlayShape,
                    onSelect = { prefs.overlayShape = it },
                    enabled = overlayOn,
                )
                SettingSlider(
                    title = stringResource(R.string.overlay_opacity_title),
                    value = panelOpacity,
                    min = 75,
                    max = 100,
                    step = 5,
                    enabled = overlayOn,
                    valueLabel = { "$it%" },
                    onValueChange = { prefs.panelOpacity = it },
                )
            }
        }

        item {
            SettingsCard(title = stringResource(R.string.overlay_hud), icon = Icons.Default.Layers) {
                ChoiceList(
                    choices =
                        listOf(
                            Choice(HUD_OFF, stringResource(R.string.overlay_hud_off)),
                            Choice(
                                HUD_FPS,
                                stringResource(R.string.overlay_fps_counter),
                                stringResource(R.string.panel_hud_fps_summary),
                            ),
                            Choice(
                                HUD_MONITOR,
                                stringResource(R.string.overlay_monitor),
                                stringResource(R.string.panel_hud_monitor_summary),
                            ),
                        ),
                    selected = hud,
                    onSelect = {
                        prefs.fpsCounter = it == HUD_FPS
                        prefs.monitorHud = it == HUD_MONITOR
                    },
                    enabled = overlayOn,
                )
                SettingSlider(
                    title = stringResource(R.string.monitor_hud_opacity),
                    value = monitorOpacity,
                    min = EnginePrefs.MONITOR_ALPHA_MIN,
                    max = 100,
                    step = 5,
                    enabled = overlayOn && hud == HUD_MONITOR,
                    valueLabel = { "$it%" },
                    onValueChange = { prefs.monitorOpacity = it },
                )
            }
        }

        item {
            SettingsCard(title = stringResource(R.string.home_game_tools), icon = Icons.Default.SportsEsports) {
                SettingSwitch(
                    title = stringResource(R.string.overlay_dnd),
                    subtitle = null,
                    checked = autoDnd,
                    onCheckedChange = { prefs.autoDnd = it },
                )
                SettingSwitch(
                    title = stringResource(R.string.home_block_headsup),
                    subtitle = null,
                    checked = blockHeadsUp,
                    onCheckedChange = { prefs.blockHeadsUp = it },
                )
                SettingSwitch(
                    title = stringResource(R.string.overlay_lock_status_bar),
                    subtitle = null,
                    checked = autoLockStatusBar,
                    onCheckedChange = { prefs.autoLockStatusBar = it },
                )
                SettingSwitch(
                    title = stringResource(R.string.overlay_lock_navigation),
                    subtitle = null,
                    checked = autoLockNavigation,
                    onCheckedChange = { prefs.autoLockNavigation = it },
                )
                SettingSwitch(
                    title = stringResource(R.string.overlay_danmaku),
                    subtitle = null,
                    checked = danmakuEnabled,
                    onCheckedChange = {
                        // Through the manager, so the notification listener is bound or released
                        // with it instead of staying bound all day
                        prefs.danmakuEnabled = it
                        DanmakuManager.get()?.syncListener()
                    },
                )
                SettingSwitch(
                    title = stringResource(R.string.home_wifi_low_latency),
                    subtitle = null,
                    checked = wifiLowLatency,
                    // Only the setting: the lock itself is taken while a game is in front
                    onCheckedChange = { prefs.wifiLowLatency = it },
                )
                SettingSwitch(
                    title = stringResource(R.string.home_refresh_per_game),
                    subtitle = null,
                    checked = refreshRatePerGame,
                    onCheckedChange = { prefs.refreshRatePerGame = it },
                )
                SettingSwitch(
                    title = stringResource(R.string.overlay_music),
                    subtitle = stringResource(R.string.panel_music_summary),
                    checked = musicPlayer,
                    onCheckedChange = { prefs.musicPlayer = it },
                    enabled = overlayOn,
                )
                // Settings the engine always had, without a switch anywhere
                SettingSwitch(
                    title = stringResource(R.string.panel_auto_boost_title),
                    subtitle = stringResource(R.string.panel_auto_boost_summary),
                    checked = autoBoost,
                    onCheckedChange = { prefs.autoBoost = it },
                )
                SettingSwitch(
                    title = stringResource(R.string.panel_battery_hold_title),
                    subtitle = stringResource(R.string.panel_battery_hold_summary),
                    checked = autoBypassCharging,
                    onCheckedChange = { prefs.autoBypassCharging = it },
                )
                SettingSwitch(
                    title = stringResource(R.string.panel_network_notice_title),
                    subtitle = stringResource(R.string.panel_network_notice_summary, pingHost),
                    checked = networkNotice,
                    onCheckedChange = { prefs.networkNotice = it },
                )
                SettingSwitch(
                    title = stringResource(R.string.panel_session_history_title),
                    subtitle = stringResource(R.string.panel_session_history_summary),
                    checked = sessionHistory,
                    onCheckedChange = { prefs.sessionHistory = it },
                )
                NavRow(
                    title = stringResource(R.string.overlay_report_title),
                    summary = stringResource(R.string.panel_session_history_summary),
                    icon = Icons.Default.Assessment,
                    onClick = {
                        context.startActivity(
                            Intent(context, SessionReportActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    },
                )
                NavRow(
                    title = stringResource(R.string.panel_ai_summary_title),
                    summary = stringResource(R.string.panel_ai_summary_summary),
                    icon = Icons.Default.AutoAwesome,
                    onClick = { open(Routes.AI_SUMMARY) },
                )
            }
        }

        item {
            SettingsCard(title = stringResource(R.string.floating_apps_title), icon = Icons.Default.Apps) {
                NavRow(
                    title = stringResource(R.string.floating_apps_title),
                    summary = stringResource(R.string.floating_apps_summary),
                    icon = Icons.Default.Apps,
                    onClick = { open(Routes.FLOATING_APPS) },
                )
            }
        }
    }
}
