/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.danmaku

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View

class DanmakuView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    data class Item(
        val id: Long,
        val pkg: String,
        val title: String,
        val text: String,
        var lane: Int,
        var x: Float,
        var y: Float,
        val width: Float,
        val speed: Float,
        val pillRect: RectF = RectF()
    )

    private val density = context.resources.displayMetrics.density
    private val items = ArrayList<Item>()
    private val pendingQueue = ArrayDeque<PendingItem>()

    // The view is the root of a full screen window over the whole game. Invisible, the window
    // keeps its size (so a message can be laid out at once) but has no surface to compose, so
    // the window only costs anything while a message actually crosses the screen.
    private val hideWhenIdle = Runnable {
        if (items.isEmpty() && pendingQueue.isEmpty()) visibility = INVISIBLE
    }

    init {
        visibility = INVISIBLE
    }

    data class PendingItem(val pkg: String, val title: String, val text: String)

    private val pillHeight = 28f * density
    private val pillRadius = 14f * density
    private val paddingH = 12f * density
    private val titleSpacing = 6f * density
    private val laneSpacing = 8f * density
    private val topMargin = 16f * density
    private val maxLanes = 3
    private val speedPxPerSec = 140f * density

    // Paints
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCC0F172A.toInt() // 80% slate 900
        style = Paint.Style.FILL
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x33FFFFFF // 20% white border
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }

    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF38BDF8.toInt() // Sky blue 400
        textSize = 12.5f * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF8FAFC.toInt() // Slate 50
        textSize = 12.5f * density
        typeface = Typeface.DEFAULT
    }

    private var lastFrameTime = 0L
    private var nextId = 1L

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && pendingQueue.isNotEmpty()) {
            drainPendingQueue()
        }
    }

    private fun drainPendingQueue() {
        if (width <= 0) return
        while (pendingQueue.isNotEmpty()) {
            val next = pendingQueue.firstOrNull() ?: break
            if (tryDispatch(next)) {
                pendingQueue.removeFirstOrNull()
            } else {
                break
            }
        }
    }

    fun addDanmaku(pkg: String, title: String, text: String) {
        post {
            // Visible first: a window that was never laid out has no width to place the message
            // in yet, and only a visible one is sure to be
            removeCallbacks(hideWhenIdle)
            visibility = VISIBLE
            val item = PendingItem(pkg, title, text)
            if (!tryDispatch(item)) {
                if (pendingQueue.size < 20) {
                    pendingQueue.addLast(item)
                    postInvalidateOnAnimation()
                }
            }
        }
    }

    private fun tryDispatch(pending: PendingItem): Boolean {
        val w = width.toFloat()
        if (w <= 0) return false

        // Measure widths
        val titleText = if (pending.title.isNotEmpty()) pending.title else ""
        val bodyText = if (pending.text.length > 80) pending.text.substring(0, 77) + "..." else pending.text

        val titleW = if (titleText.isNotEmpty()) titlePaint.measureText(titleText) else 0f
        val bodyW = textPaint.measureText(bodyText)
        val contentW = if (titleW > 0) titleW + titleSpacing + bodyW else bodyW
        val totalW = contentW + (paddingH * 2f)

        // Find available lane
        val lane = findAvailableLane(w)
        if (lane == -1) return false

        val y = topMargin + lane * (pillHeight + laneSpacing)
        val x = w + 10f // start just off screen to the right

        val danmaku = Item(
            id = nextId++,
            pkg = pending.pkg,
            title = titleText,
            text = bodyText,
            lane = lane,
            x = x,
            y = y,
            width = totalW,
            speed = speedPxPerSec
        )

        val wasEmpty = items.isEmpty()
        items.add(danmaku)

        if (wasEmpty) {
            lastFrameTime = SystemClock.uptimeMillis()
            postInvalidateOnAnimation()
        }
        return true
    }

    private fun findAvailableLane(screenWidth: Float): Int {
        val minGap = 50f * density
        for (l in 0 until maxLanes) {
            val lastInLane = items.filter { it.lane == l }.maxByOrNull { it.x + it.width }
            if (lastInLane == null) {
                return l // empty lane
            }
            if (lastInLane.x + lastInLane.width < screenWidth - minGap) {
                return l // sufficient clearance
            }
        }
        return -1
    }

    @SuppressLint("DrawAllocation")
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        // Drain pending queue if view is laid out and lanes are free
        if (pendingQueue.isNotEmpty() && width > 0) {
            drainPendingQueue()
        }

        if (items.isEmpty()) {
            lastFrameTime = 0L
            post(hideWhenIdle)
            return
        }

        val now = SystemClock.uptimeMillis()
        val dt = if (lastFrameTime > 0) ((now - lastFrameTime).coerceIn(0, 100)) / 1000f else 0.016f
        lastFrameTime = now

        val it = items.iterator()
        while (it.hasNext()) {
            val item = it.next()
            item.x -= item.speed * dt

            // If item has moved off the left edge
            if (item.x + item.width < -10f) {
                it.remove()
                continue
            }

            // Draw pill
            item.pillRect.set(item.x, item.y, item.x + item.width, item.y + pillHeight)
            canvas.drawRoundRect(item.pillRect, pillRadius, pillRadius, bgPaint)
            canvas.drawRoundRect(item.pillRect, pillRadius, pillRadius, strokePaint)

            // Draw text
            val textY = item.y + (pillHeight / 2f) - ((textPaint.descent() + textPaint.ascent()) / 2f)
            var curX = item.x + paddingH

            if (item.title.isNotEmpty()) {
                canvas.drawText(item.title, curX, textY, titlePaint)
                curX += titlePaint.measureText(item.title) + titleSpacing
            }
            canvas.drawText(item.text, curX, textY, textPaint)
        }

        if (items.isNotEmpty()) {
            postInvalidateOnAnimation()
        } else {
            lastFrameTime = 0L
            post(hideWhenIdle)
        }
    }

    fun clear() {
        items.clear()
        pendingQueue.clear()
        lastFrameTime = 0L
        removeCallbacks(hideWhenIdle)
        visibility = INVISIBLE
    }
}
