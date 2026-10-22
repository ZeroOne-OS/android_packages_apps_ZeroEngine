/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.floating

import android.app.ActivityManager.RunningTaskInfo
import android.app.ActivityTaskManager
import android.app.TaskStackListener
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.HandlerThread
import android.os.RemoteException
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.window.WindowContainerToken
import com.fakhrads.zeroengine.R
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A frame for every floating window: a title bar above it with the app, a drag area and the
 * minimize, full screen and close buttons, and a grip on its bottom corner to resize it. The
 * window manager gives freeform windows no frame of their own on this device (desktop mode would
 * take over the whole display), so the frames are small overlay windows that follow the task.
 *
 * Moving and resizing set the task bounds from a background thread, and the frame follows the
 * bounds it has just set, so dragging does not wait for the window manager to answer.
 */
class FloatingFrames(
    private val context: Context,
    private val windows: FloatingWindows,
    private val main: Handler,
) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val pm = context.packageManager
    private val density = context.resources.displayMetrics.density
    private val frames = mutableMapOf<Int, Frame>()
    private val thread = HandlerThread("ZeroEngineFrames").apply { start() }
    private val wm = Handler(thread.looper)
    private var registered = false

    private val barHeight = dp(BAR_DP)
    private val gripSize = dp(GRIP_DP)

    private val refresh = Runnable { refreshNow() }

    private val listener =
        object : TaskStackListener() {
            override fun onTaskStackChanged() = schedule()

            override fun onTaskMovedToFront(taskInfo: RunningTaskInfo) = schedule()

            override fun onTaskRemoved(taskId: Int) = schedule()

            override fun onTaskFocusChanged(taskId: Int, focused: Boolean) = schedule()
        }

    fun start() {
        if (registered) return
        try {
            ActivityTaskManager.getService().registerTaskStackListener(listener)
            registered = true
        } catch (e: RemoteException) {
            Log.e(TAG, "Cannot watch the tasks", e)
        }
        schedule()
    }

    fun stop() {
        if (registered) {
            try {
                ActivityTaskManager.getService().unregisterTaskStackListener(listener)
            } catch (e: RemoteException) {
                Log.e(TAG, "Cannot stop watching the tasks", e)
            }
            registered = false
        }
        main.removeCallbacks(refresh)
        main.post {
            frames.values.toList().forEach { it.remove() }
            frames.clear()
        }
        thread.quitSafely()
    }

    /** Looks at the windows again once the changes settle. Safe to call from any thread. */
    fun schedule(delayMs: Long = SETTLE_MS) {
        main.removeCallbacks(refresh)
        main.postDelayed(refresh, delayMs)
    }

    private fun refreshNow() {
        val shown =
            windows.tasks().filter { it.visible && !it.minimized && it.token != null && !it.bounds.isEmpty }
        val ids = shown.map { it.taskId }.toSet()
        frames.keys.filter { it !in ids }.forEach { frames.remove(it)?.remove() }
        for (task in shown) {
            val frame = frames.getOrPut(task.taskId) { Frame(task).also { it.add() } }
            if (!frame.busy) frame.follow(task.bounds)
        }
        // The task stack listener misses some changes (rotation, a window moved by the system)
        if (frames.isNotEmpty()) schedule(POLL_MS)
    }

    private inner class Frame(task: FloatingTask) {
        val taskId = task.taskId
        private val token: WindowContainerToken = task.token!!
        private val pkg = task.pkg
        var bounds = Rect(task.bounds)
            private set
        // A drag or resize is under way: the frame owns the bounds until it ends
        var busy = false
            private set

        private val bar = buildBar()
        private val grip = buildGrip()
        private val barParams = params(0, barHeight)
        private val gripParams = params(gripSize, gripSize)
        private var added = false

        // The last bounds set by a drag, sent by the background thread
        private var pending: Rect? = null

        fun add() {
            place()
            try {
                windowManager.addView(bar, barParams)
                windowManager.addView(grip, gripParams)
                added = true
            } catch (e: RuntimeException) {
                Log.e(TAG, "Cannot show the frame of task $taskId", e)
            }
        }

        fun remove() {
            if (!added) return
            added = false
            runCatching { windowManager.removeView(bar) }
            runCatching { windowManager.removeView(grip) }
        }

        /** The window moved or changed size without us (opened, rotated): the frame follows. */
        fun follow(newBounds: Rect) {
            val fixed = keepBarOnScreen(newBounds)
            if (fixed != newBounds) send(fixed)
            if (fixed == bounds) return
            bounds = fixed
            layout()
        }

        private fun place() {
            barParams.x = bounds.left
            barParams.y = bounds.top - barHeight
            barParams.width = bounds.width()
            gripParams.x = bounds.right - gripSize
            gripParams.y = bounds.bottom - gripSize
        }

        private fun layout() {
            if (!added) return
            place()
            runCatching { windowManager.updateViewLayout(bar, barParams) }
            runCatching { windowManager.updateViewLayout(grip, gripParams) }
        }

        /** Applies [newBounds] to the window and moves the frame with it. */
        private fun move(newBounds: Rect) {
            if (newBounds == bounds) return
            bounds = newBounds
            layout()
            send(newBounds)
        }

        private fun send(newBounds: Rect) {
            synchronized(this) {
                val queued = pending != null
                pending = Rect(newBounds)
                if (queued) return
            }
            wm.post {
                val next =
                    synchronized(this) {
                        pending.also { pending = null }
                    } ?: return@post
                windows.setBounds(token, next)
            }
        }

        /**
         * The window should be where the frame says once the transaction is through. When it is not
         * the transaction did nothing, so the activity manager sets the bounds instead.
         */
        private fun verify() {
            val wanted = Rect(bounds)
            wm.postDelayed(
                {
                    val actual = windows.tasks().firstOrNull { it.taskId == taskId }?.bounds ?: return@postDelayed
                    if (actual == wanted) {
                        Log.d(TAG, "task $taskId followed the transaction to $actual")
                    } else {
                        Log.w(TAG, "task $taskId is at $actual, wanted $wanted: resizing it directly")
                        windows.resizeTask(taskId, wanted)
                    }
                },
                VERIFY_MS,
            )
        }

        private fun screen() = windowManager.currentWindowMetrics.bounds

        /** The title bar sits above the window, so the window cannot start higher than it is tall. */
        private fun keepBarOnScreen(b: Rect): Rect {
            val s = screen()
            val top = b.top.coerceIn(s.top + barHeight, max(s.top + barHeight, s.bottom - barHeight))
            return if (top == b.top) b else Rect(b.left, top, b.right, top + b.height())
        }

        private fun buildBar(): View {
            val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
            val icon = runCatching { pm.getApplicationIcon(pkg) }.getOrNull()
            return LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background =
                    GradientDrawable().apply {
                        setColor(BAR)
                        val r = dp(10).toFloat()
                        cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                    }
                setPadding(dp(8), 0, 0, 0)
                addView(ImageView(context).apply { setImageDrawable(icon) }, LinearLayout.LayoutParams(dp(18), dp(18)))
                addView(
                    TextView(context).apply {
                        text = label
                        setTextColor(TEXT)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        maxLines = 1
                        setPadding(dp(8), 0, dp(8), 0)
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                addView(button(R.drawable.ic_overlay_minimize) { windows.minimize(taskId); schedule(60) })
                addView(button(R.drawable.ic_overlay_fullscreen) { windows.fullscreen(taskId); schedule(60) })
                addView(button(R.drawable.ic_overlay_close) { windows.close(taskId); schedule(60) })
                setOnTouchListener(dragListener())
            }
        }

        private fun button(icon: Int, onClick: () -> Unit) =
            ImageView(context).apply {
                setImageResource(icon)
                setColorFilter(TEXT)
                setPadding(dp(7), dp(7), dp(7), dp(7))
                layoutParams = LinearLayout.LayoutParams(barHeight, barHeight)
                setOnClickListener { onClick() }
            }

        private fun buildGrip(): View =
            object : View(context) {
                private val paint =
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = GRIP
                        strokeWidth = dp(2).toFloat()
                        strokeCap = Paint.Cap.ROUND
                    }

                override fun onDraw(canvas: Canvas) {
                    val w = width.toFloat()
                    val h = height.toFloat()
                    val m = dp(5).toFloat()
                    for (i in 0..2) {
                        val d = m + i * dp(5)
                        canvas.drawLine(w - m, h - d - dp(1), w - d - dp(1), h - m, paint)
                    }
                }
            }.apply { setOnTouchListener(resizeListener()) }

        private fun dragListener(): View.OnTouchListener {
            var downX = 0f
            var downY = 0f
            var start = Rect()
            return View.OnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        start = Rect(bounds)
                        busy = true
                        Log.d(TAG, "task $taskId touch started at $bounds")
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val s = screen()
                        val keep = dp(KEEP_DP)
                        val left = (start.left + (event.rawX - downX)).roundToInt()
                            .coerceIn(s.left + keep - start.width(), s.right - keep)
                        val top = (start.top + (event.rawY - downY)).roundToInt()
                            .coerceIn(s.top + barHeight, max(s.top + barHeight, s.bottom - barHeight))
                        move(Rect(left, top, left + start.width(), top + start.height()))
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        busy = false
                        Log.d(TAG, "task $taskId touch ended at $bounds")
                        verify()
                        schedule(150)
                        true
                    }
                    else -> false
                }
            }
        }

        private fun resizeListener(): View.OnTouchListener {
            var downX = 0f
            var downY = 0f
            var start = Rect()
            return View.OnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        start = Rect(bounds)
                        busy = true
                        Log.d(TAG, "task $taskId touch started at $bounds")
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val s = screen()
                        val right = (start.right + (event.rawX - downX)).roundToInt()
                            .coerceIn(start.left + dp(MIN_WIDTH_DP), max(start.left + dp(MIN_WIDTH_DP), s.right))
                        val bottom = (start.bottom + (event.rawY - downY)).roundToInt()
                            .coerceIn(start.top + dp(MIN_HEIGHT_DP), max(start.top + dp(MIN_HEIGHT_DP), s.bottom))
                        move(Rect(start.left, start.top, right, bottom))
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        busy = false
                        Log.d(TAG, "task $taskId touch ended at $bounds")
                        verify()
                        schedule(150)
                        true
                    }
                    else -> false
                }
            }
        }

        private fun params(width: Int, height: Int) =
            WindowManager.LayoutParams(
                    width,
                    height,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT,
                )
                .apply {
                    gravity = Gravity.TOP or Gravity.LEFT
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    title = "ZeroEngine frame"
                    setTrustedOverlay()
                }
    }

    private fun dp(value: Int) = (value * density).roundToInt()

    companion object {
        private const val TAG = "ZeroEngineFrames"
        private const val SETTLE_MS = 80L
        private const val POLL_MS = 700L
        private const val VERIFY_MS = 350L
        private const val BAR_DP = 32
        private const val GRIP_DP = 30
        private const val KEEP_DP = 96
        private const val MIN_WIDTH_DP = 200
        private const val MIN_HEIGHT_DP = 240
        private val BAR = Color.parseColor("#F20D1117")
        private val TEXT = Color.parseColor("#FFE6EDF3")
        private val GRIP = Color.parseColor("#B3E6EDF3")
    }
}
