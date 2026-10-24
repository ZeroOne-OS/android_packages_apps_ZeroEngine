/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.floating

import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.ActivityTaskManager
import android.app.TaskStackListener
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.os.RemoteException
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import com.fakhrads.zeroengine.engine.EnginePrefs
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Apps in floating windows that belong to ZeroEngine instead of the window manager: every app runs
 * on a virtual display of its own, and an overlay window shows that display. The window manager
 * has no frame for freeform windows on this device, but an overlay is ours to move, resize and
 * close, and the game underneath is never touched (the app is not on its display at all).
 *
 * Implements native Mi Freeform behavior:
 * - Dynamic drawing size adaptation (resolusi draw kanvas virtual display) rather than static DPI zoom.
 * - Dynamic density scaling so mobile applications (Instagram, Telegram) always see a clean ~360dp phone viewport.
 * - Gesture-driven UI: sleek top handle pill (drag to move, double-tap fullscreen, fling corner to dock),
 *   bottom handle pill (swipe up close, swipe down fullscreen), and smooth corner resize.
 */
class VirtualWindows(private val context: Context, private val main: Handler) {

    private val displayManager = context.getSystemService(DisplayManager::class.java)
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val inputManager = context.getSystemService(InputManager::class.java)
    private val activityManager = context.getSystemService(ActivityManager::class.java)
    private val density = context.resources.displayMetrics.density
    private val windows = CopyOnWriteArrayList<VirtualWindow>()
    private var listening = false

    private val check = Runnable { closeEmptyWindows() }

    private val listener =
        object : TaskStackListener() {
            override fun onTaskStackChanged() = scheduleCheck()

            override fun onTaskRemoved(taskId: Int) = scheduleCheck()
        }

    /** Whether apps open in these windows (the setting), instead of freeform tasks. */
    val enabled: Boolean
        get() = EnginePrefs(context).virtualWindows

    /** Opens [pkg] in a window, or shows its window again. */
    fun open(pkg: String) = onMain {
        windows.firstOrNull { it.pkg == pkg }?.let {
            it.restore()
            return@onMain
        }
        val intent = context.packageManager.getLaunchIntentForPackage(pkg)
        if (intent == null) {
            Log.w(TAG, "$pkg has no launcher activity")
            return@onMain
        }
        VirtualWindow(pkg, intent).show()
    }

    /** The open windows. A window's id is its display id, negated so it never meets a task id. */
    fun list(): List<FloatingTask> =
        windows.filter { it.displayId >= 0 }.map { FloatingTask(-it.displayId, it.pkg, it.minimized, it.bounds()) }

    fun minimize(taskId: Int) = onMain { find(taskId)?.minimize() }

    fun restore(taskId: Int) = onMain { find(taskId)?.restore() }

    fun fullscreen(taskId: Int) = onMain { find(taskId)?.fullscreen() }

    fun close(taskId: Int) = onMain { find(taskId)?.close(removeTasks = true) }

    fun stop() = onMain {
        windows.toList().forEach { it.close(removeTasks = true) }
        unlisten()
    }

    private fun find(taskId: Int) = windows.firstOrNull { it.displayId >= 0 && -it.displayId == taskId }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == main.looper) block() else main.post(block)
    }

    private fun listen() {
        if (listening) return
        try {
            ActivityTaskManager.getService().registerTaskStackListener(listener)
            listening = true
        } catch (e: RemoteException) {
            Log.e(TAG, "Cannot watch the tasks", e)
        }
    }

    private fun unlisten() {
        if (!listening || windows.isNotEmpty()) return
        try {
            ActivityTaskManager.getService().unregisterTaskStackListener(listener)
        } catch (e: RemoteException) {
            Log.e(TAG, "Cannot stop watching the tasks", e)
        }
        listening = false
    }

    private fun scheduleCheck() {
        main.removeCallbacks(check)
        main.postDelayed(check, CHECK_MS)
    }

    /** An app that closes itself leaves an empty display: its window goes with it. */
    private fun closeEmptyWindows() {
        for (window in windows.toList()) {
            if (window.displayId < 0) continue
            if (window.tasks().isNotEmpty()) window.sawTask = true else if (window.sawTask) window.close(false)
        }
    }

    private fun displayFlags(): Int {
        val override = Settings.Secure.getInt(context.contentResolver, SETTING_FLAGS, -1)
        if (override >= 0) return override
        // Secure content stays black on purpose: the overlay can be recorded
        return DisplayManager.VIRTUAL_DISPLAY_FLAG_TRUSTED or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH
    }

    private fun dp(value: Int) = (value * density).roundToInt()

    private inner class VirtualWindow(val pkg: String, private val intent: Intent) :
        TextureView.SurfaceTextureListener {
        var displayId = -1
            private set
        var minimized = false
            private set
        // An app was seen on the display, so an empty display later means it was closed
        var sawTask = false

        private var virtualDisplay: VirtualDisplay? = null
        private var surface: Surface? = null
        private var closed = false
        private var displayWidth = 0
        private var displayHeight = 0
        private var dpi = 0
        private var contentWidth: Int
        private var contentHeight: Int

        private val texture =
            TextureView(context).apply {
                surfaceTextureListener = this@VirtualWindow
                setOnTouchListener { _, event ->
                    forward(event)
                    true
                }
            }
        private val params: WindowManager.LayoutParams
        private val root: View
        private var bubble: View? = null
        private var lastTopTapTime = 0L

        init {
            val s = screen()
            val isLandscape = s.width() > s.height()
            if (isLandscape) {
                // In landscape (e.g. over a game):
                // Height ~86% of display height to maximize vertical room for mobile feed
                val targetHeight = (s.height() * 0.86f).roundToInt()
                // Mobile portrait aspect ratio: 9:16
                val targetWidth = (targetHeight * (9f / 16f)).roundToInt()
                contentHeight = targetHeight
                contentWidth = targetWidth
            } else {
                // In portrait:
                // Width ~74% of screen width, aspect ratio 9:16
                val targetWidth = (s.width() * 0.74f).roundToInt().coerceAtLeast(dp(MIN_WIDTH_DP))
                val targetHeight = (targetWidth * (16f / 9f)).roundToInt().coerceAtMost((s.height() * 0.78f).roundToInt())
                contentWidth = targetWidth
                contentHeight = targetHeight
            }

            dpi = computeDpi(contentWidth)

            val stagger = (windows.size % 4) * dp(24)
            params =
                WindowManager.LayoutParams(
                        contentWidth,
                        contentHeight,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                        PixelFormat.TRANSLUCENT,
                    )
                    .apply {
                        gravity = Gravity.TOP or Gravity.START
                        x = if (isLandscape) {
                            max(dp(16), s.width() - contentWidth - dp(24) - stagger)
                        } else {
                            max(dp(16), (s.width() - contentWidth) / 2 + stagger)
                        }
                        y = max(dp(36), (s.height() - contentHeight) / 2 + stagger)
                        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                        title = "ZeroEngine window"
                        setTrustedOverlay()
                    }
            root = buildRoot()
        }

        fun show() {
            try {
                windowManager.addView(root, params)
                windows.add(this)
            } catch (e: RuntimeException) {
                Log.e(TAG, "Cannot show the window of $pkg", e)
            }
        }

        /** Where the app is on the screen. */
        fun bounds() = Rect(params.x, params.y, params.x + params.width, params.y + params.height)

        fun tasks(): List<ActivityManager.RunningTaskInfo> =
            try {
                activityManager.getRunningTasks(MAX_TASKS).filter { it.displayId == displayId }
            } catch (e: RuntimeException) {
                emptyList()
            }

        fun minimize() {
            if (minimized || closed) return
            hideResizePreview()
            minimized = true
            root.visibility = View.GONE
            params.alpha = 0f
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            update()
            showBubble()
        }

        fun restore() {
            if (!minimized || closed) return
            minimized = false
            root.visibility = View.VISIBLE
            params.alpha = 1f
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            update()
            bubble?.let { runCatching { windowManager.removeView(it) } }
            bubble = null
        }

        /** Hands the app to the main display, where it is a normal full screen app. */
        fun fullscreen() {
            for (task in tasks()) {
                try {
                    ActivityTaskManager.getService().moveRootTaskToDisplay(task.taskId, Display.DEFAULT_DISPLAY)
                } catch (e: Exception) {
                    Log.e(TAG, "Cannot move task ${task.taskId} to the main display", e)
                }
            }
            close(removeTasks = false)
        }

        fun close(removeTasks: Boolean) {
            if (closed) return
            closed = true
            hideResizePreview()
            root.visibility = View.GONE
            if (removeTasks) {
                for (task in tasks()) {
                    try {
                        ActivityTaskManager.getService().removeTask(task.taskId)
                    } catch (e: Exception) {
                        Log.e(TAG, "Cannot close task ${task.taskId}", e)
                    }
                }
            }
            bubble?.let { runCatching { windowManager.removeView(it) } }
            runCatching { windowManager.removeView(root) }
            virtualDisplay?.release()
            surface?.release()
            windows.remove(this)
            unlisten()
        }

        override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
            if (closed || virtualDisplay != null) return
            val target = Surface(texture)
            surface = target
            displayWidth = width
            displayHeight = height
            dpi = computeDpi(width)
            val display =
                try {
                    displayManager.createVirtualDisplay("ZeroEngine $pkg", width, height, dpi, target, displayFlags())
                } catch (e: RuntimeException) {
                    Log.e(TAG, "Cannot create the display of $pkg", e)
                    null
                }
            if (display == null) {
                close(false)
                return
            }
            virtualDisplay = display
            displayId = display.display.displayId
            Log.i(TAG, "$pkg runs on display $displayId (${width}x$height, $dpi dpi, flags ${displayFlags()})")
            // The keyboard opens inside the window, not over the game
            runCatching { windowManager.setDisplayImePolicy(displayId, WindowManager.DISPLAY_IME_POLICY_LOCAL) }
                .onFailure { Log.w(TAG, "Cannot keep the keyboard in the window", it) }
            listen()
            launch()
        }

        override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {}

        override fun onSurfaceTextureDestroyed(texture: SurfaceTexture) = true

        override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}

        private fun launch() {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val options = ActivityOptions.makeBasic().apply { setLaunchDisplayId(displayId) }
            try {
                context.startActivityAsUser(intent, options.toBundle(), UserHandle.CURRENT)
            } catch (e: RuntimeException) {
                Log.e(TAG, "Cannot open $pkg on display $displayId", e)
                close(false)
            }
        }

        /** Commits the new physical drawing bounds and dynamically scaled density to the virtual display. */
        private fun applySize() {
            val width = params.width
            val height = params.height
            val display = virtualDisplay ?: return
            if (closed || width <= 0 || height <= 0) return
            if (width == displayWidth && height == displayHeight) return
            displayWidth = width
            displayHeight = height
            val newDpi = computeDpi(width)
            dpi = newDpi
            display.resize(width, height, newDpi)
            Log.d(TAG, "display $displayId resized to ${width}x$height @ $newDpi dpi")
        }

        /** Dynamically scales display density so smallest width is kept at standard ~360dp phone dimensions. */
        private fun computeDpi(widthPx: Int): Int {
            return ((widthPx.toFloat() / 360f) * 160f).roundToInt().coerceIn(160, 480)
        }

        /** Sends a touch on the window to the display, in the display's own size. */
        private fun forward(event: MotionEvent) {
            if (displayId < 0 || displayWidth == 0 || texture.width == 0 || texture.height == 0) return
            val scaleX = displayWidth.toFloat() / texture.width
            val scaleY = displayHeight.toFloat() / texture.height
            val count = event.pointerCount
            val properties = Array(count) { MotionEvent.PointerProperties().also { p -> event.getPointerProperties(it, p) } }
            val coords =
                Array(count) {
                    MotionEvent.PointerCoords().also { c ->
                        event.getPointerCoords(it, c)
                        c.x *= scaleX
                        c.y *= scaleY
                    }
                }
            val copy =
                MotionEvent.obtain(
                    event.downTime,
                    event.eventTime,
                    event.action,
                    count,
                    properties,
                    coords,
                    event.metaState,
                    event.buttonState,
                    event.xPrecision,
                    event.yPrecision,
                    event.deviceId,
                    event.edgeFlags,
                    event.source,
                    event.flags,
                )
            copy.displayId = displayId
            inputManager.injectInputEvent(copy, InputManager.INJECT_INPUT_EVENT_MODE_ASYNC)
            copy.recycle()
        }

        private fun screen() = windowManager.currentWindowMetrics.bounds

        private fun update() {
            runCatching { windowManager.updateViewLayout(root, params) }
        }

        private fun showBubble() {
            val size = dp(BUBBLE_DP)
            val view =
                ImageView(context).apply {
                    setImageDrawable(runCatching { context.packageManager.getApplicationIcon(pkg) }.getOrNull())
                    setPadding(dp(6), dp(6), dp(6), dp(6))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor("#E6161B22"))
                        setStroke(dp(1), Color.parseColor("#40FFFFFF"))
                    }
                    elevation = dp(8).toFloat()
                    setOnClickListener { restore() }
                }
            val bubbleParams =
                WindowManager.LayoutParams(
                        size,
                        size,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                        PixelFormat.TRANSLUCENT,
                    )
                    .apply {
                        gravity = Gravity.TOP or Gravity.START
                        x = params.x.coerceIn(dp(16), screen().width() - size - dp(16))
                        y = params.y.coerceIn(dp(36), screen().height() - size - dp(36))
                        title = "ZeroEngine window bubble"
                        setTrustedOverlay()
                    }
            try {
                windowManager.addView(view, bubbleParams)
                bubble = view
            } catch (e: RuntimeException) {
                Log.e(TAG, "Cannot show the bubble of $pkg", e)
                restore()
            }
        }

        private fun buildRoot(): View {
            val content = FrameLayout(context).apply {
                // 1. TextureView fills the entire window surface
                addView(texture, FrameLayout.LayoutParams(MATCH, MATCH))

                // 2. Mi Freeform Top Handle (centered capsule pill)
                addView(
                    buildTopHandle(),
                    FrameLayout.LayoutParams(dp(TOP_HANDLE_WIDTH_DP), dp(TOP_HANDLE_HEIGHT_DP), Gravity.TOP or Gravity.CENTER_HORIZONTAL),
                )

                // 3. Mi Freeform Bottom Handle (centered capsule pill for gestures)
                addView(
                    buildBottomHandle(),
                    FrameLayout.LayoutParams(dp(BOTTOM_HANDLE_WIDTH_DP), dp(BOTTOM_HANDLE_HEIGHT_DP), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL),
                )

                // 4. Subtle corner resize targets (bottom-left and bottom-right)
                addView(
                    buildCornerResize(isLeft = true),
                    FrameLayout.LayoutParams(dp(RESIZE_HANDLE_DP), dp(RESIZE_HANDLE_DP), Gravity.BOTTOM or Gravity.START),
                )
                addView(
                    buildCornerResize(isLeft = false),
                    FrameLayout.LayoutParams(dp(RESIZE_HANDLE_DP), dp(RESIZE_HANDLE_DP), Gravity.BOTTOM or Gravity.END),
                )
            }

            return FrameLayout(context).apply {
                background = GradientDrawable().apply {
                    setColor(Color.BLACK)
                    cornerRadius = dp(CORNER_RADIUS_DP).toFloat()
                    setStroke(dp(1), Color.parseColor("#33FFFFFF"))
                }
                clipToOutline = true
                elevation = dp(8).toFloat()
                addView(content, FrameLayout.LayoutParams(MATCH, MATCH))
            }
        }

        /** Sleek top handle bar with centered capsule pill. Drag to move, double tap to fullscreen, fling to corner to dock. */
        private fun buildTopHandle(): View {
            val pill = View(context).apply {
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#CCFFFFFF")) // 80% white
                    cornerRadius = dp(2).toFloat()
                }
            }
            return FrameLayout(context).apply {
                setPadding(0, dp(6), 0, dp(6))
                addView(pill, FrameLayout.LayoutParams(dp(38), dp(4), Gravity.CENTER))
                setOnTouchListener(topDragListener())
            }
        }

        /** Sleek bottom handle bar with centered capsule pill. Swipe up to close, swipe down to fullscreen. */
        private fun buildBottomHandle(): View {
            val pill = View(context).apply {
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#80FFFFFF")) // 50% white
                    cornerRadius = dp(2).toFloat()
                }
            }
            return FrameLayout(context).apply {
                setPadding(0, dp(4), 0, dp(6))
                addView(pill, FrameLayout.LayoutParams(dp(44), dp(4), Gravity.CENTER))
                setOnTouchListener(bottomSwipeListener())
            }
        }

        /** Corner resize touch area with minimal corner arc accent. */
        private fun buildCornerResize(isLeft: Boolean): View {
            return object : View(context) {
                private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.parseColor("#4DFFFFFF") // subtle 30% white
                    strokeWidth = dp(2).toFloat()
                    style = Paint.Style.STROKE
                    strokeCap = Paint.Cap.ROUND
                }
                override fun onDraw(canvas: Canvas) {
                    val w = width.toFloat()
                    val h = height.toFloat()
                    val pad = dp(8).toFloat()
                    val len = dp(14).toFloat()
                    if (isLeft) {
                        canvas.drawLine(pad, h - pad - len, pad, h - pad, paint)
                        canvas.drawLine(pad, h - pad, pad + len, h - pad, paint)
                    } else {
                        canvas.drawLine(w - pad - len, h - pad, w - pad, h - pad, paint)
                        canvas.drawLine(w - pad, h - pad - len, w - pad, h - pad, paint)
                    }
                }
            }.apply {
                setOnTouchListener(cornerResizeListener(isLeft))
            }
        }

        private fun topDragListener(): View.OnTouchListener {
            var downX = 0f
            var downY = 0f
            var startX = 0
            var startY = 0
            return View.OnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        startX = params.x
                        startY = params.y
                        val now = System.currentTimeMillis()
                        if (now - lastTopTapTime < 300L) {
                            lastTopTapTime = 0L
                            fullscreen()
                            return@OnTouchListener true
                        }
                        lastTopTapTime = now
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val s = screen()
                        val keep = dp(KEEP_DP)
                        params.x = (startX + (event.rawX - downX)).roundToInt()
                            .coerceIn(keep - params.width, s.width() - keep)
                        params.y = (startY + (event.rawY - downY)).roundToInt()
                            .coerceIn(0, max(0, s.height() - dp(32)))
                        update()
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        val s = screen()
                        // Dragged near top-left or top-right corner -> dock to bubble
                        val nearTop = params.y < dp(36)
                        val nearRight = params.x > s.width() - params.width - dp(32)
                        val nearLeft = params.x < dp(32)
                        if (nearTop && (nearRight || nearLeft)) {
                            minimize()
                        }
                        true
                    }
                    else -> false
                }
            }
        }

        private fun bottomSwipeListener(): View.OnTouchListener {
            var downY = 0f
            return View.OnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downY = event.rawY
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        val dy = event.rawY - downY
                        if (dy < -dp(30)) {
                            close(removeTasks = true)
                        } else if (dy > dp(30)) {
                            fullscreen()
                        }
                        true
                    }
                    else -> false
                }
            }
        }

        private var resizePreviewView: ResizePreviewView? = null

        private fun showResizePreview(x: Int, y: Int, w: Int, h: Int) {
            hideResizePreview()
            val view = ResizePreviewView(context)
            view.updateBounds(x.toFloat(), y.toFloat(), w.toFloat(), h.toFloat())
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                setTrustedOverlay()
            }
            try {
                windowManager.addView(view, lp)
                resizePreviewView = view
            } catch (e: Exception) {
                Log.w(TAG, "Cannot add resize preview overlay", e)
            }
        }

        private fun updateResizePreview(x: Int, y: Int, w: Int, h: Int) {
            resizePreviewView?.updateBounds(x.toFloat(), y.toFloat(), w.toFloat(), h.toFloat())
        }

        private fun hideResizePreview() {
            resizePreviewView?.let {
                runCatching { windowManager.removeView(it) }
            }
            resizePreviewView = null
        }

        private fun cornerResizeListener(isLeft: Boolean): View.OnTouchListener {
            var downX = 0f
            var downY = 0f
            var startWidth = 0
            var startHeight = 0
            var startX = 0
            var startY = 0
            var targetWidth = 0
            var targetHeight = 0
            var targetX = 0
            var isResizing = false

            return View.OnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        startWidth = params.width
                        startHeight = params.height
                        startX = params.x
                        startY = params.y
                        targetWidth = startWidth
                        targetHeight = startHeight
                        targetX = startX
                        isResizing = true

                        showResizePreview(startX, startY, startWidth, startHeight)
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (!isResizing) return@OnTouchListener false
                        val s = screen()
                        val deltaY = event.rawY - downY
                        val deltaX = if (isLeft) (downX - event.rawX) else (event.rawX - downX)
                        val aspectRatio = startWidth.toFloat() / startHeight.toFloat()

                        val effectiveDelta = if (kotlin.math.abs(deltaX / aspectRatio) > kotlin.math.abs(deltaY)) {
                            deltaX / aspectRatio
                        } else {
                            deltaY
                        }

                        val maxAvailableHeight = max(dp(MIN_HEIGHT_DP), s.height() - startY - dp(16))
                        val newHeight = (startHeight + effectiveDelta).roundToInt().coerceIn(
                            dp(MIN_HEIGHT_DP),
                            maxAvailableHeight,
                        )
                        val newWidth = (newHeight * aspectRatio).roundToInt().coerceIn(
                            dp(MIN_WIDTH_DP),
                            s.width() - dp(16),
                        )

                        val newX = if (isLeft) {
                            (startX + (startWidth - newWidth)).coerceIn(dp(8), s.width() - dp(MIN_WIDTH_DP))
                        } else {
                            startX
                        }

                        targetWidth = newWidth
                        targetHeight = newHeight
                        targetX = newX

                        // 1. Fluid GPU-drawn resize guide (0 WMS relayout overhead)
                        updateResizePreview(targetX, startY, targetWidth, targetHeight)

                        // 2. Hardware TextureView scaling for real-time feedback
                        val scale = newHeight.toFloat() / startHeight.toFloat()
                        texture.pivotX = if (isLeft) startWidth.toFloat() else 0f
                        texture.pivotY = 0f
                        texture.scaleX = scale
                        texture.scaleY = scale
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (isResizing) {
                            isResizing = false
                            hideResizePreview()

                            texture.scaleX = 1f
                            texture.scaleY = 1f
                            texture.pivotX = 0f
                            texture.pivotY = 0f

                            // Single atomic commit to WindowManager & VirtualDisplay
                            params.x = targetX
                            params.width = targetWidth
                            params.height = targetHeight
                            update()
                            applySize()
                        }
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        if (isResizing) {
                            isResizing = false
                            hideResizePreview()
                            texture.scaleX = 1f
                            texture.scaleY = 1f
                            texture.pivotX = 0f
                            texture.pivotY = 0f
                        }
                        true
                    }
                    else -> false
                }
            }
        }
    }

    private class ResizePreviewView(context: Context) : View(context) {
        private val rect = RectF()
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f * resources.displayMetrics.density
            color = Color.parseColor("#4DF0D4") // ZeroEngine neon cyan
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#1A4DF0D4") // 10% translucent cyan fill
        }
        private val cornerRadius = 16f * resources.displayMetrics.density

        fun updateBounds(x: Float, y: Float, w: Float, h: Float) {
            rect.set(x, y, x + w, y + h)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, fillPaint)
            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, strokePaint)
        }
    }

    companion object {
        private const val TAG = "ZeroEngineWindows"

        /** Secure setting that replaces the display flags, for trying other ones from adb. */
        private const val SETTING_FLAGS = "zeroengine_window_flags"
        private const val CHECK_MS = 400L
        private const val MAX_TASKS = 100
        private const val TOP_HANDLE_WIDTH_DP = 140
        private const val TOP_HANDLE_HEIGHT_DP = 28
        private const val BOTTOM_HANDLE_WIDTH_DP = 140
        private const val BOTTOM_HANDLE_HEIGHT_DP = 24
        private const val RESIZE_HANDLE_DP = 44
        private const val CORNER_RADIUS_DP = 16
        private const val KEEP_DP = 64
        private const val BUBBLE_DP = 48
        private const val MIN_WIDTH_DP = 180
        private const val MIN_HEIGHT_DP = 260
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    }
}
