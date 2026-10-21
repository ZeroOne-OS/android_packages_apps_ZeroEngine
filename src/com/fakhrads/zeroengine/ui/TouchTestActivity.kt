/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Switch
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.touch.Backend
import com.fakhrads.zeroengine.touch.Touch

/** Measures the touch report rate while a finger moves, with game mode on or off. */
class TouchTestActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Touch.attach(this)

        val root = FrameLayout(this)
        root.addView(RateView(this), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        val controls = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        controls.addView(
            Switch(this).apply {
                text = getString(R.string.touch_test_game_mode)
                setTextColor(Color.WHITE)
                setOnCheckedChangeListener { _, checked -> Touch.setGameMode(checked) }
            }
        )
        if (Touch.backend == Backend.HAL) {
            controls.addView(
                Switch(this).apply {
                    text = getString(R.string.touch_test_super_report)
                    setTextColor(Color.WHITE)
                    setOnCheckedChangeListener { _, checked -> Touch.setSuperReport(checked) }
                }
            )
        }
        val margin = (24 * resources.displayMetrics.density).toInt()
        root.addView(
            controls,
            FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                topMargin = margin
                marginEnd = margin
            },
        )
        setContentView(root)
    }

    override fun onPause() {
        super.onPause()
        // The engine sets it again when a game comes back to the front
        Touch.setGameMode(false)
    }

    private class RateView(context: Context) : View(context) {

        private val samples = ArrayDeque<Long>()
        private val deltas = ArrayDeque<Long>()
        private var lastTime = 0L
        private var instant = 0
        private var average = 0
        private var peak = 0
        private var touchX = -1f
        private var touchY = -1f
        private var tracking = false

        private val background = Paint().apply { color = Color.BLACK }
        private val ratePaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.GREEN
                textSize = 150f
                isFakeBoldText = true
            }
        private val infoPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 44f
            }
        private val crossPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.CYAN
                strokeWidth = 3f
            }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    tracking = true
                    samples.clear()
                    deltas.clear()
                    lastTime = 0L
                    peak = 0
                    sample(event.eventTime)
                }
                MotionEvent.ACTION_MOVE -> {
                    for (i in 0 until event.historySize) sample(event.getHistoricalEventTime(i))
                    sample(event.eventTime)
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> tracking = false
            }
            touchX = event.x
            touchY = event.y
            recompute(event.eventTime)
            invalidate()
            return true
        }

        private fun sample(time: Long) {
            if (lastTime in 1 until time) {
                val delta = time - lastTime
                if (delta in 1L..100L) {
                    deltas.addLast(delta)
                    while (deltas.size > SMOOTH_SAMPLES) deltas.removeFirst()
                }
            }
            lastTime = time
            samples.addLast(time)
        }

        private fun recompute(now: Long) {
            while (samples.isNotEmpty() && now - samples.first() > 1000L) samples.removeFirst()
            average = samples.size
            val sum = deltas.sum()
            instant = if (sum > 0) (1000L * deltas.size / sum).toInt() else 0
            if (tracking && instant > peak) peak = instant
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), background)
            if (tracking && touchX >= 0f) {
                canvas.drawLine(touchX, 0f, touchX, height.toFloat(), crossPaint)
                canvas.drawLine(0f, touchY, width.toFloat(), touchY, crossPaint)
            }
            canvas.drawText("$instant Hz", 60f, 230f, ratePaint)
            canvas.drawText(
                context.getString(R.string.touch_test_stats, peak, average),
                60f,
                310f,
                infoPaint,
            )
            canvas.drawText(
                context.getString(
                    if (tracking) R.string.touch_test_keep_dragging else R.string.touch_test_hint
                ),
                60f,
                height - 90f,
                infoPaint,
            )
        }

        companion object {
            private const val SMOOTH_SAMPLES = 8
        }
    }
}
