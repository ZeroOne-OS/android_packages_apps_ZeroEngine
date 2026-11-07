/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.screens

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AutoMode
import androidx.compose.material.icons.filled.Balance
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Monitor
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Rocket
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.kprofiles.KProfiles
import com.fakhrads.zeroengine.thermal.ThermalScenario
import com.fakhrads.zeroengine.ui.KPROFILES_MODES
import com.fakhrads.zeroengine.ui.Routes
import com.fakhrads.zeroengine.ui.TabNav
import com.fakhrads.zeroengine.ui.THERMAL_MODES
import com.fakhrads.zeroengine.ui.components.Choice
import com.fakhrads.zeroengine.ui.components.ChoiceList
import com.fakhrads.zeroengine.ui.components.ConfirmDialog
import com.fakhrads.zeroengine.ui.components.FooterText
import com.fakhrads.zeroengine.ui.components.HeroCard
import com.fakhrads.zeroengine.ui.components.NavRow
import com.fakhrads.zeroengine.ui.components.SettingsCard
import com.fakhrads.zeroengine.ui.components.TabScaffold
import com.fakhrads.zeroengine.ui.isThermalBypass
import com.fakhrads.zeroengine.ui.kprofilesLabel
import com.fakhrads.zeroengine.ui.kprofilesSummary
import com.fakhrads.zeroengine.ui.rememberPrefsVersion
import com.fakhrads.zeroengine.ui.thermalChoice
import com.fakhrads.zeroengine.ui.thermalLabel
import com.fakhrads.zeroengine.ui.thermalSummary

/** Kernel scheduler profile and thermal profile. */
@Composable
fun PerformanceScreen(tabs: TabNav, open: (String) -> Unit) {
    val context = LocalContext.current
    val prefs = remember { EnginePrefs(context) }
    // The engine writes the kernel nodes when these settings change
    rememberPrefsVersion()
    val kpAvailable = remember { KProfiles.isAvailable() }
    val thermalAvailable = remember { ThermalScenario.isAvailable() }
    var confirmBypass by remember { mutableStateOf(false) }
    val kpMode = prefs.kprofilesMode
    val thermalMode = prefs.thermalMode
    val appCount = prefs.configuredAppThermalCount()

    TabScaffold(
        title = stringResource(R.string.nav_performance),
        navItems = tabs.items,
        currentRoute = tabs.current,
        onNavigate = tabs.navigate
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
                    title = stringResource(R.string.expert_title),
                    summary = stringResource(R.string.expert_summary),
                    icon = Icons.Default.Science,
                    onClick = { open(Routes.EXPERT) }
                )
                NavRow(
                    title = stringResource(R.string.experimental_title),
                    summary = stringResource(R.string.experimental_summary),
                    icon = Icons.Default.Warning,
                    onClick = { open(Routes.EXPERIMENTAL) }
                )
                FooterText(
                    stringResource(
                        if (thermalAvailable) R.string.thermal_mode_footer else R.string.thermal_unavailable_summary
                    )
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
