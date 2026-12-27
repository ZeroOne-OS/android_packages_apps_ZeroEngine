/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Balance
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Monitor
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Rocket
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.advisor.DeviceAdvisor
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
import com.fakhrads.zeroengine.ui.components.GraphSeries
import com.fakhrads.zeroengine.ui.components.HistoryGraph
import com.fakhrads.zeroengine.ui.components.NavRow
import com.fakhrads.zeroengine.ui.components.PickerRow
import com.fakhrads.zeroengine.ui.components.SereneOrbButton
import com.fakhrads.zeroengine.ui.components.SettingSlider
import com.fakhrads.zeroengine.ui.components.SettingSwitch
import com.fakhrads.zeroengine.ui.components.SettingsCard
import com.fakhrads.zeroengine.ui.components.TabScaffold
import com.fakhrads.zeroengine.ui.isThermalBypass
import com.fakhrads.zeroengine.ui.kprofilesLabel
import com.fakhrads.zeroengine.ui.rememberPolled
import com.fakhrads.zeroengine.ui.rememberPrefsVersion
import com.fakhrads.zeroengine.ui.systemModeLabel
import com.fakhrads.zeroengine.ui.systemModeSummary
import com.fakhrads.zeroengine.ui.theme.SereneTheme
import com.fakhrads.zeroengine.ui.thermalLabel
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.zeroone.support.expressive.FieldStatement
import org.zeroone.support.expressive.FieldTone
import org.zeroone.support.expressive.LocalField
import org.zeroone.support.expressive.LocalZeroOneToast
import org.zeroone.support.expressive.ZeroMark
import org.zeroone.support.expressive.ZeroOneChoiceGrid
import org.zeroone.support.expressive.ZeroOneRow

private const val HERO_REFRESH_MS = 3000L

/** Five minutes of readings. */
private const val HISTORY = (5 * 60 * 1000 / HERO_REFRESH_MS).toInt()

/** Where the thermometer starts, and where the phone's own limit is. */
private const val ROOM_C = 25f
private const val LIMIT_C = 43.5f

private fun systemModeIcon(mode: SystemMode): ImageVector =
    when (mode) {
        SystemMode.ECO -> Icons.Default.BatterySaver
        SystemMode.BALANCED -> Icons.Default.Balance
        SystemMode.SMOOTH -> Icons.Default.Bolt
        SystemMode.PERFORMANCE -> Icons.Default.Rocket
    }

/**
 * The Device tab: how warm the phone is, the system mode (locked while Expert mode is in control),
 * overheat protection, network and tools.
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
    val temps = rememberPolled<Temperatures.Summary?>(HERO_REFRESH_MS, null) {
        Temperatures.summary(context.applicationContext)
    }
    val history = remember { mutableStateListOf<Float?>() }
    LaunchedEffect(temps) {
        val now = temps ?: return@LaunchedEffect
        history.add(now.board)
        while (history.size > HISTORY) history.removeAt(0)
    }
    val heat = Heat.of(temps)
    val unknown = stringResource(R.string.temp_unknown)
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

    val ecoOn = stringResource(R.string.system_mode_title) + ": " + stringResource(systemModeLabel(SystemMode.ECO))
    TabScaffold(
        navItems = tabs.items,
        currentRoute = tabs.current,
        onNavigate = tabs.navigate,
        tone = heat.tone,
        hero = {
            DeviceStatement(heat, temps, stringResource(if (expertActive) R.string.expert_title else systemModeLabel(sysMode)))
            if (heat == Heat.HOT) {
                Row(
                    modifier = Modifier.padding(top = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val field = LocalField.current
                    val toast = LocalZeroOneToast.current
                    if (!expertActive && sysMode != SystemMode.ECO && (kpAvailable || thermalAvailable)) {
                        Button(
                            onClick = {
                                prefs.selectSystemMode(SystemMode.ECO)
                                toast?.show(ecoOn) { prefs.selectSystemMode(sysMode) }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = field?.content ?: MaterialTheme.colorScheme.primary,
                                contentColor = field?.container ?: MaterialTheme.colorScheme.onPrimary,
                            )
                        ) { Text(stringResource(R.string.device_cool_down)) }
                    }
                    OutlinedButton(
                        onClick = { tabs.navigate(Routes.AI) },
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = field?.content ?: MaterialTheme.colorScheme.primary
                        )
                    ) { Text(stringResource(R.string.device_why_hot)) }
                }
            }
        },
        actions = {
            SereneOrbButton(
                icon = Icons.Default.Info,
                contentDescription = stringResource(R.string.about_title),
                onClick = { open(Routes.ABOUT) }
            )
        }
    ) {
        item {
            val modesEnabled = !expertActive && (kpAvailable || thermalAvailable)
            SettingsCard(
                title = stringResource(R.string.system_mode_title),
                note = stringResource(systemModeSummary(sysMode)) + " " + stringResource(
                    if (!thermalAvailable && !kpAvailable) R.string.thermal_unavailable_summary
                    else R.string.system_mode_footer
                )
            ) {
                ZeroOneChoiceGrid(
                    choices = SystemMode.entries.map {
                        Choice(it, stringResource(systemModeLabel(it)), icon = systemModeIcon(it))
                    },
                    selected = sysMode,
                    enabled = modesEnabled,
                    onSelect = { prefs.selectSystemMode(it) }
                )
                if (expertActive) {
                    ZeroOneRow(
                        title = stringResource(R.string.system_mode_locked_title),
                        summary = effectiveStatusText,
                        icon = Icons.Default.Science,
                        trailing = {
                            TextButton(
                                onClick = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) { prefs.disableExpertMode(context) }
                                    }
                                }
                            ) { Text(stringResource(R.string.system_mode_disable_expert)) }
                        },
                        onClick = { open(Routes.EXPERT) }
                    )
                }
            }
        }

        item {
            SettingsCard(title = stringResource(R.string.temp_graph_title)) {
                if (heat == Heat.UNKNOWN && temps != null) {
                    FooterText(stringResource(R.string.device_no_sensor_note))
                } else {
                    if (history.size >= 4) {
                        HistoryGraph(
                            listOf(
                                GraphSeries(
                                    stringResource(R.string.temp_group_board),
                                    MaterialTheme.colorScheme.primary,
                                    history.toList()
                                )
                            ),
                            HISTORY,
                            margin = 2f
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        TempTile(stringResource(R.string.hero_stat_battery), temps?.battery, unknown)
                        TempTile(stringResource(R.string.hero_stat_board), temps?.board, unknown)
                        TempTile(stringResource(R.string.hero_stat_cpu), temps?.cpu, unknown)
                        TempTile(stringResource(R.string.temp_group_gpu), temps?.gpu, unknown)
                    }
                }
                NavRow(
                    title = stringResource(R.string.temp_title),
                    summary = stringResource(R.string.temp_summary),
                    icon = Icons.Default.Whatshot,
                    onClick = { open(Routes.TEMPERATURES) }
                )
            }
        }

        // 2. Thermal Safety & Connectivity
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
                            Column {
                                SettingSlider(
                                    title = stringResource(R.string.heat_guard_trigger_title),
                                    value = heatTrigger,
                                    min = EnginePrefs.HEAT_GUARD_TRIGGER_MIN,
                                    max = EnginePrefs.HEAT_GUARD_TRIGGER_MAX,
                                    onValueChange = { prefs.heatGuardTriggerC = it },
                                    valueLabel = { "$it °C" },
                                )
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
                NavRow(
                    title = stringResource(R.string.touch_test_title),
                    summary = null,
                    icon = Icons.Default.TouchApp,
                    onClick = onTouchTest
                )
                if (expertAvailable) {
                    NavRow(
                        title = stringResource(R.string.expert_title),
                        summary = if (expertActive) effectiveStatusText else stringResource(R.string.expert_summary),
                        icon = Icons.Default.Science,
                        onClick = { open(Routes.EXPERT) }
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

/** How warm the phone is, by the board: the sensor its thermal limits go by. */
private enum class Heat(val tone: FieldTone) {
    UNKNOWN(FieldTone.NEUTRAL),
    COOL(FieldTone.COOL),
    WARM(FieldTone.WARM),
    HOT(FieldTone.HOT);

    companion object {
        fun of(temps: Temperatures.Summary?): Heat {
            val board = temps?.board ?: return UNKNOWN
            return when {
                board >= DeviceAdvisor.BOARD_HOT_C -> HOT
                board >= DeviceAdvisor.BOARD_WARM_C -> WARM
                else -> COOL
            }
        }
    }
}

/** The field of the tab: how warm the phone is, what that means, and the zero as a thermometer. */
@Composable
private fun DeviceStatement(heat: Heat, temps: Temperatures.Summary?, mode: String) {
    val board = temps?.board
    val degrees = board?.let { stringResource(R.string.device_degrees, it.roundToInt()) }.orEmpty()
    val title = when (heat) {
        Heat.COOL -> stringResource(R.string.device_cool, degrees)
        Heat.WARM -> stringResource(R.string.device_warm, degrees)
        Heat.HOT -> stringResource(R.string.device_hot, degrees)
        // Before the first reading there is nothing to say about heat yet
        Heat.UNKNOWN -> if (temps == null) mode else stringResource(R.string.device_no_sensor)
    }
    val text = when (heat) {
        Heat.COOL -> stringResource(R.string.system_mode_title) + ": " + mode
        Heat.WARM -> stringResource(R.string.device_warm_text)
        Heat.HOT -> stringResource(R.string.device_hot_text)
        Heat.UNKNOWN -> if (temps == null) null else stringResource(R.string.device_no_sensor_text)
    }
    val colors = LocalField.current
    FieldStatement(title = title, text = text) {
        if (colors != null) {
            ZeroMark(
                progress = if (board == null) 0f else (board - ROOM_C) / (LIMIT_C - ROOM_C),
                colors = colors,
                modifier = Modifier.width(96.dp),
            )
        }
    }
}

@Composable
private fun RowScope.TempTile(label: String, celsius: Float?, unknown: String) {
    Column(
        modifier = Modifier
            .weight(1f)
            .background(SereneTheme.palette.well, RoundedCornerShape(14.dp))
            .padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = if (celsius == null) unknown else stringResource(R.string.device_degrees, celsius.roundToInt()),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
