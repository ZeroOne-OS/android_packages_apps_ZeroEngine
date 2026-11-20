/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AutoMode
import androidx.compose.material.icons.filled.Balance
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Monitor
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Rocket
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material.icons.filled.WbSunny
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.kprofiles.KProfiles
import com.fakhrads.zeroengine.net.MobileDataAlwaysOn
import com.fakhrads.zeroengine.thermal.Temperatures
import com.fakhrads.zeroengine.thermal.ThermalScenario
import com.fakhrads.zeroengine.ui.KPROFILES_MODES
import com.fakhrads.zeroengine.ui.Routes
import com.fakhrads.zeroengine.ui.TabNav
import com.fakhrads.zeroengine.ui.THERMAL_MODES
import com.fakhrads.zeroengine.ui.components.Choice
import com.fakhrads.zeroengine.ui.components.ChoiceList
import com.fakhrads.zeroengine.ui.components.ConfirmDialog
import com.fakhrads.zeroengine.ui.components.FooterText
import com.fakhrads.zeroengine.ui.components.SettingSlider
import com.fakhrads.zeroengine.ui.components.SettingSwitch
import com.fakhrads.zeroengine.ui.components.HeroCard
import com.fakhrads.zeroengine.ui.components.HeroStat
import com.fakhrads.zeroengine.ui.components.NavRow
import com.fakhrads.zeroengine.ui.components.SettingsCard
import com.fakhrads.zeroengine.ui.components.TabScaffold
import com.fakhrads.zeroengine.ui.isThermalBypass
import com.fakhrads.zeroengine.ui.kprofilesLabel
import com.fakhrads.zeroengine.ui.kprofilesSummary
import com.fakhrads.zeroengine.ui.rememberPolled
import com.fakhrads.zeroengine.ui.rememberPrefsVersion
import com.fakhrads.zeroengine.ui.thermalChoice
import com.fakhrads.zeroengine.ui.thermalLabel
import com.fakhrads.zeroengine.ui.thermalSummary

private const val HERO_REFRESH_MS = 3000L

/**
 * The Device tab: what the phone runs now (CPU profile, thermal mode, temperatures), the defaults
 * for apps that are not games, and the tools that look at or tune the device. It took in Home's
 * status card and shortcuts and the Charging tab.
 */
@Composable
fun PerformanceScreen(tabs: TabNav, open: (String) -> Unit, onTouchTest: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { EnginePrefs(context) }
    // The engine writes the kernel nodes when these settings change
    rememberPrefsVersion()
    val kpAvailable = remember { KProfiles.isAvailable() }
    val thermalAvailable = remember { ThermalScenario.isAvailable() }
    var confirmBypass by remember { mutableStateOf(false) }
    val kpMode = prefs.kprofilesMode
    // ZeroEngine's choice, or what the system has while none is made
    val mobileDataOn = prefs.mobileDataAlwaysOn ?: MobileDataAlwaysOn.current(context)
    val heatGuardOn = prefs.heatGuard
    val heatTrigger = prefs.heatGuardTriggerC
    val heatRelease = prefs.heatGuardReleaseC
    val thermalMode = prefs.thermalMode
    val appCount = prefs.configuredAppThermalCount()
    val temps = rememberPolled(HERO_REFRESH_MS, Temperatures.Summary(null, null, null)) {
        Temperatures.summary(context.applicationContext)
    }
    val unknown = stringResource(R.string.temp_unknown)
    var menu by remember { mutableStateOf(false) }

    TabScaffold(
        title = stringResource(R.string.nav_device),
        navItems = tabs.items,
        currentRoute = tabs.current,
        onNavigate = tabs.navigate,
        actions = {
            IconButton(onClick = { open(Routes.ABOUT) }) {
                Icon(Icons.Default.Info, contentDescription = stringResource(R.string.about_title))
            }
            IconButton(onClick = { menu = true }) {
                Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.overlay_more))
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
                // The thermal mode can pick the CPU profile; the card shows the one in effect
                title = stringResource(
                    kprofilesLabel(KProfiles.forThermalMode(thermalMode) ?: kpMode)
                ),
                subtitle = stringResource(R.string.hero_status_subtitle),
                icon = Icons.Default.Speed,
                active = kpMode != KProfiles.MODE_DISABLED,
                stats = listOf(
                    HeroStat(stringResource(R.string.hero_stat_battery), Temperatures.format(temps.battery, unknown)),
                    HeroStat(stringResource(R.string.hero_stat_board), Temperatures.format(temps.board, unknown)),
                    HeroStat(stringResource(R.string.hero_stat_cpu), Temperatures.format(temps.cpu, unknown)),
                ),
                chips = listOf(
                    Icons.Default.Thermostat to stringResource(thermalLabel(thermalMode)),
                    Icons.Default.Apps to if (appCount > 0) {
                        pluralStringResource(R.plurals.app_profiles_summary, appCount, appCount)
                    } else {
                        stringResource(R.string.app_profiles_summary_none)
                    },
                )
            )
        }

        item {
            SettingsCard(title = stringResource(R.string.kprofiles_category_title), icon = Icons.Default.Memory) {
                ChoiceList(
                    choices = KPROFILES_MODES.map {
                        Choice(
                            value = it,
                            title = stringResource(kprofilesLabel(it)),
                            summary = stringResource(kprofilesSummary(it)),
                            icon = when (it) {
                                KProfiles.MODE_COOL_BATTERY -> Icons.Default.AcUnit
                                KProfiles.MODE_BATTERY -> Icons.Default.BatterySaver
                                KProfiles.MODE_BALANCED -> Icons.Default.Balance
                                KProfiles.MODE_HIGH_PERFORMANCE -> Icons.Default.Bolt
                                KProfiles.MODE_ULTRA_HIGH_PERFORMANCE -> Icons.Default.Rocket
                                else -> Icons.Default.PowerSettingsNew
                            }
                        )
                    },
                    selected = kpMode,
                    enabled = kpAvailable,
                    onSelect = { prefs.kprofilesMode = it }
                )
                FooterText(
                    stringResource(
                        if (kpAvailable) R.string.kprofiles_mode_footer else R.string.kprofiles_unavailable_summary
                    )
                )
            }
        }

        item {
            SettingsCard(title = stringResource(R.string.thermal_category_title), icon = Icons.Default.Thermostat) {
                ChoiceList(
                    choices = THERMAL_MODES.map {
                        Choice(
                            value = it,
                            title = stringResource(thermalLabel(it)),
                            summary = stringResource(thermalSummary(it)),
                            icon = when (it) {
                                ThermalScenario.MODE_ULTRA_COOL -> Icons.Default.AcUnit
                                ThermalScenario.MODE_NORMAL -> Icons.Default.BatteryFull
                                ThermalScenario.MODE_NORMAL_PLUS -> Icons.Default.WbSunny
                                ThermalScenario.MODE_PERFORMANCE -> Icons.Default.Whatshot
                                ThermalScenario.MODE_BYPASS -> Icons.Default.Warning
                                else -> Icons.Default.AutoMode
                            }
                        )
                    },
                    selected = thermalChoice(thermalMode),
                    enabled = thermalAvailable,
                    onSelect = {
                        if (isThermalBypass(it)) confirmBypass = true else prefs.thermalMode = it
                    }
                )
                SettingSwitch(
                    title = stringResource(R.string.heat_guard_setting_title),
                    subtitle = stringResource(
                        R.string.heat_guard_setting_summary,
                        heatTrigger,
                        heatRelease,
                    ),
                    checked = heatGuardOn,
                    onCheckedChange = { prefs.heatGuard = it },
                )
                AnimatedVisibility(visible = heatGuardOn) {
                    Column(modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)) {
                        SettingSlider(
                            title = stringResource(R.string.heat_guard_trigger_title),
                            value = heatTrigger,
                            min = EnginePrefs.HEAT_GUARD_TRIGGER_MIN,
                            max = EnginePrefs.HEAT_GUARD_TRIGGER_MAX,
                            onValueChange = { prefs.heatGuardTriggerC = it },
                            valueLabel = { "$it °C" },
                        )
                        Spacer(Modifier.height(4.dp))
                        val releaseMax = (heatTrigger - 1).coerceAtLeast(EnginePrefs.HEAT_GUARD_RELEASE_MIN)
                        SettingSlider(
                            title = stringResource(R.string.heat_guard_release_title),
                            value = heatRelease.coerceAtMost(releaseMax),
                            min = EnginePrefs.HEAT_GUARD_RELEASE_MIN,
                            max = releaseMax,
                            onValueChange = { prefs.heatGuardReleaseC = it },
                            valueLabel = { "$it °C" },
                        )
                    }
                }
                NavRow(
                    title = stringResource(R.string.app_profiles_title),
                    summary = if (appCount > 0) {
                        pluralStringResource(R.plurals.app_profiles_summary, appCount, appCount)
                    } else {
                        stringResource(R.string.app_profiles_summary_none)
                    },
                    icon = Icons.Default.Apps,
                    onClick = { open(Routes.APP_PROFILES) }
                )
                FooterText(
                    stringResource(
                        if (thermalAvailable) R.string.thermal_mode_footer else R.string.thermal_unavailable_summary
                    )
                )
            }
        }

        item {
            SettingsCard(title = stringResource(R.string.network_category_title), icon = Icons.Default.SignalCellularAlt) {
                SettingSwitch(
                    title = stringResource(R.string.mobile_data_always_on_title),
                    subtitle = stringResource(R.string.mobile_data_always_on_summary),
                    checked = mobileDataOn,
                    onCheckedChange = { prefs.mobileDataAlwaysOn = it },
                )
                FooterText(stringResource(R.string.mobile_data_always_on_footer))
            }
        }

        item {
            SettingsCard(title = stringResource(R.string.overlay_tools), icon = Icons.Default.Monitor) {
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
                    title = stringResource(R.string.nav_charging),
                    summary = stringResource(R.string.bypass_charging_link_summary),
                    icon = Icons.Default.BatteryChargingFull,
                    onClick = { open(Routes.CHARGING) }
                )
                NavRow(
                    title = stringResource(R.string.touch_settings_title),
                    summary = stringResource(R.string.touch_settings_summary),
                    icon = Icons.Default.WaterDrop,
                    onClick = { open(Routes.WET_TOUCH) }
                )
                NavRow(
                    title = stringResource(R.string.expert_title),
                    summary = stringResource(R.string.expert_summary),
                    icon = Icons.Default.Science,
                    onClick = { open(Routes.EXPERT) }
                )
            }
        }
    }

    if (confirmBypass) {
        ConfirmDialog(
            title = stringResource(R.string.thermal_nolimits_title),
            message = stringResource(R.string.thermal_nolimits_message),
            icon = Icons.Default.Warning,
            confirmLabel = stringResource(R.string.thermal_nolimits_confirm),
            onConfirm = {
                prefs.thermalMode = ThermalScenario.MODE_BYPASS
                confirmBypass = false
            },
            onDismiss = { confirmBypass = false }
        )
    }
}
