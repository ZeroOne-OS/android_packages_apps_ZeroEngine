/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Balance
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Monitor
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Rocket
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.device.DeviceConfig
import com.fakhrads.zeroengine.device.FeatureName
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.engine.EngineService
import com.fakhrads.zeroengine.kprofiles.KProfiles
import com.fakhrads.zeroengine.net.MobileDataAlwaysOn
import com.fakhrads.zeroengine.net.TcpCongestion
import com.fakhrads.zeroengine.thermal.SystemMode
import com.fakhrads.zeroengine.thermal.Temperatures
import com.fakhrads.zeroengine.thermal.ThermalScenario
import com.fakhrads.zeroengine.touch.Waterproof
import com.fakhrads.zeroengine.ui.Routes
import com.fakhrads.zeroengine.ui.TabNav
import com.fakhrads.zeroengine.ui.charging.ProviderChargingControl
import com.fakhrads.zeroengine.ui.components.Choice
import com.fakhrads.zeroengine.ui.components.ChoiceBottomSheet
import com.fakhrads.zeroengine.ui.components.FooterText
import com.fakhrads.zeroengine.ui.components.Haptic
import com.fakhrads.zeroengine.ui.components.HeroCard
import com.fakhrads.zeroengine.ui.components.HeroStat
import com.fakhrads.zeroengine.ui.components.NavRow
import com.fakhrads.zeroengine.ui.components.PickerRow
import com.fakhrads.zeroengine.ui.components.SettingSlider
import com.fakhrads.zeroengine.ui.components.SettingSwitch
import com.fakhrads.zeroengine.ui.components.SettingsCard
import com.fakhrads.zeroengine.ui.components.TabScaffold
import com.fakhrads.zeroengine.ui.components.rememberHaptic
import com.fakhrads.zeroengine.ui.components.squishable
import com.fakhrads.zeroengine.ui.isThermalBypass
import com.fakhrads.zeroengine.ui.kprofilesLabel
import com.fakhrads.zeroengine.ui.rememberPolled
import com.fakhrads.zeroengine.ui.rememberPrefsVersion
import com.fakhrads.zeroengine.ui.systemModeLabel
import com.fakhrads.zeroengine.ui.systemModeSummary
import com.fakhrads.zeroengine.ui.thermalLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val HERO_REFRESH_MS = 3000L

private fun systemModeIcon(mode: SystemMode): ImageVector =
    when (mode) {
        SystemMode.ECO -> Icons.Default.BatterySaver
        SystemMode.BALANCED -> Icons.Default.Balance
        SystemMode.SMOOTH -> Icons.Default.Bolt
        SystemMode.PERFORMANCE -> Icons.Default.Rocket
    }

/**
 * The Device tab: unified everyday system mode (Eco, Balanced, Smooth+, Performance) with automatic
 * lockout when Expert mode takes manual control, overheat protection, network, and device tools.
 */
@Composable
fun PerformanceScreen(tabs: TabNav, open: (String) -> Unit, onTouchTest: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { EnginePrefs(context) }
    val scope = rememberCoroutineScope()
    rememberPrefsVersion()

    val kpAvailable = remember { KProfiles.isAvailable() }
    val thermalAvailable = remember { ThermalScenario.isAvailable() }
    val chargingAvailable = remember { ProviderChargingControl.isAvailable(context) }
    val wetTouchAvailable = remember { Waterproof.isAvailable() }
    val expertAvailable = remember { !DeviceConfig.isFeatureDisabled(FeatureName.EXPERT) }
    val heatGuardAvailable = remember { !DeviceConfig.isFeatureDisabled(FeatureName.HEAT_GUARD) }
    val mobileDataAvailable = remember { !DeviceConfig.isFeatureDisabled(FeatureName.MOBILE_DATA_ALWAYS_ON) }
    val expertActive = expertAvailable && prefs.globalExpertMode
    val sysMode = prefs.systemMode
    val thermalMode = prefs.thermalMode
    val kpMode = if (isThermalBypass(thermalMode)) {
        KProfiles.MODE_ULTRA_HIGH_PERFORMANCE
    } else {
        prefs.kprofilesMode
    }
    val mobileDataOn = prefs.mobileDataAlwaysOn ?: MobileDataAlwaysOn.current(context)
    val heatGuardOn = prefs.heatGuard
    val heatTrigger = prefs.heatGuardTriggerC
    val heatRelease = prefs.heatGuardReleaseC
    val appCount = prefs.configuredAppThermalCount()
    val temps = rememberPolled(HERO_REFRESH_MS, Temperatures.Summary(null, null, null)) {
        Temperatures.summary(context.applicationContext)
    }
    val unknown = stringResource(R.string.temp_unknown)
    var menu by remember { mutableStateOf(false) }
    var tcpChoices by remember { mutableStateOf<List<String>>(emptyList()) }
    var tcpCurrent by remember { mutableStateOf(prefs.tcpCongestion ?: "") }
    var tcpSheetOpen by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val (avail, cur) = withContext(Dispatchers.IO) {
            val a = TcpCongestion.available()
            val c = TcpCongestion.current() ?: prefs.tcpCongestion ?: a.firstOrNull() ?: ""
            a to c
        }
        tcpChoices = avail
        tcpCurrent = cur
    }

    val effectiveStatusText = stringResource(
        R.string.overlay_effective,
        stringResource(thermalLabel(thermalMode)),
        stringResource(kprofilesLabel(kpMode)),
    )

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
                title = stringResource(
                    if (expertActive) R.string.expert_title else systemModeLabel(sysMode)
                ),
                subtitle = stringResource(
                    if (expertActive) R.string.expert_active_hero_subtitle else R.string.hero_status_subtitle
                ),
                icon = if (expertActive) Icons.Default.Science else systemModeIcon(sysMode),
                active = expertActive || kpMode != KProfiles.MODE_DISABLED,
                stats = listOf(
                    HeroStat(stringResource(R.string.hero_stat_battery), Temperatures.format(temps.battery, unknown)),
                    HeroStat(stringResource(R.string.hero_stat_board), Temperatures.format(temps.board, unknown)),
                    HeroStat(stringResource(R.string.hero_stat_cpu), Temperatures.format(temps.cpu, unknown)),
                ),
                chips = listOf(
                    Icons.Default.Thermostat to stringResource(thermalLabel(thermalMode)),
                    Icons.Default.Memory to stringResource(R.string.hero_chip_kprofiles, stringResource(kprofilesLabel(kpMode))),
                    Icons.Default.Apps to if (appCount > 0) {
                        pluralStringResource(R.plurals.app_profiles_summary, appCount, appCount)
                    } else {
                        stringResource(R.string.app_profiles_summary_none)
                    },
                )
            )
        }

        // 1. Unified System Mode (2x2 Grid) + Expert Mode Lockout & Entry
        item {
            SettingsCard(title = stringResource(R.string.system_mode_title), icon = Icons.Default.Speed) {
                val modesEnabled = !expertActive && (kpAvailable || thermalAvailable)
                SystemModeGrid(
                    selected = sysMode,
                    enabled = modesEnabled,
                    onSelect = { prefs.selectSystemMode(it) }
                )

                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .alpha(if (expertActive) 0.5f else 1f)
                ) {
                    Text(
                        text = stringResource(systemModeSummary(sysMode)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                    )
                }

                AnimatedVisibility(visible = expertActive) {
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.75f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.Science,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.system_mode_locked_title),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                    Text(
                                        text = effectiveStatusText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                FilledTonalButton(
                                    onClick = { open(Routes.EXPERT) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(stringResource(R.string.system_mode_open_expert))
                                }
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            withContext(Dispatchers.IO) { prefs.disableExpertMode(context) }
                                        }
                                    }
                                ) {
                                    Text(stringResource(R.string.system_mode_disable_expert))
                                }
                            }
                        }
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

                if (expertAvailable) {
                    NavRow(
                        title = stringResource(R.string.expert_title),
                        summary = if (expertActive) effectiveStatusText else stringResource(R.string.expert_summary),
                        icon = Icons.Default.Science,
                        onClick = { open(Routes.EXPERT) }
                    )
                }

                if (!thermalAvailable && !kpAvailable) {
                    FooterText(stringResource(R.string.thermal_unavailable_summary))
                } else {
                    FooterText(stringResource(R.string.system_mode_footer))
                }
            }
        }

        // 2. Thermal Safety & Connectivity
        if (heatGuardAvailable || tcpChoices.size >= 2 || mobileDataAvailable) {
            item {
                SettingsCard(
                    title = stringResource(R.string.device_protection_network_title),
                    icon = Icons.Default.Security
                ) {
                    if (heatGuardAvailable) {
                        SettingSwitch(
                            title = stringResource(R.string.heat_guard_setting_title),
                            subtitle = stringResource(
                                R.string.heat_guard_setting_summary,
                                heatTrigger,
                                heatRelease,
                            ),
                            checked = heatGuardOn,
                            onCheckedChange = { enabled ->
                                prefs.heatGuard = enabled
                                if (enabled) EngineService.start(context)
                            },
                        )
                        AnimatedVisibility(visible = heatGuardOn) {
                            Column(modifier = Modifier.padding(top = 4.dp, bottom = 4.dp)) {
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
                    }

                    if (tcpChoices.size >= 2) {
                        PickerRow(
                            title = stringResource(R.string.expert_tcp),
                            valueText = TcpCongestion.displayName(tcpCurrent),
                            icon = Icons.Default.NetworkCheck,
                            isCustomized = prefs.tcpCongestion != null && tcpCurrent != tcpChoices.firstOrNull(),
                            onClick = { tcpSheetOpen = true },
                        )
                    }

                    if (mobileDataAvailable) {
                        SettingSwitch(
                            title = stringResource(R.string.mobile_data_always_on_title),
                            subtitle = stringResource(R.string.mobile_data_always_on_summary),
                            checked = mobileDataOn,
                            onCheckedChange = { prefs.mobileDataAlwaysOn = it },
                        )
                        FooterText(stringResource(R.string.mobile_data_always_on_footer))
                    }
                }
            }
        }

        // 3. Hardware & Telemetry Tools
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
                if (chargingAvailable) {
                    NavRow(
                        title = stringResource(R.string.nav_charging),
                        summary = stringResource(R.string.bypass_charging_link_summary),
                        icon = Icons.Default.BatteryChargingFull,
                        onClick = { open(Routes.CHARGING) }
                    )
                }
                if (wetTouchAvailable) {
                    NavRow(
                        title = stringResource(R.string.touch_settings_title),
                        summary = stringResource(R.string.touch_settings_summary),
                        icon = Icons.Default.WaterDrop,
                        onClick = { open(Routes.WET_TOUCH) }
                    )
                }
            }
        }
    }

    if (tcpSheetOpen && tcpChoices.isNotEmpty()) {
        ChoiceBottomSheet(
            title = stringResource(R.string.expert_tcp),
            choices = tcpChoices.map { algo ->
                Choice(
                    value = algo,
                    title = TcpCongestion.displayName(algo),
                    summary = TcpCongestion.descriptionRes(algo)?.let { stringResource(it) },
                    icon = Icons.Default.NetworkCheck,
                )
            },
            selected = tcpCurrent,
            onSelect = { chosen ->
                scope.launch {
                    val actual = withContext(Dispatchers.IO) {
                        TcpCongestion.select(context, chosen)
                        // Give init a brief moment to write /proc/sys/net/ipv4/tcp_congestion_control
                        kotlinx.coroutines.delay(80)
                        TcpCongestion.current() ?: chosen
                    }
                    tcpCurrent = actual
                }
            },
            onDismiss = { tcpSheetOpen = false },
        )
    }
}

@Composable
private fun SystemModeGrid(
    selected: SystemMode,
    enabled: Boolean,
    onSelect: (SystemMode) -> Unit,
) {
    val haptic = rememberHaptic()
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SystemMode.entries.chunked(2).forEach { pair ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                pair.forEach { mode ->
                    val isSelected = mode == selected
                    val bg by animateColorAsState(
                        if (isSelected) colors.primaryContainer
                        else colors.surfaceVariant.copy(alpha = 0.6f),
                        label = "sysmode_bg"
                    )
                    Surface(
                        onClick = {
                            if (!isSelected) {
                                haptic(Haptic.CLICK)
                                onSelect(mode)
                            }
                        },
                        enabled = enabled,
                        modifier = Modifier
                            .weight(1f)
                            .squishable(enabled, scaleDown = 0.95f),
                        shape = MaterialTheme.shapes.large,
                        color = bg,
                        border = if (isSelected) BorderStroke(1.5.dp, colors.primary) else null
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (isSelected) colors.primary
                                            else colors.onSurfaceVariant.copy(alpha = 0.12f)
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = systemModeIcon(mode),
                                        contentDescription = null,
                                        tint = if (isSelected) colors.onPrimary else colors.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = colors.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Text(
                                text = stringResource(systemModeLabel(mode)),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                                color = if (isSelected) colors.onPrimaryContainer else colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}
