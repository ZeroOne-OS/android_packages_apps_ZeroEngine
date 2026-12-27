/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.ShowChart
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.battery.BatteryMonitor
import com.fakhrads.zeroengine.battery.BatteryWatchService
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.monitor.SystemMonitor
import com.fakhrads.zeroengine.thermal.Temperatures
import com.fakhrads.zeroengine.ui.Routes
import com.fakhrads.zeroengine.ui.components.FooterText
import com.fakhrads.zeroengine.ui.components.GraphLegend
import com.fakhrads.zeroengine.ui.components.GraphSeries
import com.fakhrads.zeroengine.ui.components.HistoryGraph
import com.fakhrads.zeroengine.ui.components.NavRow
import com.fakhrads.zeroengine.ui.components.SettingSlider
import com.fakhrads.zeroengine.ui.components.SettingSwitch
import com.fakhrads.zeroengine.ui.components.SettingsCard
import com.fakhrads.zeroengine.ui.components.SubScaffold
import com.fakhrads.zeroengine.ui.rememberPolled
import com.fakhrads.zeroengine.ui.rememberPref
import com.fakhrads.zeroengine.ui.rememberPrefsVersion
import java.util.Locale

private const val REFRESH_MS = 1000L

// Two minutes of samples at REFRESH_MS
private const val HISTORY = (2 * 60 * 1000 / REFRESH_MS).toInt()

/** CPU, GPU, memory, battery and temperatures, refreshed every second while it is on screen. */
@Composable
fun MonitorScreen(onBack: () -> Unit, open: (String) -> Unit) {
    val context = LocalContext.current
    // The switch and the slider below write prefs, so the whole screen re-reads them
    rememberPrefsVersion()
    val monitor = remember { SystemMonitor(context) }
    val snapshot = rememberPolled<SystemMonitor.Snapshot?>(REFRESH_MS, null) { monitor.sample() }
    // Off the main thread like the monitor: it reads a sticky broadcast and the gauge's nodes, and
    // read in composition it ran on every recomposition
    val gauge = rememberPolled<BatteryMonitor.Reading?>(REFRESH_MS, null) { BatteryMonitor.read(context) }
    val cpuHistory = remember { mutableStateListOf<Float?>() }
    val gpuHistory = remember { mutableStateListOf<Float?>() }
    LaunchedEffect(snapshot) {
        val s = snapshot ?: return@LaunchedEffect
        cpuHistory.add(s.cpuLoad?.times(100f))
        gpuHistory.add(s.gpu.load?.times(100f))
        while (cpuHistory.size > HISTORY) cpuHistory.removeAt(0)
        while (gpuHistory.size > HISTORY) gpuHistory.removeAt(0)
    }
    val colors = MaterialTheme.colorScheme
    val unknown = stringResource(R.string.temp_unknown)

    SubScaffold(title = stringResource(R.string.monitor_title), onBack = onBack) {
        val s = snapshot
        if (s == null) {
            item { Loading() }
            return@SubScaffold
        }

        item {
            SettingsCard(title = stringResource(R.string.monitor_graph_title), icon = Icons.Default.ShowChart) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    StatTile(stringResource(R.string.monitor_cpu), SystemMonitor.formatPercent(s.cpuLoad, unknown))
                    StatTile(stringResource(R.string.monitor_gpu), SystemMonitor.formatPercent(s.gpu.load, unknown))
                    StatTile(
                        stringResource(R.string.monitor_ram),
                        s.memory?.let { SystemMonitor.formatBytes(it.usedBytes) } ?: unknown
                    )
                    StatTile(stringResource(R.string.monitor_power), watts(s.battery.watts, unknown))
                }
                val series = listOf(
                    GraphSeries(stringResource(R.string.monitor_cpu), colors.error, cpuHistory.toList()),
                    GraphSeries(stringResource(R.string.monitor_gpu), colors.tertiary, gpuHistory.toList()),
                )
                HistoryGraph(series, HISTORY, range = 0f..100f)
                GraphLegend(
                    listOf(
                        series[0] to SystemMonitor.formatPercent(s.cpuLoad, unknown),
                        series[1] to SystemMonitor.formatPercent(s.gpu.load, unknown),
                    )
                )
            }
        }

        item {
            val prefs = remember { EnginePrefs(context) }
            val hudOn = rememberPref { prefs.monitorHud }
            val hudOpacity = rememberPref { prefs.monitorOpacity }
            SettingsCard(
                title = stringResource(R.string.monitor_hud_title),
                icon = Icons.Default.Layers,
            ) {
                SettingSwitch(
                    title = stringResource(R.string.monitor_hud_switch),
                    subtitle = stringResource(R.string.monitor_hud_switch_summary),
                    checked = hudOn,
                    onCheckedChange = { prefs.monitorHud = it },
                )
                SettingSlider(
                    title = stringResource(R.string.monitor_hud_opacity),
                    value = hudOpacity,
                    min = EnginePrefs.MONITOR_ALPHA_MIN,
                    max = 100,
                    step = 5,
                    enabled = hudOn,
                    valueLabel = { "$it%" },
                    onValueChange = { prefs.monitorOpacity = it },
                )
                FooterText(stringResource(R.string.monitor_hud_opacity_summary))
            }
        }

        item {
            SettingsCard(title = stringResource(R.string.monitor_cpu), icon = Icons.Default.Memory) {
                val byCpu = s.cores.associateBy { it.cpu }
                s.clusters.forEach { cluster ->
                    Column {
                        ValueRow(
                            stringResource(R.string.monitor_cluster, cluster.policy, cpuRange(cluster.cpus)),
                            SystemMonitor.formatKhz(cluster.curKhz, unknown),
                            bold = true
                        )
                        Text(
                            text = stringResource(
                                R.string.monitor_cluster_range,
                                SystemMonitor.formatKhz(cluster.minKhz, unknown),
                                SystemMonitor.formatKhz(cluster.maxKhz, unknown),
                                SystemMonitor.formatKhz(cluster.hwMaxKhz, unknown)
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
                        )
                        cluster.cpus.forEach { cpu ->
                            val core = byCpu[cpu]
                            LoadRow(
                                label = stringResource(R.string.monitor_core, cpu),
                                load = core?.load,
                                value = if (core?.online == false) {
                                    stringResource(R.string.monitor_offline)
                                } else {
                                    SystemMonitor.formatKhz(core?.curKhz, unknown) + " · " +
                                        SystemMonitor.formatPercent(core?.load, unknown)
                                }
                            )
                        }
                    }
                }
            }
        }

        item {
            SettingsCard(title = stringResource(R.string.monitor_gpu), icon = Icons.Default.ViewInAr) {
                LoadRow(
                    label = stringResource(R.string.monitor_load),
                    load = s.gpu.load,
                    value = SystemMonitor.formatPercent(s.gpu.load, unknown)
                )
                ValueRow(stringResource(R.string.monitor_gpu_clock), SystemMonitor.formatHz(s.gpu.curHz, unknown))
                ValueRow(stringResource(R.string.monitor_gpu_max), SystemMonitor.formatHz(s.gpu.maxHz, unknown))
            }
        }

        item {
            SettingsCard(title = stringResource(R.string.monitor_memory_title), icon = Icons.Default.Storage) {
                val memory = s.memory
                LoadRow(
                    label = stringResource(R.string.monitor_ram_used),
                    load = memory?.let { it.usedBytes.toFloat() / it.totalBytes },
                    value = memory?.let {
                        SystemMonitor.formatBytes(it.usedBytes) + " / " + SystemMonitor.formatBytes(it.totalBytes)
                    } ?: unknown
                )
                ValueRow(
                    stringResource(R.string.monitor_ram_available),
                    memory?.let { SystemMonitor.formatBytes(it.availableBytes) } ?: unknown
                )
                val swapTotal = memory?.swapTotalKb
                val swapFree = memory?.swapFreeKb
                if (swapTotal != null && swapFree != null && swapTotal > 0) {
                    val used = swapTotal - swapFree
                    LoadRow(
                        label = stringResource(R.string.monitor_swap),
                        load = used.toFloat() / swapTotal,
                        value = SystemMonitor.formatBytes(used * 1024) + " / " +
                            SystemMonitor.formatBytes(swapTotal * 1024)
                    )
                }
                ValueRow(stringResource(R.string.monitor_ddr), SystemMonitor.formatKhz(s.ddrKhz, unknown))
            }
        }

        item {
            SettingsCard(title = stringResource(R.string.temp_group_battery), icon = Icons.Default.BatteryFull) {
                val b = s.battery
                ValueRow(stringResource(R.string.monitor_battery_level), b.level?.let { "$it%" } ?: unknown)
                ValueRow(
                    stringResource(R.string.monitor_battery_status),
                    stringResource(if (b.charging) R.string.monitor_charging else R.string.monitor_not_charging)
                )
                ValueRow(
                    stringResource(R.string.monitor_voltage),
                    b.volts?.let { String.format(Locale.getDefault(), "%.2f V", it) } ?: unknown
                )
                ValueRow(
                    stringResource(R.string.monitor_current),
                    b.amps?.let { String.format(Locale.getDefault(), "%.2f A", it) } ?: unknown
                )
                ValueRow(stringResource(R.string.monitor_power), watts(b.watts, unknown))
                ValueRow(stringResource(R.string.monitor_temperature), Temperatures.format(b.celsius, unknown))

                // The gauge's own view of the pack: learned capacity against design, and whether
                // it is still taking current
                gauge?.healthPercent?.let { health ->
                    ValueRow(
                        stringResource(R.string.monitor_battery_health),
                        stringResource(
                            R.string.monitor_battery_health_value,
                            health,
                            gauge.learnedMah ?: 0,
                            gauge.designMah ?: 0
                        )
                    )
                }
                gauge?.percentPerHour?.let {
                    ValueRow(
                        stringResource(R.string.monitor_battery_rate),
                        String.format(Locale.getDefault(), "%+.1f %%/h", it)
                    )
                }
                gauge?.cycleCount?.let { ValueRow(stringResource(R.string.monitor_battery_cycles), "$it") }

                val watchOn = rememberPref { EnginePrefs(context).batteryWatch }
                SettingSwitch(
                    title = stringResource(R.string.battery_watch_title),
                    subtitle = stringResource(R.string.battery_watch_summary),
                    checked = watchOn,
                    onCheckedChange = { on ->
                        EnginePrefs(context).batteryWatch = on
                        if (on) BatteryWatchService.start(context) else BatteryWatchService.stop(context)
                    }
                )
            }
        }

        item {
            SettingsCard(title = stringResource(R.string.temp_title), icon = Icons.Default.Thermostat) {
                ValueRow(stringResource(R.string.temp_group_cpu), Temperatures.format(s.temps.cpu, unknown))
                ValueRow(stringResource(R.string.temp_group_gpu), Temperatures.format(s.temps.gpu, unknown))
                ValueRow(stringResource(R.string.temp_group_battery), Temperatures.format(s.temps.battery, unknown))
                ValueRow(stringResource(R.string.temp_group_board), Temperatures.format(s.temps.board, unknown))
                NavRow(
                    title = stringResource(R.string.temp_title),
                    summary = stringResource(R.string.temp_summary),
                    icon = Icons.Default.Whatshot,
                    onClick = { open(Routes.TEMPERATURES) }
                )
            }
        }

        item { FooterText(stringResource(R.string.monitor_footer)) }
    }
}

@Composable
private fun RowScope.StatTile(label: String, value: String) {
    Surface(
        modifier = Modifier.weight(1f),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Clip
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun ValueRow(label: String, value: String, bold: Boolean = false) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (bold) FontWeight.SemiBold else null,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

/** A value row with a bar under it; no bar while [load] is unknown. */
@Composable
private fun LoadRow(label: String, load: Float?, value: String) {
    Column {
        ValueRow(label, value)
        LinearProgressIndicator(
            progress = { (load ?: 0f).coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                .height(6.dp),
            trackColor = MaterialTheme.colorScheme.surfaceVariant
        )
    }
}

private fun watts(watts: Double?, fallback: String): String =
    if (watts == null) fallback else String.format(Locale.getDefault(), "%.1f W", watts)

/** "0-1" for a contiguous run of cores, "0, 2, 5" otherwise. */
private fun cpuRange(cpus: List<Int>): String =
    when {
        cpus.isEmpty() -> ""
        cpus.size > 1 && cpus.zipWithNext().all { (a, b) -> b == a + 1 } -> "${cpus.first()}-${cpus.last()}"
        else -> cpus.joinToString(", ")
    }
