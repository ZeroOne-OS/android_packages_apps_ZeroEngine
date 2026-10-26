/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.window.TaskFpsCallback
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.floating.FloatingTask
import com.fakhrads.zeroengine.floating.FloatingWindows
import com.fakhrads.zeroengine.games.GameModes
import com.fakhrads.zeroengine.games.GameRegistry
import com.fakhrads.zeroengine.games.Profile
import java.util.Date
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The overlay over a game: a handle on the screen edge that opens the game panel, and the
 * optional frame rate counter. Everything here runs on the main thread. [context] is a window
 * context for application overlays.
 */
class GameOverlay(
    private val context: Context,
    private val prefs: EnginePrefs,
    private val registry: GameRegistry,
    private val tools: GameTools,
    private val floating: FloatingWindows,
) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density

    private var game: String? = null
    private var taskId = -1

    private var handle: HandleView? = null
    private var handleParams: WindowManager.LayoutParams? = null
    private var panel: View? = null
    private var panelViews: PanelViews? = null
    private var fpsView: TextView? = null

    private var fps = 0f
    private var fpsTask = -1

    private val fpsCallback =
        object : TaskFpsCallback() {
            override fun onFpsReported(fps: Float) {
                main.post { onFps(fps) }
            }
        }

    private val tick =
        object : Runnable {
            override fun run() {
                panelViews?.let(::updateStats)
                main.postDelayed(this, TICK_MS)
            }
        }

    fun show(pkg: String, task: Int) {
        if (game == pkg && taskId == task && handle != null) return
        game = pkg
        taskId = task
        if (handle == null) addHandle()
        if (prefs.fpsCounter) addFpsCounter()
        updateFpsTracking()
    }

    fun hide() {
        closePanel()
        removeFpsCounter()
        handle?.let { remove(it) }
        handle = null
        game = null
        taskId = -1
        updateFpsTracking()
    }

    // Handle

    private fun addHandle() {
        val view = HandleView(context)
        val params =
            overlayParams(dp(HANDLE_TOUCH_WIDTH), dp(HANDLE_HEIGHT), touchable = true).apply {
                gravity = Gravity.TOP or if (prefs.handleRight) Gravity.RIGHT else Gravity.LEFT
                y = handleTop(prefs.handleY)
            }
        view.onRight = prefs.handleRight
        view.onTap = { togglePanel() }
        view.onDrag = { rawX, rawY, done -> dragHandle(rawX, rawY, done) }
        if (add(view, params)) {
            handle = view
            handleParams = params
        }
    }

    private fun handleTop(center: Float): Int {
        val height = screen().height()
        val top = (center * height).roundToInt() - dp(HANDLE_HEIGHT) / 2
        return top.coerceIn(0, (height - dp(HANDLE_HEIGHT)).coerceAtLeast(0))
    }

    private fun dragHandle(rawX: Float, rawY: Float, done: Boolean) {
        val view = handle ?: return
        val params = handleParams ?: return
        val screen = screen()
        val center = (rawY / screen.height()).coerceIn(0.05f, 0.95f)
        params.y = handleTop(center)
        if (done) {
            val right = rawX > screen.width() / 2
            params.gravity = Gravity.TOP or if (right) Gravity.RIGHT else Gravity.LEFT
            view.onRight = right
            prefs.handleRight = right
            prefs.handleY = center
        }
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    // Panel

    private fun togglePanel() {
        if (panel != null) closePanel() else openPanel()
    }

    private fun openPanel() {
        val pkg = game ?: return
        val views = PanelBuilder(pkg).build()
        val params = overlayParams(MATCH_PARENT, MATCH_PARENT, touchable = true)
        if (!add(views.root, params)) return
        panel = views.root
        panelViews = views
        updateStats(views)
        updateFpsTracking()
        main.post(tick)
    }

    private fun closePanel() {
        main.removeCallbacks(tick)
        panel?.let { remove(it) }
        panel = null
        panelViews = null
        updateFpsTracking()
    }

    private class PanelViews(
        val root: View,
        val clock: TextView,
        val fps: TextView,
        val board: TextView,
        val battery: TextView,
    )

    private fun updateStats(views: PanelViews) {
        views.clock.text = DateFormat.getTimeFormat(context).format(Date())
        views.fps.text = if (fps > 0f) fps.roundToInt().toString() else DASH
        views.board.text = tools.boardTemperature()?.let { "%.0f°".format(it) } ?: DASH
        views.battery.text =
            tools.battery()?.let { (level, temp) -> "$level% · ${"%.0f".format(temp)}°" } ?: DASH
    }

    /** Builds the panel for [pkg]; rebuilt every time it opens, so it always shows the state. */
    private inner class PanelBuilder(private val pkg: String) {

        private val pm = context.packageManager
        private lateinit var content: LinearLayout

        fun build(): PanelViews {
            val root =
                FrameLayout(context).apply {
                    setBackgroundColor(SCRIM)
                    setOnClickListener { closePanel() }
                }
            val card =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    background = rounded(CARD, 20f)
                    clipToOutline = true
                    setPadding(dp(16), dp(14), dp(16), dp(14))
                    // Taps on the card must not reach the scrim
                    isClickable = true
                }
            val scroll =
                ScrollView(context).apply {
                    isVerticalScrollBarEnabled = false
                    addView(
                        card,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.WRAP_CONTENT,
                        ),
                    )
                }
            root.addView(
                scroll,
                FrameLayout.LayoutParams(dp(PANEL_WIDTH), WRAP_CONTENT).apply {
                    gravity =
                        Gravity.CENTER_VERTICAL or
                            if (prefs.handleRight) Gravity.RIGHT else Gravity.LEFT
                    val margin = dp(12)
                    setMargins(margin, margin, margin, margin)
                },
            )
            content = card

            // Header: the game, and the time
            val header = row()
            header.addView(
                ImageView(context).apply { setImageDrawable(runCatching { pm.getApplicationIcon(pkg) }.getOrNull()) },
                LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(10) },
            )
            header.addView(
                text(label(pkg), 16f, TEXT, bold = true).apply { maxLines = 1 },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
            )
            val clock = text("", 13f, SUBTEXT)
            header.addView(clock)
            content.addView(header)

            // Live numbers
            val stats = row().apply { setPadding(0, dp(12), 0, 0) }
            val fps = stat(stats, R.string.overlay_fps)
            val board = stat(stats, R.string.overlay_board)
            val battery = stat(stats, R.string.overlay_battery)
            content.addView(stats)

            addProfiles()
            addTools()
            addFloatingApps()
            addOpenWindows()

            return PanelViews(root, clock, fps, board, battery)
        }

        private fun addProfiles() {
            section(R.string.profile_title)
            val current = registry.profile(pkg) ?: Profile.DEFAULT
            val row = row()
            Profile.entries.forEach { profile ->
                val name =
                    when (profile) {
                        Profile.PERFORMANCE -> R.string.profile_performance
                        Profile.BALANCED -> R.string.profile_balanced
                        Profile.BATTERY -> R.string.profile_battery
                    }
                val chip =
                    text(context.getString(name), 12f, if (profile == current) CARD else TEXT, bold = true).apply {
                        gravity = Gravity.CENTER
                        maxLines = 1
                        background = rounded(if (profile == current) ACCENT else TILE, 14f)
                        setPadding(dp(4), dp(8), dp(4), dp(8))
                        setOnClickListener {
                            registry.put(pkg, profile)
                            reopen()
                        }
                    }
                row.addView(chip, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
            }
            content.addView(row)
            if (current == Profile.BATTERY) {
                content.addView(
                    text(context.getString(R.string.overlay_battery_cap, GameModes.BATTERY_FPS), 11f, SUBTEXT)
                        .apply { setPadding(0, dp(4), 0, 0) }
                )
            }
        }

        private fun addTools() {
            section(R.string.overlay_tools)
            val first = row()
            tool(first, R.drawable.ic_overlay_screenshot, R.string.overlay_screenshot, false) {
                closePanel()
                handle?.visibility = View.INVISIBLE
                main.postDelayed({ tools.takeScreenshot() }, SCREENSHOT_DELAY_MS)
                main.postDelayed({ handle?.visibility = View.VISIBLE }, SCREENSHOT_DELAY_MS + 1500)
            }
            tool(first, R.drawable.ic_overlay_record, R.string.overlay_record, false) {
                closePanel()
                tools.toggleScreenRecord()
            }
            tool(first, R.drawable.ic_overlay_dnd, R.string.overlay_dnd, tools.dndOn) {
                tools.setDnd(!tools.dndOn)
                reopen()
            }
            content.addView(first)
            val second = row().apply { setPadding(0, dp(6), 0, 0) }
            tool(second, R.drawable.ic_overlay_fps, R.string.overlay_fps_counter, prefs.fpsCounter) {
                prefs.fpsCounter = !prefs.fpsCounter
                if (prefs.fpsCounter) addFpsCounter() else removeFpsCounter()
                updateFpsTracking()
                reopen()
            }
            tool(second, R.drawable.ic_overlay_brightness, R.string.overlay_brightness, tools.brightnessLocked) {
                tools.setBrightnessLocked(!tools.brightnessLocked)
                reopen()
            }
            tool(second, R.drawable.ic_overlay_touch, R.string.overlay_touch, prefs.touchGameMode(pkg)) {
                prefs.setTouchGameMode(pkg, !prefs.touchGameMode(pkg))
                reopen()
            }
            content.addView(second)
            val third = row().apply { setPadding(0, dp(6), 0, 0) }
            tool(third, R.drawable.ic_overlay_danmaku, R.string.overlay_danmaku, prefs.danmakuEnabled) {
                val newState = !prefs.danmakuEnabled
                com.fakhrads.zeroengine.danmaku.DanmakuManager.get()?.setDanmakuEnabled(newState)
                reopen()
            }
            tool(third, R.drawable.ic_overlay_lock, R.string.overlay_lock_status_bar, tools.statusBarLocked) {
                tools.setStatusBarLocked(!tools.statusBarLocked)
                reopen()
            }
            tool(third, R.drawable.ic_overlay_lock_nav, R.string.overlay_lock_navigation, tools.navigationLocked) {
                tools.setNavigationLocked(!tools.navigationLocked)
                reopen()
            }
            content.addView(third)
        }

        private fun addFloatingApps() {
            section(R.string.overlay_floating)
            val pinned = pinnedApps()
            val strip = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            pinned.forEach { app -> strip.addView(appIcon(app, showLabel = false)) }
            strip.addView(
                iconTile(R.drawable.ic_overlay_apps, context.getString(R.string.overlay_all_apps)) {
                    showAllApps()
                }
            )
            content.addView(
                HorizontalScrollView(context).apply {
                    layoutParams =
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        )
                    isHorizontalScrollBarEnabled = false
                    clipChildren = true
                    addView(strip)
                }
            )
            if (pinned.isEmpty()) {
                content.addView(text(context.getString(R.string.overlay_pin_hint), 11f, SUBTEXT))
            }
        }

        private fun addOpenWindows() {
            val windows = floating.tasks()
            if (windows.isEmpty()) return
            section(R.string.overlay_windows)
            windows.forEach { window -> content.addView(windowRow(window)) }
        }

        private fun windowRow(window: FloatingTask): View {
            val row = row().apply { setPadding(0, dp(4), 0, dp(4)) }
            row.addView(
                ImageView(context).apply { setImageDrawable(runCatching { pm.getApplicationIcon(window.pkg) }.getOrNull()) },
                LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(10) },
            )
            row.addView(
                text(label(window.pkg), 13f, if (window.minimized) SUBTEXT else TEXT).apply { maxLines = 1 },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
            )
            if (window.minimized) {
                row.addView(smallButton(R.drawable.ic_overlay_restore, R.string.overlay_restore) {
                    floating.restore(window.taskId)
                    closePanel()
                })
            } else {
                row.addView(smallButton(R.drawable.ic_overlay_minimize, R.string.overlay_minimize) {
                    floating.minimize(window.taskId)
                    reopen()
                })
            }
            row.addView(smallButton(R.drawable.ic_overlay_fullscreen, R.string.overlay_fullscreen) {
                closePanel()
                floating.fullscreen(window.taskId)
            })
            row.addView(smallButton(R.drawable.ic_overlay_close, R.string.overlay_close) {
                floating.close(window.taskId)
                reopen()
            })
            return row
        }

        /** Replaces the panel's sections below the header with every launchable app. */
        private fun showAllApps() {
            while (content.childCount > 2) content.removeViewAt(2)
            section(R.string.overlay_all_apps)
            content.addView(text(context.getString(R.string.overlay_all_apps_hint), 11f, SUBTEXT))
            val pinned = pinnedApps().toSet()
            var line: LinearLayout? = null
            floating.launchableApps().forEachIndexed { index, app ->
                if (index % APPS_PER_ROW == 0) {
                    line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                    content.addView(line)
                }
                line?.addView(appIcon(app, showLabel = true, pinned = app in pinned))
            }
        }

        private fun appIcon(app: String, showLabel: Boolean, pinned: Boolean = false): View {
            val tile =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(dp(4), dp(6), dp(4), dp(6))
                    if (pinned) background = rounded(TILE, 12f)
                    setOnClickListener {
                        closePanel()
                        floating.open(app)
                    }
                    setOnLongClickListener {
                        togglePin(app)
                        showAllApps()
                        true
                    }
                }
            tile.addView(
                ImageView(context).apply { setImageDrawable(runCatching { pm.getApplicationIcon(app) }.getOrNull()) },
                LinearLayout.LayoutParams(dp(40), dp(40)),
            )
            if (showLabel) {
                tile.addView(
                    text(label(app), 10f, SUBTEXT).apply {
                        maxLines = 1
                        gravity = Gravity.CENTER
                    },
                    LinearLayout.LayoutParams(dp(APP_TILE_WIDTH - 8), WRAP_CONTENT),
                )
            }
            tile.layoutParams = LinearLayout.LayoutParams(dp(APP_TILE_WIDTH), WRAP_CONTENT)
            return tile
        }

        private fun iconTile(icon: Int, name: String, onClick: () -> Unit): View {
            val tile =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp(4), dp(6), dp(4), dp(6))
                    contentDescription = name
                    setOnClickListener { onClick() }
                }
            tile.addView(
                ImageView(context).apply {
                    setImageResource(icon)
                    setColorFilter(TEXT)
                    background = rounded(TILE, 20f)
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                },
                LinearLayout.LayoutParams(dp(40), dp(40)),
            )
            tile.layoutParams = LinearLayout.LayoutParams(dp(APP_TILE_WIDTH), WRAP_CONTENT)
            return tile
        }

        private fun tool(parent: LinearLayout, icon: Int, name: Int, active: Boolean, onClick: () -> Unit) {
            val tile =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    background = rounded(if (active) ACCENT else TILE, 14f)
                    setPadding(dp(4), dp(10), dp(4), dp(8))
                    setOnClickListener { onClick() }
                }
            tile.addView(
                ImageView(context).apply {
                    setImageResource(icon)
                    setColorFilter(if (active) CARD else TEXT)
                },
                LinearLayout.LayoutParams(dp(22), dp(22)),
            )
            tile.addView(
                text(context.getString(name), 11f, if (active) CARD else TEXT).apply {
                    gravity = Gravity.CENTER
                    maxLines = 1
                    setPadding(0, dp(4), 0, 0)
                }
            )
            parent.addView(tile, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
        }

        private fun smallButton(icon: Int, name: Int, onClick: () -> Unit) =
            ImageView(context).apply {
                setImageResource(icon)
                setColorFilter(TEXT)
                contentDescription = context.getString(name)
                background = rounded(TILE, 14f)
                setPadding(dp(6), dp(6), dp(6), dp(6))
                setOnClickListener { onClick() }
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginStart = dp(6) }
            }

        private fun stat(parent: LinearLayout, name: Int): TextView {
            val cell =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    background = rounded(TILE, 14f)
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                }
            val value = text(DASH, 18f, ACCENT, bold = true).apply { maxLines = 1 }
            cell.addView(value)
            cell.addView(text(context.getString(name), 11f, SUBTEXT).apply { maxLines = 1 })
            parent.addView(cell, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
            return value
        }

        private fun section(title: Int) {
            content.addView(
                text(context.getString(title), 12f, SUBTEXT, bold = true).apply {
                    setPadding(0, dp(14), 0, dp(6))
                }
            )
        }

        private fun row() =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

        private fun label(app: String) =
            runCatching { pm.getApplicationLabel(pm.getApplicationInfo(app, 0)).toString() }.getOrDefault(app)
    }

    private fun reopen() {
        closePanel()
        openPanel()
    }

    private fun pinnedApps(): List<String> {
        val pm = context.packageManager
        val pinned =
            prefs.floatingApps
                ?: DEFAULT_FLOATING_APPS.filter { pm.getLaunchIntentForPackage(it) != null }.also {
                    prefs.floatingApps = it
                }
        return pinned.filter { pm.getLaunchIntentForPackage(it) != null }
    }

    private fun togglePin(app: String) {
        val pinned = pinnedApps().toMutableList()
        if (!pinned.remove(app)) pinned.add(app)
        prefs.floatingApps = pinned
    }

    // Frame rate

    private fun addFpsCounter() {
        if (fpsView != null) return
        val view =
            TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(ACCENT)
                typeface = Typeface.DEFAULT_BOLD
                setShadowLayer(4f, 0f, 0f, Color.BLACK)
                text = DASH
            }
        val params =
            overlayParams(WRAP_CONTENT, WRAP_CONTENT, touchable = false).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(6)
            }
        if (add(view, params)) fpsView = view
    }

    private fun removeFpsCounter() {
        fpsView?.let { remove(it) }
        fpsView = null
    }

    private fun onFps(value: Float) {
        fps = value
        fpsView?.text = value.roundToInt().toString()
    }

    /** Frame rate reports run only while something shows them. */
    private fun updateFpsTracking() {
        val wanted = if (game != null && (panel != null || fpsView != null)) taskId else -1
        if (wanted == fpsTask) return
        if (fpsTask != -1) runCatching { windowManager.unregisterTaskFpsCallback(fpsCallback) }
        fpsTask = -1
        fps = 0f
        if (wanted != -1) {
            try {
                windowManager.registerTaskFpsCallback(wanted, Runnable::run, fpsCallback)
                fpsTask = wanted
            } catch (e: RuntimeException) {
                Log.e(TAG, "Cannot follow the frame rate of task $wanted", e)
            }
        }
    }

    // Windows

    private fun overlayParams(width: Int, height: Int, touchable: Boolean) =
        WindowManager.LayoutParams(
                width,
                height,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT,
            )
            .apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                title = "ZeroEngine"
                // A system overlay: touches that pass through it are not treated as obscured
                setTrustedOverlay()
            }

    private fun add(view: View, params: WindowManager.LayoutParams): Boolean =
        try {
            windowManager.addView(view, params)
            true
        } catch (e: RuntimeException) {
            Log.e(TAG, "Cannot show the overlay", e)
            false
        }

    private fun remove(view: View) {
        runCatching { windowManager.removeViewImmediate(view) }
    }

    private fun screen(): Rect = windowManager.currentWindowMetrics.bounds

    private fun dp(value: Int) = (value * density).roundToInt()

    private fun text(value: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(context).apply {
            text = value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun rounded(color: Int, radiusDp: Float) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radiusDp * density
        }

    /** The pill on the screen edge: tap to open the panel, drag to move it. */
    @SuppressLint("ViewConstructor")
    private class HandleView(context: Context) : View(context) {

        var onRight = false
            set(value) {
                field = value
                invalidate()
            }
        var onTap: () -> Unit = {}
        var onDrag: (Float, Float, Boolean) -> Unit = { _, _, _ -> }

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = HANDLE }
        private val pill = RectF()
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var dragging = false

        override fun onLayout(changed: Boolean, left: Int, top: Int, r: Int, bottom: Int) {
            super.onLayout(changed, left, top, r, bottom)
            // Keep the system back gesture from taking the handle's touches
            systemGestureExclusionRects = listOf(Rect(0, 0, width, height))
        }

        override fun onDraw(canvas: Canvas) {
            val pillWidth = 5 * resources.displayMetrics.density
            val inset = 4 * resources.displayMetrics.density
            val x = if (onRight) width - inset - pillWidth else inset
            pill.set(x, height * 0.15f, x + pillWidth, height * 0.85f)
            canvas.drawRoundRect(pill, pillWidth, pillWidth, paint)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && (abs(event.rawY - downY) > slop || abs(event.rawX - downX) > slop * 3)) {
                        dragging = true
                    }
                    if (dragging) onDrag(event.rawX, event.rawY, false)
                }
                MotionEvent.ACTION_UP -> if (dragging) onDrag(event.rawX, event.rawY, true) else onTap()
                MotionEvent.ACTION_CANCEL -> if (dragging) onDrag(event.rawX, event.rawY, true)
            }
            return true
        }
    }

    companion object {
        private const val TAG = "ZeroEngineOverlay"
        private const val DASH = "–"
        private const val TICK_MS = 1000L
        private const val SCREENSHOT_DELAY_MS = 300L

        private const val HANDLE_TOUCH_WIDTH = 22
        private const val HANDLE_HEIGHT = 88
        private const val PANEL_WIDTH = 320
        private const val APP_TILE_WIDTH = 58
        private const val APPS_PER_ROW = 5

        private val SCRIM = Color.parseColor("#66000000")
        private val CARD = Color.parseColor("#F20D1117")
        private val TILE = Color.parseColor("#FF1C2530")
        private val TEXT = Color.parseColor("#FFE6EDF3")
        private val SUBTEXT = Color.parseColor("#FF8B98A5")
        private val ACCENT = Color.parseColor("#FF00E09A")
        private val HANDLE = Color.parseColor("#B3FFFFFF")

        private val DEFAULT_FLOATING_APPS =
            listOf(
                "com.whatsapp",
                "com.instagram.android",
                "org.telegram.messenger",
                "com.google.android.youtube",
                "com.android.chrome",
                "com.discord",
                "com.spotify.music",
            )
    }
}
