/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import org.zeroone.support.expressive.LocalSegments

/** One line of a [HistoryGraph]: the samples, oldest first, null where there was no reading. */
class GraphSeries(val label: String, val color: Color, val values: List<Float?>)

/**
 * Lines over the last [capacity] samples, the newest at the right edge. With [range] the scale is
 * fixed (a load from 0 to 100); without it the scale follows the readings, [margin] around them.
 */
@Composable
fun HistoryGraph(
    series: List<GraphSeries>,
    capacity: Int,
    range: ClosedFloatingPointRange<Float>? = null,
    margin: Float = 0f,
) {
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    Canvas(
        modifier = Modifier
            .padding(if (LocalSegments.current != null) 16.dp else 0.dp)
            .fillMaxWidth()
            .height(148.dp)
    ) {
        val all = series.flatMap { s -> s.values.filterNotNull() }
        val lo = range?.start ?: ((all.minOrNull() ?: 0f) - margin)
        val hi = range?.endInclusive ?: ((all.maxOrNull() ?: 1f) + margin)
        val span = (hi - lo).coerceAtLeast(1f)
        for (i in 0..3) {
            val y = size.height * i / 3f
            drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
        }
        val step = size.width / (capacity - 1).coerceAtLeast(1)
        series.forEach { s ->
            val offset = capacity - s.values.size
            val path = Path()
            var drawing = false
            s.values.forEachIndexed { i, value ->
                if (value == null) {
                    drawing = false
                    return@forEachIndexed
                }
                val x = (offset + i) * step
                val y = size.height * (1f - ((value - lo) / span).coerceIn(0f, 1f))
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

/** The color dots under a graph, each with its label and the current value. */
@Composable
fun GraphLegend(entries: List<Pair<GraphSeries, String>>) {
    FlowRow(
        modifier = Modifier.padding(if (LocalSegments.current != null) 14.dp else 0.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        entries.forEach { (s, value) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(s.color)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = s.label + " " + value,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
