/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.screens

import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.thermal.Temperatures
import com.fakhrads.zeroengine.ui.components.FooterText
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

private class Series(val label: String, val color: Color, val values: List<Float?>)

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
                    Series(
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
                TempGraph(series, colors.outlineVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    series.forEach { s ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(s.color)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = s.label + " " +
                                    Temperatures.format(s.values.lastOrNull(), unknown),
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant
                            )
                        }
                    }
                }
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

@Composable
private fun TempGraph(series: List<Series>, gridColor: Color) {
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(160.dp)
    ) {
        val all = series.flatMap { s -> s.values.filterNotNull() }
        // A few degrees around the readings, so a steady line sits in the middle
        val lo = (all.minOrNull() ?: 30f) - 2f
        val hi = (all.maxOrNull() ?: 40f) + 2f
        val span = (hi - lo).coerceAtLeast(1f)
        for (i in 0..3) {
            val y = size.height * i / 3f
            drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
        }
        val step = size.width / (HISTORY - 1)
        series.forEach { s ->
            // The newest sample is at the right edge
            val offset = HISTORY - s.values.size
            val path = Path()
            var drawing = false
            s.values.forEachIndexed { i, value ->
                if (value == null) {
                    drawing = false
                    return@forEachIndexed
                }
                val x = (offset + i) * step
                val y = size.height * (1f - (value - lo) / span)
                if (drawing) path.lineTo(x, y) else path.moveTo(x, y)
                drawing = true
            }
            drawPath(
                path,
                s.color,
                style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }
    }
}
