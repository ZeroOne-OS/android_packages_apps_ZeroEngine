/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * Lightweight, non-touchable tactical aim reticle overlay centered over the active game.
 * Uses FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE so touch input passes straight to the game
 * with zero latency overhead.
 */
class CrosshairOverlay(private val context: Context) {

    private val wm = context.getSystemService(WindowManager::class.java)
    private var view: ReticleView? = null
    private var params: WindowManager.LayoutParams? = null

    val isShowing: Boolean get() = view != null

    fun show(
        style: Int,
        colorIndex: Int,
        sizePreset: Int,
        offsetXdp: Int = 0,
        offsetYdp: Int = 0,
    ) {
        val density = context.resources.displayMetrics.density
        val boxPx = (64f * density).toInt()
        val offX = (offsetXdp * density).toInt()
        val offY = (offsetYdp * density).toInt()

        val existing = view
        if (existing != null) {
            existing.configure(style, colorIndex, sizePreset)
            params?.let { lp ->
                lp.x = offX
                lp.y = offY
                runCatching { wm?.updateViewLayout(existing, lp) }
            }
            return
        }

        val reticle = ReticleView(context).apply {
            configure(style, colorIndex, sizePreset)
        }
        val lp = WindowManager.LayoutParams(
            boxPx,
            boxPx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.CENTER
            x = offX
            y = offY
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            // Else the system fades it to 80% and tells the game that its touches are obscured
            setTrustedOverlay()
        }
        if (runCatching { wm?.addView(reticle, lp); true }.getOrDefault(false)) {
            view = reticle
            params = lp
        }
    }

    fun hide() {
        val v = view ?: return
        runCatching { wm?.removeViewImmediate(v) }
        view = null
        params = null
    }

    private class ReticleView(context: Context) : View(context) {
        private var style = STYLE_CROSS
        private var color = COLORS[0]
        private var sizeScale = 1f

        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = 0xAA000000.toInt()
        }

        fun configure(styleId: Int, colorIdx: Int, sizeId: Int) {
            style = styleId.coerceIn(STYLE_DOT, STYLE_CHEVRON)
            color = COLORS[colorIdx.coerceIn(0, COLORS.lastIndex)]
            sizeScale = when (sizeId) {
                0 -> 0.78f
                2 -> 1.28f
                else -> 1.0f
            }
            stroke.color = color
            fill.color = color
            invalidate()
        }

        private fun dp(v: Float): Float =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width * 0.5f
            val cy = height * 0.5f
            val sw = dp(1.9f) * sizeScale
            stroke.strokeWidth = sw
            outline.strokeWidth = sw + dp(1.4f)

            when (style) {
                STYLE_DOT -> {
                    val r = dp(2.4f) * sizeScale
                    outline.style = Paint.Style.FILL
                    canvas.drawCircle(cx, cy, r + dp(0.9f), outline)
                    outline.style = Paint.Style.STROKE
                    canvas.drawCircle(cx, cy, r, fill)
                }
                STYLE_CROSS -> {
                    val gap = dp(3.5f) * sizeScale
                    val len = dp(9.5f) * sizeScale
                    drawLineWithOutline(canvas, cx - gap - len, cy, cx - gap, cy)
                    drawLineWithOutline(canvas, cx + gap, cy, cx + gap + len, cy)
                    drawLineWithOutline(canvas, cx, cy - gap - len, cx, cy - gap)
                    drawLineWithOutline(canvas, cx, cy + gap, cx, cy + gap + len)
                    canvas.drawCircle(cx, cy, dp(1.2f) * sizeScale, fill)
                }
                STYLE_CIRCLE_DOT -> {
                    val rad = dp(8.5f) * sizeScale
                    canvas.drawCircle(cx, cy, rad, outline)
                    canvas.drawCircle(cx, cy, rad, stroke)
                    canvas.drawCircle(cx, cy, dp(1.8f) * sizeScale, fill)
                }
                STYLE_CHEVRON -> {
                    val w = dp(7.5f) * sizeScale
                    val h = dp(6.0f) * sizeScale
                    drawLineWithOutline(canvas, cx - w, cy + h, cx, cy)
                    drawLineWithOutline(canvas, cx, cy, cx + w, cy + h)
                    canvas.drawCircle(cx, cy, dp(1.3f) * sizeScale, fill)
                }
            }
        }

        private fun drawLineWithOutline(c: Canvas, x1: Float, y1: Float, x2: Float, y2: Float) {
            c.drawLine(x1, y1, x2, y2, outline)
            c.drawLine(x1, y1, x2, y2, stroke)
        }
    }

    companion object {
        const val STYLE_DOT = 0
        const val STYLE_CROSS = 1
        const val STYLE_CIRCLE_DOT = 2
        const val STYLE_CHEVRON = 3

        val COLORS = intArrayOf(
            0xFF00F0FF.toInt(), // Neon Cyan
            0xFF39FF14.toInt(), // Tactical Green
            0xFFFF3B30.toInt(), // Crimson Red
            0xFFFFEA00.toInt(), // Laser Yellow
            0xFFFFFFFF.toInt(), // Pure White
        )
    }
}
