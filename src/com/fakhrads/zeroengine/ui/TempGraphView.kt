/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import com.fakhrads.zeroengine.R
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor

/**
 * A line graph of a few temperatures over the last minutes, newest on the right, with a legend
 * of the current values under it. A missing sample leaves a gap in its line.
 */
class TempGraphView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    /** [values] is oldest first; it holds at most [capacity] samples. */
    data class Series(val label: String, val color: Int, val values: List<Float?>)

    private var series: List<Series> = emptyList()
    private var capacity = 1

    private val linePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2f)
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
    private val gridPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(1f)
            color = context.getColor(R.color.settingslib_materialColorOutlineVariant)
        }
    private val textPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = sp(12f)
            color = context.getColor(R.color.settingslib_materialColorOnSurfaceVariant)
        }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    fun setSeries(series: List<Series>, capacity: Int) {
        this.series = series
        this.capacity = capacity.coerceAtLeast(2)
        contentDescription =
            series.joinToString { s -> "${s.label} ${s.values.lastOrNull()?.let(::degrees) ?: "-"}" }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val all = series.flatMap { it.values }.filterNotNull()
        if (all.isEmpty()) return

        // Whole steps of STEP degrees, at least two of them, so small changes stay readable
        var low = floor(all.min() / STEP) * STEP
        var high = ceil(all.max() / STEP) * STEP
        if (high - low < 2 * STEP) high = low + 2 * STEP
        if (low < 0f) low = 0f

        val labelWidth = textPaint.measureText("100°")
        val left = paddingLeft + labelWidth + dp(8f)
        val right = width - paddingRight.toFloat()

        // Legend entries: a dot, the label and the current value, wrapped onto more rows if needed
        val radius = dp(4f)
        val lineHeight = textPaint.textSize + dp(8f)
        val entries =
            series.map { s ->
                s.color to "${s.label} ${s.values.lastOrNull()?.let(::degrees) ?: "-"}"
            }
        val positions = ArrayList<Pair<Float, Int>>()
        var legendX = left
        var row = 0
        for ((_, text) in entries) {
            val entryWidth = radius * 2 + dp(6f) + textPaint.measureText(text)
            if (legendX > left && legendX + entryWidth > right) {
                legendX = left
                row++
            }
            positions += legendX to row
            legendX += entryWidth + dp(16f)
        }
        val legendHeight = (row + 1) * lineHeight + dp(8f)

        val top = paddingTop + textPaint.textSize / 2
        val bottom = height - paddingBottom - legendHeight

        var step = low
        while (step <= high + 0.01f) {
            val y = yOf(step, low, high, top, bottom)
            canvas.drawLine(left, y, right, y, gridPaint)
            canvas.drawText(
                "${step.toInt()}°",
                paddingLeft.toFloat(),
                y + textPaint.textSize / 3,
                textPaint,
            )
            step += STEP
        }

        val dx = (right - left) / (capacity - 1)
        for (s in series) {
            linePaint.color = s.color
            path.reset()
            var drawing = false
            // Right-aligned: the newest sample sits on the right edge
            val offset = capacity - s.values.size
            s.values.forEachIndexed { i, value ->
                if (value == null) {
                    drawing = false
                    return@forEachIndexed
                }
                val x = left + (offset + i) * dx
                val y = yOf(value, low, high, top, bottom)
                if (drawing) path.lineTo(x, y) else path.moveTo(x, y)
                drawing = true
            }
            canvas.drawPath(path, linePaint)
        }

        entries.forEachIndexed { i, (color, text) ->
            val (x, entryRow) = positions[i]
            val baseline = bottom + dp(8f) + (entryRow + 1) * lineHeight - dp(8f)
            dotPaint.color = color
            canvas.drawCircle(x + radius, baseline - textPaint.textSize / 3, radius, dotPaint)
            canvas.drawText(text, x + radius * 2 + dp(6f), baseline, textPaint)
        }
    }

    private fun yOf(celsius: Float, low: Float, high: Float, top: Float, bottom: Float) =
        bottom - (celsius - low) / (high - low) * (bottom - top)

    private fun degrees(celsius: Float) = String.format(Locale.getDefault(), "%.1f°", celsius)

    private fun dp(value: Float) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun sp(value: Float) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

    private companion object {
        const val STEP = 5f
    }
}
