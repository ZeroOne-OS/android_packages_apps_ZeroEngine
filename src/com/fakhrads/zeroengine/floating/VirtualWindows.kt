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
import android.util.TypedValue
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
import android.widget.LinearLayout
import android.widget.TextView
import com.fakhrads.zeroengine.R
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
 * Resizing the window resizes the virtual display, so the app lays itself out for the new size.
 * Touches on the window are sent on to the display. ZeroEngine runs as the system uid, which is
 * what allows the trusted display, the input injection and the launch onto the display.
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
        private val dpi = context.resources.displayMetrics.densityDpi
        private val barHeight = dp(BAR_DP)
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
        private val resize = Runnable { applySize() }

        init {
            val s = screen()
            val portrait = min(s.width(), s.height()).toFloat() / max(s.width(), s.height())
            contentHeight = (s.height() * HEIGHT_SHARE).roundToInt() - barHeight
            contentWidth = max((contentHeight * portrait).roundToInt(), dp(MIN_WIDTH_DP))
            val stagger = windows.size * dp(28)
            params =
                WindowManager.LayoutParams(
                        contentWidth,
                        barHeight + contentHeight,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                        PixelFormat.TRANSLUCENT,
                    )
                    .apply {
                        gravity = Gravity.TOP or Gravity.LEFT
                        x = max(0, s.width() - contentWidth - dp(16) - stagger)
                        y = min(dp(48) + stagger, max(0, s.height() - barHeight - contentHeight))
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

        /** Where the app is on the screen, the title bar not counted. */
        fun bounds() = Rect(params.x, params.y + barHeight, params.x + params.width, params.y + params.height)

        fun tasks(): List<ActivityManager.RunningTaskInfo> =
            try {
                activityManager.getRunningTasks(MAX_TASKS).filter { it.displayId == displayId }
            } catch (e: RuntimeException) {
                emptyList()
            }

        fun minimize() {
            if (minimized || closed) return
            minimized = true
            params.alpha = 0f
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            update()
            showBubble()
        }

        fun restore() {
            if (!minimized || closed) return
            minimized = false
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
            main.removeCallbacks(resize)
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

        override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
            // The display follows once the size settles: the app lays itself out every time
            main.removeCallbacks(resize)
            main.postDelayed(resize, RESIZE_MS)
        }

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

        private fun applySize() {
            val width = texture.width
            val height = texture.height
            val display = virtualDisplay ?: return
            if (closed || width <= 0 || height <= 0) return
            if (width == displayWidth && height == displayHeight) return
            displayWidth = width
            displayHeight = height
            display.resize(width, height, dpi)
            Log.d(TAG, "display $displayId is now ${width}x$height")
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
                        setColor(BAR)
                    }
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
                        gravity = Gravity.TOP or Gravity.LEFT
                        x = params.x
                        y = params.y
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
            val grip = buildGrip()
            val content =
                FrameLayout(context).apply {
                    addView(texture, FrameLayout.LayoutParams(MATCH, MATCH))
                    addView(grip, FrameLayout.LayoutParams(dp(GRIP_DP), dp(GRIP_DP), Gravity.BOTTOM or Gravity.END))
                }
            return LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background =
                    GradientDrawable().apply {
                        setColor(Color.BLACK)
                        cornerRadius = dp(10).toFloat()
                    }
                clipToOutline = true
                addView(buildBar(), LinearLayout.LayoutParams(MATCH, barHeight))
                addView(content, LinearLayout.LayoutParams(MATCH, 0, 1f))
            }
        }

        private fun buildBar(): View {
            val pm = context.packageManager
            val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
            val icon = runCatching { pm.getApplicationIcon(pkg) }.getOrNull()
            return LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(BAR)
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
                addView(button(R.drawable.ic_overlay_minimize, R.string.overlay_minimize) { minimize() })
                addView(button(R.drawable.ic_overlay_fullscreen, R.string.overlay_fullscreen) { fullscreen() })
                addView(button(R.drawable.ic_overlay_close, R.string.overlay_close) { close(removeTasks = true) })
                setOnTouchListener(dragListener())
            }
        }

        private fun button(icon: Int, description: Int, onClick: () -> Unit) =
            ImageView(context).apply {
                setImageResource(icon)
                setColorFilter(TEXT)
                contentDescription = context.getString(description)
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
            var startX = 0
            var startY = 0
            return View.OnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        startX = params.x
                        startY = params.y
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val s = screen()
                        val keep = dp(KEEP_DP)
                        params.x = (startX + (event.rawX - downX)).roundToInt().coerceIn(keep - params.width, s.width() - keep)
                        params.y = (startY + (event.rawY - downY)).roundToInt().coerceIn(0, max(0, s.height() - barHeight))
                        update()
                        true
                    }
                    else -> false
                }
            }
        }

        private fun resizeListener(): View.OnTouchListener {
            var downX = 0f
            var downY = 0f
            var startWidth = 0
            var startHeight = 0
            return View.OnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        startWidth = params.width
                        startHeight = params.height
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val s = screen()
                        params.width =
                            (startWidth + (event.rawX - downX)).roundToInt()
                                .coerceIn(dp(MIN_WIDTH_DP), max(dp(MIN_WIDTH_DP), s.width() - params.x))
                        params.height =
                            (startHeight + (event.rawY - downY)).roundToInt()
                                .coerceIn(barHeight + dp(MIN_HEIGHT_DP), max(barHeight + dp(MIN_HEIGHT_DP), s.height() - params.y))
                        update()
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        main.removeCallbacks(resize)
                        main.postDelayed(resize, 30)
                        true
                    }
                    else -> false
                }
            }
        }
    }

    companion object {
        private const val TAG = "ZeroEngineWindows"

        /** Secure setting that replaces the display flags, for trying other ones from adb. */
        private const val SETTING_FLAGS = "zeroengine_window_flags"
        private const val CHECK_MS = 400L
        private const val RESIZE_MS = 150L
        private const val MAX_TASKS = 100
        private const val BAR_DP = 32
        private const val GRIP_DP = 30
        private const val KEEP_DP = 96
        private const val BUBBLE_DP = 48
        private const val MIN_WIDTH_DP = 200
        private const val MIN_HEIGHT_DP = 240
        private const val HEIGHT_SHARE = 0.72f
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private val BAR = Color.parseColor("#F20D1117")
        private val TEXT = Color.parseColor("#FFE6EDF3")
        private val GRIP = Color.parseColor("#B3E6EDF3")
    }
}
