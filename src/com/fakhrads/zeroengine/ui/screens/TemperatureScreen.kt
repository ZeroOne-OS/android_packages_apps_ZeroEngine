/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.screens

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.DeveloperBoard
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.SettingsInputAntenna
import androidx.compose.material.icons.filled.ShowChart
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.thermal.Temperatures
import com.fakhrads.zeroengine.ui.components.FooterText
import com.fakhrads.zeroengine.ui.components.GraphLegend
import com.fakhrads.zeroengine.ui.components.GraphSeries
import com.fakhrads.zeroengine.ui.components.HistoryGraph
import com.fakhrads.zeroengine.ui.components.SettingsCard
import com.fakhrads.zeroengine.ui.components.SubScaffold
import com.fakhrads.zeroengine.ui.rememberPolled

private const val REFRESH_MS = 2000L

// Five minutes of samples at REFRESH_MS
private const val HISTORY = (5 * 60 * 1000 / REFRESH_MS).toInt()

private val GRAPHED =
    listOf(
        Temperatures.Group.CPU,
        Temperatures.Group.GPU,
        Temperatures.Group.BATTERY,
        Temperatures.Group.BOARD,
    )

/** Every temperature the app can read, with the hottest of the main groups over time. */
@Composable
fun TemperatureScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val snapshot = rememberPolled<Temperatures.Snapshot?>(REFRESH_MS, null) {
        Temperatures.read(context.applicationContext)
    }
    val history = remember { GRAPHED.associateWith { mutableStateListOf<Float?>() } }
    LaunchedEffect(snapshot) {
        val s = snapshot ?: return@LaunchedEffect
        history.forEach { (group, samples) ->
            samples.add(s.hottest(group))
            while (samples.size > HISTORY) samples.removeAt(0)
        }
    }
    val colors = MaterialTheme.colorScheme
    val unknown = stringResource(R.string.temp_unknown)

    SubScaffold(title = stringResource(R.string.temp_title), onBack = onBack) {
        item {
            SettingsCard(title = stringResource(R.string.temp_graph_title), icon = Icons.Default.ShowChart) {
                val series = history.map { (group, samples) ->
                    GraphSeries(
                        stringResource(group.title),
                        when (group) {
                            Temperatures.Group.CPU -> colors.error
                            Temperatures.Group.GPU -> colors.tertiary
                            Temperatures.Group.BATTERY -> colors.primary
                            else -> colors.secondary
                        },
                        samples.toList()
                    )
                }
                // A few degrees around the readings, so a steady line sits in the middle
                HistoryGraph(series, HISTORY, margin = 2f)
                GraphLegend(series.map { it to Temperatures.format(it.values.lastOrNull(), unknown) })
            }
        }

        val s = snapshot
        if (s != null) {
            // A fixed order, so the rows do not jump around as the readings change
            val byGroup = s.readings
                .sortedWith(compareBy({ it.group.ordinal }, { it.name }))
                .groupBy { it.group }
            Temperatures.Group.entries.forEach { group ->
                val readings = byGroup[group] ?: return@forEach
                item(key = group.name) {
                    SettingsCard(title = stringResource(group.title), icon = groupIcon(group)) {
                        readings.forEach { reading ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = reading.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = Temperatures.format(reading.celsius, unknown),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.primary
                                )
                            }
                        }
                    }
                }
            }
            if (s.readings.isEmpty()) item { FooterText(stringResource(R.string.temp_none)) }
            if (s.denied > 0) item { FooterText(stringResource(R.string.temp_denied, s.denied)) }
        } else {
            item { Loading() }
        }
    }
}

private fun groupIcon(group: Temperatures.Group) =
    when (group) {
        Temperatures.Group.CPU -> Icons.Default.Memory
        Temperatures.Group.GPU -> Icons.Default.ViewInAr
        Temperatures.Group.BATTERY -> Icons.Default.BatteryFull
        Temperatures.Group.BOARD -> Icons.Default.DeveloperBoard
        Temperatures.Group.SKIN -> Icons.Default.Smartphone
        Temperatures.Group.MODEM -> Icons.Default.SettingsInputAntenna
        else -> Icons.Default.Thermostat
    }
