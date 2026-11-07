/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.overlay

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.text.format.DateFormat
import android.util.Log
import android.util.TypedValue
import android.view.Display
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
import android.widget.Toast
import android.window.TaskFpsCallback
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.danmaku.DanmakuListenerService
import android.content.Intent
import com.fakhrads.zeroengine.audio.AudioTuning
import com.fakhrads.zeroengine.capture.CaptureActivity
import com.fakhrads.zeroengine.capture.CaptureService
import com.fakhrads.zeroengine.capture.RecorderEngine
import com.fakhrads.zeroengine.capture.ReplayEngine
import com.fakhrads.zeroengine.danmaku.QuickReplyActivity
import com.fakhrads.zeroengine.danmaku.ReplyStore
import com.fakhrads.zeroengine.engine.GameTuning
import com.fakhrads.zeroengine.metrics.GameMetrics
import com.fakhrads.zeroengine.session.SessionRecorder
import com.fakhrads.zeroengine.session.SessionReportActivity
import com.fakhrads.zeroengine.touch.TouchRate
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.floating.FloatingTask
import com.fakhrads.zeroengine.floating.FloatingWindows
import com.fakhrads.zeroengine.games.GameModes
import com.fakhrads.zeroengine.games.GameRegistry
import com.fakhrads.zeroengine.games.Profile
import com.fakhrads.zeroengine.monitor.SystemMonitor
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The overlay over a game: a beacon handle on the screen edge that opens the game panel, the
 * optional frame rate counter and the optional system monitor. Everything here runs on the main
 * thread, except the monitor's reads. [context] is a window context for application overlays.
 *
 * The panel wears the same clothes as the app: Material 3 shapes, tonal surfaces instead of
 * outlines, sentence case labels, and the dark roles of the system's dynamic colour, so it follows
 * the wallpaper the way the rest of the ROM does. Telemetry keeps a thermal ramp of its own, and the
 * beacon's meter reports frame health at a glance, so a healthy session still wears the theme accent
 * and only a struggling one leaves the palette.
 */
class GameOverlay(
    private val context: Context,
    private val prefs: EnginePrefs,
    private val registry: GameRegistry,
    private val tools: GameTools,
    private val floating: FloatingWindows,
    private val session: SessionRecorder,
    private val tuning: GameTuning,
) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density

    /** Resolved when a game starts, so a new wallpaper is picked up by the next session. */
    private var palette = OverlayPalette.of(context)

    private var game: String? = null
    private var taskId = -1

    private var handle: Beacon? = null
    private var handleParams: WindowManager.LayoutParams? = null
    private var panel: View? = null
    private var panelViews: PanelViews? = null
    private var fpsView: View? = null
    private var fpsValue: TextView? = null
    private var monitorView: View? = null
    private var monitorRows: List<MonitorRow> = emptyList()

    // The compact HUD: one window holding the resting readout, the expanded card and the music strip
    private var hud: LinearLayout? = null
    private var hudParams: WindowManager.LayoutParams? = null
    private var hudViews: HudViews? = null
    private var musicViews: MusicViews? = null
    private var expanded = false

    private val mediaSessions by lazy {
        runCatching { context.getSystemService(MediaSessionManager::class.java) }.getOrNull()
    }
    private var mediaController: MediaController? = null
    private var mediaListening = false

    private var fps = 0f
    private var fpsTask = -1

    // The last minute of frames, so the panel can show the shape of the session, not only a number
    private val fpsHistory = FloatArray(HISTORY_SIZE)
    private var fpsCount = 0
    private var fpsNext = 0

    /** The panel's frame rate target: the refresh rate the display currently runs at. */
    private val targetHz: Float by lazy {
        runCatching {
                context
                    .getSystemService(DisplayManager::class.java)
                    ?.getDisplays()
                    ?.firstOrNull { it.displayId == Display.DEFAULT_DISPLAY }
                    ?.refreshRate
            }
            .getOrNull()
            ?.takeIf { it > 1f } ?: DEFAULT_REFRESH_HZ
    }

    // The monitor reads sysfs and /proc off the main thread; only one read is in flight
    private val monitor by lazy { SystemMonitor(context) }
    private val audio by lazy { AudioTuning(context) }
    private val worker by lazy { Handler(HandlerThread("ZeroEngineMonitor").apply { start() }.looper) }
    private var snapshot: SystemMonitor.Snapshot? = null
    private var sampling = false
    private var reading = false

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
                updateHudStats()
                updateMusic()
                main.postDelayed(this, TICK_MS)
            }
        }

    private val sample =
        object : Runnable {
            override fun run() {
                if (!reading) {
                    reading = true
                    worker.post {
                        val s = runCatching { monitor.sample() }.getOrNull()
                        main.post {
                            reading = false
                            if (!sampling) return@post
                            snapshot = s
                            renderMonitor()
                            panelViews?.let(::updateStats)
                            updateHudStats()
                        }
                    }
                }
                main.postDelayed(this, TICK_MS)
            }
        }

    fun show(pkg: String, task: Int) {
        if (game == pkg && taskId == task && (handle != null || hud != null)) return
        if (game != pkg) {
            clearHistory()
            syncPalette()
        }
        game = pkg
        taskId = task
        applyHudStyle()
        updateCounters()
        if (prefs.musicPlayer) startMedia()
    }

    /**
     * Opens the panel from outside the overlay, for the Quick Settings tile. Needed because
     * [EnginePrefs.HUD_OFF] rests nothing over the game, so there is no beacon to tap; without this
     * the style would be a one way door.
     *
     * Returns false when there is no game in front, because the panel is a panel *for a game*: it
     * has no meaning on the home screen.
     */
    fun openPanelFromTile(): Boolean {
        if (game == null) return false
        if (panel == null) openPanel()
        return true
    }

    fun hide() {
        closePanel()
        removeHud()
        stopMedia()
        removeFpsCounter()
        removeMonitor()
        handle?.let { remove(it) }
        handle = null
        game = null
        taskId = -1
        clearHistory()
        updateFpsTracking()
        updateSampling()
    }

    /** Picks up a new wallpaper theme, rebuilding only the windows that are already showing. */
    private fun syncPalette() {
        val fresh = OverlayPalette.of(context)
        if (fresh.primary == palette.primary && fresh.surface == palette.surface) return
        palette = fresh
        handle?.palette = fresh
        if (hud != null) refreshHud()
        if (panel != null) reopen()
        if (fpsView != null) {
            removeFpsCounter()
            addFpsCounter()
        }
        if (monitorView != null) {
            removeMonitor()
            addMonitor()
        }
    }

    // Handle

    private fun addHandle() {
        val view =
            Beacon(context).apply {
                palette = this@GameOverlay.palette
                onRight = prefs.handleRight
                onTap = { toggleHud() }
                onDoubleTap = {
                    handle?.visibility = View.INVISIBLE
                    main.postDelayed({ tools.takeScreenshot() }, SCREENSHOT_DELAY_MS)
                    main.postDelayed({ handle?.visibility = View.VISIBLE }, SCREENSHOT_DELAY_MS + 1500)
                }
                onLongPress = {
                    if (panel == null) {
                        expanded = true
                        openPanel()
                    } else {
                        closePanel()
                    }
                }
                onDrag = { rawX, rawY, done -> dragHandle(rawX, rawY, done) }
            }
        val params =
            overlayParams(dp(HANDLE_TOUCH_WIDTH), dp(HANDLE_HEIGHT), touchable = true).apply {
                gravity = Gravity.TOP or if (prefs.handleRight) Gravity.RIGHT else Gravity.LEFT
                y = handleTop(prefs.handleY)
            }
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
            // The monitor sits on the other side from the handle
            if (monitorView != null) {
                removeMonitor()
                addMonitor()
            }
        }
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun nextAudioPreset(current: String): String {
        val presets = EnginePrefs.AUDIO_PRESETS
        val index = presets.indexOf(current)
        return presets[(index + 1) % presets.size]
    }

    private fun toast(res: Int) {
        runCatching { Toast.makeText(context, res, Toast.LENGTH_SHORT).show() }
    }

    private fun openReplies() {
        runCatching {
            context.startActivity(
                Intent(context, QuickReplyActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    // Compact HUD

    /**
     * [EnginePrefs.HUD_BEACON] keeps only the edge beacon at rest and [EnginePrefs.HUD_STRIP] rests as
     * a one line readout. [EnginePrefs.HUD_OFF] rests nothing at all: no beacon, no readout, nothing
     * over the game. The card is never a resting style either; tapping the beacon or the strip raises
     * it for as long as you want it, and the card's own button opens the full panel.
     *
     * Which leaves Off with no way in from the screen. That is deliberate but it has to stay
     * reversible, so the Quick Settings tile is the door: see [openPanel] and HudTileService.
     */
    private fun applyHudStyle() {
        expanded = false
        if (prefs.hudStyle == EnginePrefs.HUD_BEACON) {
            if (handle == null) addHandle()
        } else {
            handle?.let { remove(it) }
            handle = null
            handleParams = null
        }
        refreshHud()
    }

    private fun toggleHud() {
        expanded = !expanded
        refreshHud()
    }

    private fun hudTop(): Int {
        val top = handleTop(prefs.handleY) - dp(28)
        return top.coerceIn(dp(4), (screen().height() - dp(72)).coerceAtLeast(dp(4)))
    }

    /**
     * One window holds the readout and the music strip, so the two stack on their own and a style the
     * user picked stays where the beacon was instead of jumping to a corner.
     */
    private fun refreshHud() {
        removeHud()
        if (game == null) {
            updateFpsTracking()
            updateSampling()
            return
        }
        val wantsCard = expanded
        val wantsStrip = !wantsCard && prefs.hudStyle == EnginePrefs.HUD_STRIP
        // The music player lives inside the panel, not on the HUD: an always-on card over the game
        // is exactly the thing this HUD was designed to avoid. It is only built into the HUD when
        // the user explicitly pins it there.
        // Off means off: not even a pinned music card is allowed to rest there.
        val wantsMusic =
            prefs.hudStyle != EnginePrefs.HUD_OFF && prefs.musicPlayer && prefs.musicOnHud && musicActive()
        if (!wantsCard && !wantsStrip && !wantsMusic) {
            updateFpsTracking()
            updateSampling()
            return
        }

        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val views =
            when {
                wantsCard -> buildHudCard(column)
                wantsStrip -> buildHudStrip(column)
                else -> null
            }
        if (wantsMusic) buildMusicCard(column)

        val params =
            overlayParams(WRAP_CONTENT, WRAP_CONTENT, touchable = true).apply {
                gravity = Gravity.TOP or if (prefs.handleRight) Gravity.RIGHT else Gravity.LEFT
                x = dp(8)
                y = hudTop()
            }
        if (!add(column, params)) return
        hud = column
        hudParams = params
        hudViews = views
        updateHudStats()
        updateMusic()
        updateFpsTracking()
        updateSampling()
    }

    private fun removeHud() {
        hud?.let { remove(it) }
        hud = null
        hudParams = null
        hudViews = null
        musicViews = null
    }

    private fun hudRow() =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

    private fun hudDivider() =
        View(context).apply {
            background = GradientDrawable().apply { setColor(palette.shaded(palette.onSurface, 0x1F)) }
        }

    private fun hudButton(iconRes: Int, onClick: () -> Unit) =
        ImageView(context).apply {
            setImageResource(iconRes)
            setColorFilter(palette.onSurfaceVariant)
            background = surface(palette.surfaceContainerHigh, HUD_TILE_RADIUS_DP)
            setPadding(dp(5), dp(5), dp(5), dp(5))
            setOnClickListener { onClick() }
        }

    /** A tile: the value on top, its caption underneath; the game shows through the tonal fill. */
    private fun hudTile(parent: LinearLayout, caption: String, first: Boolean): Pair<TextView, TextView> {
        val tile =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = surface(palette.surfaceContainerHigh, HUD_TILE_RADIUS_DP)
                setPadding(dp(8), dp(7), dp(8), dp(8))
            }
        val value = text(DASH, 13f, palette.onSurface, bold = true, tabular = true)
        val sub = text(caption, 9f, palette.onSurfaceVariant)
        tile.addView(value)
        tile.addView(
            sub,
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(1) },
        )
        parent.addView(
            tile,
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { if (!first) marginStart = dp(6) },
        )
        return value to sub
    }

    private fun buildHudCard(column: LinearLayout): HudViews {
        val card =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = surface(palette.surface, HUD_CARD_RADIUS_DP)
                setPadding(dp(12), dp(10), dp(12), dp(11))
            }

        val header = hudRow()
        header.addView(
            ImageView(context).apply {
                setImageDrawable(
                    game?.let { pkg ->
                        runCatching { context.packageManager.getApplicationIcon(pkg) }.getOrNull()
                    }
                )
                background = surface(palette.surfaceContainerHigh, 8f)
                setPadding(dp(3), dp(3), dp(3), dp(3))
            },
            LinearLayout.LayoutParams(dp(HUD_ICON_DP), dp(HUD_ICON_DP)).apply { marginEnd = dp(7) },
        )
        header.addView(
            text(game?.let(::appLabel) ?: "", 11f, palette.onSurface, bold = true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
        )
        val clock = text("", 9.5f, palette.onSurfaceVariant, tabular = true)
        header.addView(
            clock,
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6) },
        )
        header.addView(
            hudButton(R.drawable.ic_overlay_minimize) {
                expanded = false
                refreshHud()
            },
            LinearLayout.LayoutParams(dp(HUD_BUTTON_DP), dp(HUD_BUTTON_DP))
                .apply { marginStart = dp(6) },
        )
        header.addView(
            hudButton(R.drawable.ic_overlay_apps) { togglePanel() },
            LinearLayout.LayoutParams(dp(HUD_BUTTON_DP), dp(HUD_BUTTON_DP)).apply { marginStart = dp(4) },
        )
        makeDraggable(header)
        card.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val fpsRow = hudRow()
        val fpsValue = text(DASH, 34f, palette.primary, bold = true, tabular = true)
        fpsRow.addView(fpsValue, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        fpsRow.addView(
            text(context.getString(R.string.overlay_fps), 9.5f, palette.onSurfaceVariant)
                .apply { setPadding(dp(5), 0, 0, 0) },
        )
        fpsRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        val minValue = text("", 9.5f, palette.onSurfaceVariant, tabular = true)
        fpsRow.addView(minValue)
        card.addView(
            fpsRow,
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) },
        )

        val spark = Sparkline(context, palette)
        card.addView(
            spark,
            LinearLayout.LayoutParams(MATCH_PARENT, dp(36)).apply { topMargin = dp(6) },
        )

        val loadRow = hudRow()
        val (cpuValue, cpuSub) = hudTile(loadRow, context.getString(R.string.overlay_cpu), true)
        val (gpuValue, gpuSub) = hudTile(loadRow, context.getString(R.string.overlay_gpu), false)
        card.addView(
            loadRow,
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) },
        )

        val temperatureRow = hudRow()
        val (cpuTempValue, _) = hudTile(temperatureRow, context.getString(R.string.overlay_cpu_temp), true)
        val (boardValue, _) = hudTile(temperatureRow, context.getString(R.string.overlay_board), false)
        card.addView(
            temperatureRow,
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) },
        )

        val liveRow = hudRow()
        val (pingValue, _) = hudTile(liveRow, context.getString(R.string.overlay_ping), true)
        val (gameValue, _) = hudTile(liveRow, context.getString(R.string.overlay_game_cpu), false)
        val (lowValue, _) = hudTile(liveRow, context.getString(R.string.overlay_low1), false)
        card.addView(
            liveRow,
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) },
        )

        val profileBar =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(8), 0, 0)
            }
        val current = game?.let { registry.profile(it) } ?: Profile.DEFAULT
        Profile.entries.forEach { profile ->
            val selected = profile == current
            val chip =
                text(
                        context.getString(
                            when (profile) {
                                Profile.PERFORMANCE -> R.string.overlay_profile_performance
                                Profile.BALANCED -> R.string.overlay_profile_balanced
                                Profile.BATTERY -> R.string.overlay_profile_battery
                            }
                        ),
                        9.5f,
                        if (selected) palette.onSecondaryContainer else palette.onSurfaceVariant,
                        bold = selected,
                    )
                    .apply {
                        gravity = Gravity.CENTER
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        background =
                            surface(
                                if (selected) palette.secondaryContainer
                                else palette.surfaceContainerHigh,
                                PILL_RADIUS_DP,
                            )
                        setPadding(dp(3), dp(7), dp(3), dp(7))
                        setOnClickListener {
                            game?.let { registry.put(it, profile) }
                            refreshHud()
                        }
                    }
            profileBar.addView(
                chip,
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    if (profile != Profile.entries.last()) marginEnd = dp(5)
                },
            )
        }
        card.addView(profileBar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        column.addView(card, LinearLayout.LayoutParams(dp(HUD_CARD_WIDTH_DP), WRAP_CONTENT))
        return HudViews(
            fps = fpsValue,
            min = minValue,
            spark = spark,
            clock = clock,
            cpu = cpuValue,
            cpuSub = cpuSub,
            gpu = gpuValue,
            gpuSub = gpuSub,
            cpuTemp = cpuTempValue,
            board = boardValue,
            ping = pingValue,
            game = gameValue,
            low1 = lowValue,
        )
    }

    private fun buildHudStrip(column: LinearLayout): HudViews {
        val strip =
            hudRow().apply {
                background = surface(palette.surface, PILL_RADIUS_DP)
                setPadding(dp(12), dp(8), dp(12), dp(8))
            }
        makeDraggable(strip) {
            expanded = true
            refreshHud()
        }

        val fpsValue = text(DASH, 21f, palette.primary, bold = true, tabular = true)
        strip.addView(fpsValue)
        strip.addView(
            text(context.getString(R.string.overlay_fps), 8.5f, palette.onSurfaceVariant)
                .apply { setPadding(dp(4), dp(6), 0, 0) },
        )

        val minValue = text("", 8.5f, palette.onSurfaceVariant, tabular = true)
        minValue.visibility = View.GONE
        strip.addView(minValue)

        strip.addView(
            hudDivider(),
            LinearLayout.LayoutParams(dp(1), dp(18)).apply { marginStart = dp(10); marginEnd = dp(10) },
        )
        val cpuValue = text(DASH, 11.5f, palette.onSurface, tabular = true)
        strip.addView(cpuValue)
        strip.addView(
            hudDivider(),
            LinearLayout.LayoutParams(dp(1), dp(18)).apply { marginStart = dp(10); marginEnd = dp(10) },
        )
        val gpuValue = text(DASH, 11.5f, palette.onSurface, tabular = true)
        strip.addView(gpuValue)
        strip.addView(
            hudDivider(),
            LinearLayout.LayoutParams(dp(1), dp(18)).apply { marginStart = dp(10); marginEnd = dp(10) },
        )
        val cpuTempValue = text(DASH, 11.5f, palette.onSurface, tabular = true)
        strip.addView(cpuTempValue)
        strip.addView(
            hudDivider(),
            LinearLayout.LayoutParams(dp(1), dp(18)).apply { marginStart = dp(10); marginEnd = dp(10) },
        )
        val pingValue = text(DASH, 11.5f, palette.onSurface, tabular = true)
        strip.addView(pingValue)

        val spark = Sparkline(context, palette)
        strip.addView(
            spark,
            LinearLayout.LayoutParams(dp(56), dp(18)).apply { marginStart = dp(10) },
        )

        column.addView(strip, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        return HudViews(
            fps = fpsValue,
            min = minValue,
            spark = spark,
            cpu = cpuValue,
            gpu = gpuValue,
            cpuTemp = cpuTempValue,
            ping = pingValue,
        )
    }

    /** The music controller: only there while a session is playing or paused. */
    private fun buildMusicCard(column: LinearLayout) {
        val card =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = surface(palette.surface, HUD_CARD_RADIUS_DP)
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
        val title = text("", 11f, palette.onSurface, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val artist = text("", 9.5f, palette.onSurfaceVariant).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        card.addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        card.addView(
            artist,
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(1) },
        )

        val controls = hudRow().apply { setPadding(0, dp(9), 0, 0) }
        val playPause = hudButton(android.R.drawable.ic_media_play) { togglePlayback() }
        controls.addView(
            hudButton(android.R.drawable.ic_media_previous) {
                mediaController?.transportControls?.skipToPrevious()
            },
            LinearLayout.LayoutParams(dp(HUD_BUTTON_DP), dp(HUD_BUTTON_DP)),
        )
        controls.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        controls.addView(
            playPause,
            LinearLayout.LayoutParams(dp(HUD_BUTTON_DP), dp(HUD_BUTTON_DP)),
        )
        controls.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        controls.addView(
            hudButton(android.R.drawable.ic_media_next) {
                mediaController?.transportControls?.skipToNext()
            },
            LinearLayout.LayoutParams(dp(HUD_BUTTON_DP), dp(HUD_BUTTON_DP)),
        )
        card.addView(controls, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        column.addView(
            card,
            LinearLayout.LayoutParams(dp(HUD_CARD_WIDTH_DP), WRAP_CONTENT).apply {
                if (column.childCount > 0) topMargin = dp(6)
            },
        )
        musicViews = MusicViews(title, artist, playPause)
    }

    /** Drags the HUD vertically and drops it onto the nearer edge, like the beacon. */
    @SuppressLint("ClickableViewAccessibility")
    private fun makeDraggable(view: View, onTap: (() -> Unit)? = null) {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startY = 0
        var dragging = false
        view.setOnTouchListener { _, event ->
            val params = hudParams
            if (params == null) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startY = params.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!dragging && (abs(dx) > slop * 2 || abs(dy) > slop * 2)) dragging = true
                    if (dragging) {
                        params.y =
                            (startY + dy)
                                .roundToInt()
                                .coerceIn(dp(4), (screen().height() - dp(64)).coerceAtLeast(dp(4)))
                        runCatching { windowManager.updateViewLayout(view, params) }
                    }
                }
                MotionEvent.ACTION_UP ->
                    if (dragging) {
                        prefs.handleY =
                            ((params.y + dp(40)).toFloat() / screen().height()).coerceIn(0.05f, 0.95f)
                        moveToSide(event.rawX > screen().width() / 2f)
                        refreshHud()
                    } else {
                        onTap?.invoke()
                    }
                MotionEvent.ACTION_CANCEL -> if (dragging) refreshHud()
            }
            true
        }
    }

    private fun moveToSide(right: Boolean) {
        prefs.handleRight = right
        handle?.onRight = right
        handleParams?.let { params ->
            params.gravity = Gravity.TOP or if (right) Gravity.RIGHT else Gravity.LEFT
            handle?.let { beacon -> runCatching { windowManager.updateViewLayout(beacon, params) } }
        }
        if (monitorView != null) {
            removeMonitor()
            addMonitor()
        }
    }

    private fun updateHudStats() {
        val views = hudViews ?: return
        val samples = historyInOrder()
        views.fps.text = if (fps > 0f) fps.roundToInt().toString() else DASH
        views.spark.update(samples, targetHz)
        views.min.text =
            samples.minOrNull()?.let { context.getString(R.string.overlay_minimum, it.roundToInt()) }
                ?: DASH
        views.clock?.let { clock ->
            val time = DateFormat.getTimeFormat(context).format(Date())
            val battery = tools.battery()?.let { (level, _) -> "$level%" }
            clock.text = if (battery != null) "$time  $battery" else time
        }

        val s = snapshot
        views.cpu?.let { cpu ->
            cpu.text = SystemMonitor.formatPercent(s?.cpuLoad, DASH)
            cpu.setTextColor(palette.loadColor(s?.cpuLoad))
        }
        val cpuKhz = s?.clusters?.mapNotNull { it.curKhz }?.maxOrNull()
        views.cpuSub?.text = SystemMonitor.formatKhz(cpuKhz, DASH)
        views.gpu?.let { gpu ->
            gpu.text = SystemMonitor.formatPercent(s?.gpu?.load, DASH)
            gpu.setTextColor(palette.loadColor(s?.gpu?.load))
        }
        views.gpuSub?.text = SystemMonitor.formatHz(s?.gpu?.curHz, DASH)

        val cpuTemp = s?.temps?.cpu
        views.cpuTemp?.let { temperature ->
            temperature.text = degrees(cpuTemp, precise = true)
            temperature.setTextColor(palette.temperatureColor(cpuTemp, BOARD_COOL, BOARD_HOT))
        }
        val board = tools.boardTemperature()
        views.board?.let { temperature ->
            temperature.text = degrees(board, precise = true)
            temperature.setTextColor(palette.temperatureColor(board, BOARD_COOL, BOARD_HOT))
        }

        views.ping?.text = GameMetrics.ping.latest()?.let { result -> "${result.rttMs}ms" } ?: DASH
        views.game?.text =
            GameMetrics.processSample()?.let { sample -> "${sample.cpuPercent.roundToInt()}%" } ?: DASH
        views.low1?.text =
            GameMetrics.summary(targetHz).let { stats ->
                if (stats.samples > 0) stats.low1.roundToInt().toString() else DASH
            }
    }

    private fun appLabel(pkg: String): String =
        runCatching {
                context.packageManager.getApplicationLabel(
                    context.packageManager.getApplicationInfo(pkg, 0)
                )
                .toString()
            }
            .getOrDefault(pkg)

    // Music

    private val mediaCallback =
        object : MediaController.Callback() {
            override fun onPlaybackStateChanged(state: PlaybackState?) {
                refreshHud()
            }

            override fun onMetadataChanged(metadata: MediaMetadata?) {
                refreshHud()
            }

            override fun onSessionDestroyed() {
                mediaController?.unregisterCallback(this)
                mediaController = null
                refreshHud()
            }
        }

    private val mediaListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            val picked = pickSession(controllers)
            main.post { bindMedia(picked) }
        }

    /**
     * The session to follow, or null when nothing is playing.
     *
     * Falls back to null rather than to "whatever session exists": an idle browser tab or a paused
     * podcast still exposes a session, and following one of those is how the card ended up pinned
     * to the HUD with nothing to show.
     */
    private fun pickSession(controllers: List<MediaController>?): MediaController? =
        controllers?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }

    /**
     * Sessions are read through the notification listener ZeroEngine already runs, which is the only
     * route an app holds without MEDIA_CONTENT_CONTROL.
     */
    private fun startMedia() {
        if (mediaListening) return
        val manager = mediaSessions ?: return
        val component = ComponentName(context, DanmakuListenerService::class.java)
        try {
            manager.addOnActiveSessionsChangedListener(mediaListener, component)
            mediaListening = true
            bindMedia(pickSession(manager.getActiveSessions(component)))
        } catch (e: SecurityException) {
            Log.w(TAG, "No access to the media sessions", e)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Cannot follow the media sessions", e)
        }
    }

    private fun stopMedia() {
        if (mediaListening) {
            runCatching { mediaSessions?.removeOnActiveSessionsChangedListener(mediaListener) }
            mediaListening = false
        }
        mediaController?.unregisterCallback(mediaCallback)
        mediaController = null
        musicViews = null
    }

    private fun bindMedia(controller: MediaController?) {
        if (controller?.sessionToken == mediaController?.sessionToken) {
            refreshHud()
            return
        }
        mediaController?.unregisterCallback(mediaCallback)
        mediaController = controller
        controller?.registerCallback(mediaCallback, main)
        refreshHud()
    }

    /**
     * Whether there is something to show behind the music card.
     *
     * Only a session that is actually playing counts. Paused used to be included, which meant the
     * card never went away: pausing a track left the session alive, so the HUD kept drawing a
     * player for music that had stopped. A paused player is not something to look at, and the
     * overlay is an overlay - it should be out of the way the moment it has nothing to say.
     */
    private fun musicActive(): Boolean =
        mediaController?.playbackState?.state == PlaybackState.STATE_PLAYING

    private fun togglePlayback() {
        val controls = mediaController?.transportControls ?: return
        if (mediaController?.playbackState?.state == PlaybackState.STATE_PLAYING) {
            controls.pause()
        } else {
            controls.play()
        }
    }

    /**
     * Writes the current track into whichever music views are on screen.
     *
     * The panel and the optional HUD card each own their own views, and only one of them exists at
     * a time, so this is a no-op when the other is open.
     */
    private fun updateMusic() {
        val views = musicViews ?: return
        val metadata = mediaController?.metadata
        val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
        val artist =
            metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM)
        views.title.text = title ?: context.getString(R.string.overlay_music_nothing)
        views.artist.text = artist ?: ""
        views.artist.visibility = if (artist.isNullOrBlank()) View.GONE else View.VISIBLE
        val playing = mediaController?.playbackState?.state == PlaybackState.STATE_PLAYING
        views.playPause.setImageResource(
            if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        )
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
        updateSampling()
        main.post(tick)
    }

    private fun closePanel() {
        main.removeCallbacks(tick)
        panel?.let { remove(it) }
        panel = null
        panelViews = null
        // The panel is the owner of the music views now. Leaving the reference behind would make
        // updateMusic write into a detached view and, worse, keep it alive.
        musicViews = null
        updateFpsTracking()
        updateSampling()
    }

    private class PanelViews(
        val root: View,
        val clock: TextView,
        val fps: TextView,
        val min: TextView,
        val spark: Sparkline,
        val battery: TextView,
        val board: TextView,
        val cpuTemp: TextView,
        val cpuLoad: TextView,
        val cpuClock: TextView,
        val gpuLoad: TextView,
        val gpuClock: TextView,
    )

    private class Hero(
        val fps: TextView,
        val min: TextView,
        val spark: Sparkline,
        val battery: TextView,
        val board: TextView,
        val cpuTemp: TextView,
    )

    private class Loads(
        val cpuLoad: TextView,
        val cpuClock: TextView,
        val gpuLoad: TextView,
        val gpuClock: TextView,
    )

    /** The readouts of whichever compact HUD is showing; the card fills every field, the strip some. */
    private class HudViews(
        val fps: TextView,
        val min: TextView,
        val spark: Sparkline,
        val clock: TextView? = null,
        val cpu: TextView? = null,
        val cpuSub: TextView? = null,
        val gpu: TextView? = null,
        val gpuSub: TextView? = null,
        val cpuTemp: TextView? = null,
        val board: TextView? = null,
        val ping: TextView? = null,
        val game: TextView? = null,
        val low1: TextView? = null,
    )

    private class MusicViews(
        val title: TextView,
        val artist: TextView,
        val playPause: ImageView,
    )

    private fun updateStats(views: PanelViews) {
        views.clock.text = DateFormat.getTimeFormat(context).format(Date())

        val samples = historyInOrder()
        views.fps.text = if (fps > 0f) fps.roundToInt().toString() else DASH
        views.spark.update(samples, targetHz)
        views.min.text =
            samples.minOrNull()?.let { context.getString(R.string.overlay_minimum, it.roundToInt()) }
                ?: DASH

        val battery = tools.battery()
        views.battery.text = battery?.let { (level, _) -> "$level%" } ?: DASH
        val board = tools.boardTemperature()
        views.board.text = degrees(board, precise = true)
        views.board.setTextColor(palette.temperatureColor(board, BOARD_COOL, BOARD_HOT))

        val s = snapshot
        val cpuTemp = s?.temps?.cpu
        views.cpuTemp.text = degrees(cpuTemp, precise = true)
        views.cpuTemp.setTextColor(palette.temperatureColor(cpuTemp, BOARD_COOL, BOARD_HOT))

        views.cpuLoad.text = SystemMonitor.formatPercent(s?.cpuLoad, DASH)
        views.cpuLoad.setTextColor(palette.loadColor(s?.cpuLoad))
        // The fastest cluster's clock: the one the game is most likely waiting on
        val cpuKhz = s?.clusters?.mapNotNull { it.curKhz }?.maxOrNull()
        views.cpuClock.text =
            context.getString(R.string.overlay_cpu) +
                (cpuKhz?.let { " " + SystemMonitor.formatKhz(it, DASH) } ?: "")

        views.gpuLoad.text = SystemMonitor.formatPercent(s?.gpu?.load, DASH)
        views.gpuLoad.setTextColor(palette.loadColor(s?.gpu?.load))
        views.gpuClock.text =
            context.getString(R.string.overlay_gpu) +
                (s?.gpu?.curHz?.let { " " + SystemMonitor.formatHz(it, DASH) } ?: "")
    }

    /** Builds the panel for [pkg]; rebuilt every time it opens, so it always shows the state. */
    private inner class PanelBuilder(private val pkg: String) {

        private val pm = context.packageManager
        private lateinit var content: LinearLayout

        fun build(): PanelViews {
            val root =
                FrameLayout(context).apply {
                    background = scrim()
                    setOnClickListener { closePanel() }
                }
            val sheet =
                FrameLayout(context).apply {
                    background = surface(palette.surface, panelRadius(), innerCorners())
                    clipToOutline = true
                    // Taps on the sheet must not reach the scrim
                    isClickable = true
                }
            val column =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(16), dp(16), dp(16), dp(24))
                }
            content = column
            val scroll =
                ScrollView(context).apply {
                    isVerticalScrollBarEnabled = false
                    addView(column, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                }
            sheet.addView(scroll, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            root.addView(
                sheet,
                FrameLayout.LayoutParams(dp(panelWidthDp()), MATCH_PARENT).apply {
                    gravity = Gravity.TOP or if (prefs.handleRight) Gravity.RIGHT else Gravity.LEFT
                },
            )

            val clock = buildHeader()
            val hero = buildHero()
            val loads = buildLoads()
            addProfiles()
            addMusic()
            addHudStyle()
            addLive()
            addReplies()
            addSession()
            addTools()
            addFloatingApps()
            addOpenWindows()

            return PanelViews(
                root = root,
                clock = clock,
                fps = hero.fps,
                min = hero.min,
                spark = hero.spark,
                battery = hero.battery,
                board = hero.board,
                cpuTemp = hero.cpuTemp,
                cpuLoad = loads.cpuLoad,
                cpuClock = loads.cpuClock,
                gpuLoad = loads.gpuLoad,
                gpuClock = loads.gpuClock,
            )
        }

        private fun buildHeader(): TextView {
            val header = row()
            header.addView(
                ImageView(context).apply {
                    setImageDrawable(runCatching { pm.getApplicationIcon(pkg) }.getOrNull())
                    background = surface(palette.surfaceContainerHigh, 14f)
                    setPadding(dp(6), dp(6), dp(6), dp(6))
                },
                LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) },
            )
            val titles =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_VERTICAL
                }
            titles.addView(
                text(label(pkg), 20f, palette.onSurface, bold = true).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    // A long game name shrinks before it is cut
                    autoSize(15, 20)
                }
            )
            val current = registry.profile(pkg) ?: Profile.DEFAULT
            titles.addView(
                text(
                        context.getString(R.string.overlay_profile_active, profileName(current)),
                        12f,
                        palette.onSurfaceVariant,
                    )
                    .apply { setPadding(0, dp(2), 0, 0) }
            )
            header.addView(titles, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            val clock = text("", 12f, palette.onSurfaceVariant, tabular = true)
            header.addView(clock)
            content.addView(header)
            return clock
        }

        /**
         * The hero card, the app's own shape for the thing that matters most: a gradient from the
         * theme's primary container, the frame rate with the last minute of it, and the three
         * readings a session is judged by. The blocks inside are inset in tone, not outlined, which
         * is how the app stacks Battery, Board and CPU.
         */
        private fun buildHero(): Hero {
            val card =
                FrameLayout(context).apply {
                    background = heroSurface()
                    setPadding(dp(14), dp(13), dp(14), dp(13))
                    layoutParams =
                        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(14) }
                }
            val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

            val top = row()
            val left = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            left.addView(
                text(context.getString(R.string.overlay_frames), 12f, palette.onPrimaryContainer)
                    .apply { alpha = 0.84f }
            )
            val numberRow =
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.BOTTOM
                }
            val fps = text(DASH, 42f, palette.onPrimaryContainer, bold = true, tabular = true)
            numberRow.addView(fps)
            numberRow.addView(
                text(context.getString(R.string.overlay_fps), 13f, palette.onPrimaryContainer)
                    .apply {
                        alpha = 0.7f
                        setPadding(dp(6), 0, 0, dp(7))
                    }
            )
            left.addView(numberRow)
            top.addView(left, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            val min =
                text(DASH, 12f, palette.onPrimaryContainer, tabular = true).apply {
                    alpha = 0.84f
                    maxLines = 1
                }
            top.addView(
                min,
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.BOTTOM },
            )
            body.addView(top)

            val spark =
                Sparkline(context, palette).apply {
                    layoutParams =
                        LinearLayout.LayoutParams(MATCH_PARENT, dp(38)).apply {
                            topMargin = dp(7)
                            bottomMargin = dp(11)
                        }
                }
            body.addView(spark)

            val media = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            val battery = mediaBlock(media, R.string.overlay_battery, addGap = true)
            val board = mediaBlock(media, R.string.overlay_board, addGap = true)
            val cpuTemp = mediaBlock(media, R.string.overlay_cpu, addGap = false)
            body.addView(media)

            card.addView(body, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            content.addView(card)
            return Hero(fps, min, spark, battery, board, cpuTemp)
        }

        private fun mediaBlock(parent: LinearLayout, name: Int, addGap: Boolean): TextView {
            val block =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    background = surface(MEDIA_BLOCK_TINT, 14f)
                    setPadding(dp(9), dp(8), dp(9), dp(9))
                }
            block.addView(
                text(context.getString(name), 11f, palette.onPrimaryContainer).apply { alpha = 0.76f }
            )
            val value =
                text(DASH, 17f, palette.onPrimaryContainer, bold = true, tabular = true).apply {
                    // The widest reading is "47.3°": keep it on one line, never wrapped mid number
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(3), 0, 0)
                }
            block.addView(value)
            parent.addView(
                block,
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { if (addGap) marginEnd = dp(8) },
            )
            return value
        }

        private fun buildLoads(): Loads {
            val loads = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            val cpu = loadBlock(loads, R.string.overlay_cpu, addGap = true)
            val gpu = loadBlock(loads, R.string.overlay_gpu, addGap = false)
            content.addView(
                loads,
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) },
            )
            return Loads(cpu.first, cpu.second, gpu.first, gpu.second)
        }

        private fun loadBlock(parent: LinearLayout, name: Int, addGap: Boolean): Pair<TextView, TextView> {
            val block =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    background = surface(palette.surfaceContainerLow, 16f)
                    setPadding(dp(13), dp(10), dp(13), dp(11))
                }
            val value =
                text(DASH, 19f, palette.onSurface, bold = true, tabular = true).apply { maxLines = 1 }
            block.addView(value)
            val detail =
                text(context.getString(name), 11f, palette.onSurfaceVariant, tabular = true).apply {
                    // "CPU 2.71 GHz" has to survive a narrow panel: wrap it rather than cut it
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(3), 0, 0)
                }
            block.addView(detail)
            parent.addView(
                block,
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { if (addGap) marginEnd = dp(8) },
            )
            return value to detail
        }

        private fun addProfiles() {
            section(R.string.profile_title)
            val current = registry.profile(pkg) ?: Profile.DEFAULT
            val bar =
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    background = surface(palette.surfaceContainerLow, PILL_RADIUS_DP)
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                }
            Profile.entries.forEach { profile ->
                val selected = profile == current
                val chip =
                    text(
                            profileName(profile),
                            12.5f,
                            if (selected) palette.onSecondaryContainer else palette.onSurfaceVariant,
                            bold = selected,
                        )
                        .apply {
                            gravity = Gravity.CENTER
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            // "Performance" does not fit a third of the panel at 12.5sp
                            autoSize(9, 12)
                            if (selected) {
                                background = surface(palette.secondaryContainer, PILL_RADIUS_DP)
                            }
                            setPadding(dp(4), dp(9), dp(4), dp(9))
                            setOnClickListener {
                                registry.put(pkg, profile)
                                reopen()
                            }
                        }
                bar.addView(
                    chip,
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                        if (profile != Profile.entries.last()) marginEnd = dp(4)
                    },
                )
            }
            content.addView(bar)
            if (current == Profile.BATTERY) {
                content.addView(
                    text(
                            context.getString(R.string.overlay_battery_cap, GameModes.BATTERY_FPS),
                            11f,
                            palette.onSurfaceVariant,
                        )
                        .apply { setPadding(dp(2), dp(8), 0, 0) }
                )
            }
        }

        private fun addLive() {
            section(R.string.overlay_live)
            val stats = GameMetrics.summary(targetHz)
            val ping = GameMetrics.ping.latest()
            val process = GameMetrics.processSample()
            val lines =
                buildString {
                    append(
                        context.getString(
                            R.string.overlay_live_ping,
                            ping?.rttMs ?: 0,
                            ping?.jitterMs ?: 0,
                            ping?.lossPercent ?: 0,
                        )
                    )
                    append('\n')
                    append(
                        context.getString(
                            R.string.overlay_live_process,
                            process?.cpuPercent?.roundToInt() ?: 0,
                            process?.threads ?: 0,
                            process?.rssMb ?: 0,
                        )
                    )
                    append('\n')
                    append(
                        context.getString(
                            R.string.overlay_live_frames,
                            stats.average.roundToInt(),
                            stats.low1.roundToInt(),
                            stats.drops,
                        )
                    )
                    append('\n')
                    append(
                        context.getString(
                            R.string.overlay_live_touch,
                            TouchRate.label(),
                            GameMetrics.drainPerHour() ?: 0f,
                        )
                    )
                    append('\n')
                    append(lastThermalLabel())
                }
            content.addView(
                text(lines, 11f, palette.onSurfaceVariant).apply { setPadding(0, dp(7), 0, 0) },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT),
            )
        }

        /** The newest thermal or clock event, or the honest "nothing happened" line. */
        private fun lastThermalLabel(): String {
            val events = GameMetrics.thermalEvents()
            val last = events.lastOrNull()
            return if (last == null) {
                context.getString(R.string.overlay_live_thermal_none)
            } else {
                context.getString(R.string.overlay_live_thermal, last.label, GameMetrics.thermalCount())
            }
        }

        private fun addReplies() {
            if (!prefs.quickReply) return
            val waiting = ReplyStore.all()
            if (waiting.isEmpty()) return
            section(R.string.overlay_reply)
            val button =
                text(
                        context.getString(R.string.overlay_reply_count, waiting.size),
                        11.5f,
                        palette.onSecondaryContainer,
                        bold = true,
                    )
                    .apply {
                        gravity = Gravity.CENTER
                        background = surface(palette.secondaryContainer, PILL_RADIUS_DP)
                        setPadding(dp(10), dp(9), dp(10), dp(9))
                        setOnClickListener {
                            closePanel()
                            openReplies()
                        }
                    }
            content.addView(
                button,
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(7) },
            )
        }

        private fun addSession() {
            if (!prefs.sessionHistory) return
            val last = session.recent(1).firstOrNull() ?: return
            section(R.string.overlay_history)
            val lines =
                context.getString(
                    R.string.overlay_history_line,
                    appLabel(last.packageName),
                    last.seconds / 60,
                    last.average.roundToInt(),
                    last.low1.roundToInt(),
                    last.throttles,
                )
            content.addView(
                text(lines, 11f, palette.onSurfaceVariant).apply { setPadding(0, dp(7), 0, 0) },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT),
            )
        }

        /**
         * The player, inside the panel.
         *
         * It used to be a card in its own window over the game, which meant it was on screen the
         * whole session whether or not anything was playing - and it could not be dismissed
         * without opening the panel anyway. In here it costs one section of a sheet the user
         * already opened on purpose, and disappears with the panel.
         */
        private fun addMusic() {
            section(R.string.overlay_music)
            if (mediaController == null) {
                content.addView(
                    text(
                            context.getString(R.string.overlay_music_nothing),
                            11.5f,
                            palette.onSurfaceVariant,
                        )
                        .apply { setPadding(dp(2), dp(2), 0, dp(2)) },
                    LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT),
                )
                return
            }
            val card =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    background = surface(palette.surfaceContainerHigh, HUD_CARD_RADIUS_DP)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                }
            val title = text("", 12f, palette.onSurface, bold = true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val artist = text("", 10f, palette.onSurfaceVariant).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            card.addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            card.addView(
                artist,
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(1) },
            )
            val controls = row().apply { setPadding(0, dp(9), 0, 0) }
            val playPause = hudButton(android.R.drawable.ic_media_play) { togglePlayback() }
            controls.addView(
                hudButton(android.R.drawable.ic_media_previous) {
                    mediaController?.transportControls?.skipToPrevious()
                },
                LinearLayout.LayoutParams(dp(HUD_BUTTON_DP), dp(HUD_BUTTON_DP)),
            )
            controls.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            controls.addView(
                playPause,
                LinearLayout.LayoutParams(dp(HUD_BUTTON_DP), dp(HUD_BUTTON_DP)),
            )
            controls.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            controls.addView(
                hudButton(android.R.drawable.ic_media_next) {
                    mediaController?.transportControls?.skipToNext()
                },
                LinearLayout.LayoutParams(dp(HUD_BUTTON_DP), dp(HUD_BUTTON_DP)),
            )
            card.addView(controls, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            content.addView(
                card,
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    topMargin = dp(7)
                },
            )
            // The panel owns these views now, so the live update path has to write to them.
            musicViews = MusicViews(title, artist, playPause)
            updateMusic()
        }

        private fun addHudStyle() {
            section(R.string.overlay_hud_style)
            val line = row().apply { setPadding(0, dp(7), 0, 0) }
            HUD_STYLES.forEach { (value, name) ->
                val active = prefs.hudStyle == value
                val chip =
                    text(
                            context.getString(name),
                            11.5f,
                            if (active) palette.onPrimaryContainer else palette.onSurfaceVariant,
                            bold = active,
                        )
                        .apply {
                            gravity = Gravity.CENTER
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            background =
                                surface(
                                    if (active) palette.primaryContainer
                                    else palette.surfaceContainerHigh,
                                    PILL_RADIUS_DP,
                                )
                            setPadding(dp(4), dp(9), dp(4), dp(9))
                            setOnClickListener {
                                prefs.hudStyle = value
                                applyHudStyle()
                                closePanel()
                            }
                        }
                line.addView(
                    chip,
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                        if (value != HUD_STYLES.last().first) marginEnd = dp(6)
                    },
                )
            }
            content.addView(line, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

        private fun addTools() {
            section(R.string.overlay_tools)
            toolTiles().chunked(TOOLS_PER_ROW).forEach { line ->
                val lineRow = row().apply { setPadding(0, dp(7), 0, 0) }
                line.forEach { tile -> tool(lineRow, tile) }
                // Empty cells keep the last tile as wide as the others
                repeat(TOOLS_PER_ROW - line.size) {
                    lineRow.addView(
                        View(context),
                        LinearLayout.LayoutParams(0, 0, 1f).apply { marginEnd = dp(7) },
                    )
                }
                content.addView(lineRow)
            }
        }

        private fun toolTiles(): List<Tile> =
            listOf(
                Tile(R.drawable.ic_overlay_screenshot, R.string.overlay_screenshot, false) {
                    closePanel()
                    handle?.visibility = View.INVISIBLE
                    main.postDelayed({ tools.takeScreenshot() }, SCREENSHOT_DELAY_MS)
                    main.postDelayed({ handle?.visibility = View.VISIBLE }, SCREENSHOT_DELAY_MS + 1500)
                },
                Tile(R.drawable.ic_overlay_record, R.string.overlay_record, RecorderEngine.isRecording()) {
                    closePanel()
                    if (RecorderEngine.isRecording()) {
                        // Stops the encoder and keeps the file; the toast names where it went
                        val path = RecorderEngine.stop()
                        CaptureService.stop(context)
                        toast(
                            if (path == null) R.string.overlay_record_failed else R.string.overlay_record_saved
                        )
                    } else {
                        CaptureActivity.record(context)
                    }
                },
                Tile(R.drawable.ic_overlay_replay, R.string.overlay_replay, prefs.replayBuffer) {
                    prefs.replayBuffer = !prefs.replayBuffer
                    if (prefs.replayBuffer) {
                        CaptureActivity.replay(context)
                    } else {
                        ReplayEngine.detach()
                        CaptureService.stop(context)
                    }
                    reopen()
                },
                Tile(R.drawable.ic_overlay_clip, R.string.overlay_replay_save, false) {
                    closePanel()
                    ReplayEngine.save { path ->
                        main.post {
                            toast(
                                if (path == null) R.string.overlay_replay_empty
                                else R.string.overlay_replay_saved
                            )
                        }
                    }
                },
                Tile(R.drawable.ic_overlay_report, R.string.overlay_report_title, false) {
                    closePanel()
                    runCatching {
                        context.startActivity(
                            Intent(context, SessionReportActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                },
                Tile(R.drawable.ic_overlay_dnd, R.string.overlay_dnd, tools.dndOn) {
                    tools.setDnd(!tools.dndOn)
                    reopen()
                },
                Tile(R.drawable.ic_overlay_fps, R.string.overlay_fps_counter, prefs.fpsCounter) {
                    prefs.fpsCounter = !prefs.fpsCounter
                    // One readout at a time: the monitor shows the frame rate too
                    if (prefs.fpsCounter) prefs.monitorHud = false
                    updateCounters()
                    reopen()
                },
                Tile(R.drawable.ic_overlay_monitor, R.string.overlay_monitor, prefs.monitorHud) {
                    prefs.monitorHud = !prefs.monitorHud
                    if (prefs.monitorHud) prefs.fpsCounter = false
                    updateCounters()
                    reopen()
                },
                Tile(android.R.drawable.ic_media_play, R.string.overlay_music, prefs.musicPlayer) {
                    prefs.musicPlayer = !prefs.musicPlayer
                    if (prefs.musicPlayer) startMedia() else stopMedia()
                    refreshHud()
                    reopen()
                },
                Tile(R.drawable.ic_overlay_reply, R.string.overlay_reply, ReplyStore.all().isNotEmpty()) {
                    closePanel()
                    openReplies()
                },
                Tile(R.drawable.ic_overlay_boost, R.string.overlay_boost, false) {
                    tuning.freeMemory()
                    reopen()
                },
                Tile(
                    R.drawable.ic_overlay_audio,
                    R.string.overlay_audio,
                    prefs.audioPreset(pkg) != EnginePrefs.AUDIO_OFF,
                ) {
                    val next = nextAudioPreset(prefs.audioPreset(pkg))
                    prefs.setAudioPreset(pkg, next)
                    audio.attachPreset(next)
                    reopen()
                },
                Tile(
                    R.drawable.ic_overlay_brightness,
                    R.string.overlay_brightness,
                    tools.brightnessLocked,
                ) {
                    tools.setBrightnessLocked(!tools.brightnessLocked)
                    reopen()
                },
                Tile(R.drawable.ic_overlay_touch, R.string.overlay_touch, prefs.touchGameMode(pkg)) {
                    prefs.setTouchGameMode(pkg, !prefs.touchGameMode(pkg))
                    reopen()
                },
                Tile(R.drawable.ic_overlay_danmaku, R.string.overlay_danmaku, prefs.danmakuEnabled) {
                    val newState = !prefs.danmakuEnabled
                    com.fakhrads.zeroengine.danmaku.DanmakuManager.get()?.setDanmakuEnabled(newState)
                    reopen()
                },
                Tile(R.drawable.ic_overlay_lock, R.string.overlay_lock_status_bar, tools.statusBarLocked) {
                    tools.setStatusBarLocked(!tools.statusBarLocked)
                    reopen()
                },
                Tile(
                    R.drawable.ic_overlay_lock_nav,
                    R.string.overlay_lock_navigation,
                    tools.navigationLocked,
                ) {
                    tools.setNavigationLocked(!tools.navigationLocked)
                    reopen()
                },
            )

        private fun tool(parent: LinearLayout, tile: Tile) {
            val container =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    background =
                        surface(
                            if (tile.active) palette.primaryContainer else palette.surfaceContainerLow,
                            TILE_RADIUS_DP,
                        )
                    minimumHeight = dp(TOOL_MIN_HEIGHT_DP)
                    setPadding(dp(7), dp(10), dp(7), dp(9))
                    setOnClickListener { tile.onClick() }
                }
            container.addView(
                ImageView(context).apply {
                    setImageResource(tile.icon)
                    setColorFilter(
                        if (tile.active) palette.onPrimaryContainer else palette.onSurfaceVariant
                    )
                },
                LinearLayout.LayoutParams(dp(20), dp(20)),
            )
            container.addView(
                text(
                        context.getString(tile.name),
                        10.5f,
                        if (tile.active) palette.onPrimaryContainer else palette.onSurfaceVariant,
                    )
                    .apply {
                        gravity = Gravity.CENTER
                        // Two lines, because a third of the panel cannot hold "Lock navigation"
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        autoSize(9, 10)
                        setPadding(0, dp(7), 0, 0)
                    },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT),
            )
            parent.addView(
                container,
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(7) },
            )
        }

        private fun addFloatingApps() {
            section(R.string.overlay_floating)
            val pinned = pinnedApps()
            val strip = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            pinned.forEach { app -> strip.addView(appTile(app, showLabel = false)) }
            strip.addView(
                iconTile(R.drawable.ic_overlay_apps, context.getString(R.string.overlay_all_apps)) {
                    showAllApps()
                }
            )
            content.addView(
                HorizontalScrollView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                    isHorizontalScrollBarEnabled = false
                    clipChildren = true
                    addView(strip)
                }
            )
            if (pinned.isEmpty()) {
                content.addView(
                    text(context.getString(R.string.overlay_pin_hint), 11f, palette.onSurfaceVariant)
                        .apply { setPadding(0, dp(6), 0, 0) }
                )
            }
        }

        private fun addOpenWindows() {
            val windows = floating.tasks()
            if (windows.isEmpty()) return
            section(R.string.overlay_windows)
            windows.forEach { window -> content.addView(windowRow(window)) }
        }

        private fun windowRow(window: FloatingTask): View {
            val row = row().apply { setPadding(0, dp(3), 0, dp(3)) }
            row.addView(
                ImageView(context).apply {
                    setImageDrawable(runCatching { pm.getApplicationIcon(window.pkg) }.getOrNull())
                    background = surface(palette.surfaceContainerLow, 10f)
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                },
                LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(10) },
            )
            row.addView(
                text(
                        label(window.pkg),
                        13f,
                        if (window.minimized) palette.onSurfaceVariant else palette.onSurface,
                    )
                    .apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
            )
            if (window.minimized) {
                row.addView(
                    smallButton(R.drawable.ic_overlay_restore, R.string.overlay_restore) {
                        floating.restore(window.taskId)
                        closePanel()
                    }
                )
            } else {
                row.addView(
                    smallButton(R.drawable.ic_overlay_minimize, R.string.overlay_minimize) {
                        floating.minimize(window.taskId)
                        reopen()
                    }
                )
            }
            row.addView(
                smallButton(R.drawable.ic_overlay_fullscreen, R.string.overlay_fullscreen) {
                    closePanel()
                    floating.fullscreen(window.taskId)
                }
            )
            row.addView(
                smallButton(R.drawable.ic_overlay_close, R.string.overlay_close) {
                    floating.close(window.taskId)
                    reopen()
                }
            )
            return row
        }

        /** Replaces the panel's sections below the header and the hero with every app. */
        private fun showAllApps() {
            while (content.childCount > 2) content.removeViewAt(2)
            section(R.string.overlay_all_apps)
            content.addView(
                text(context.getString(R.string.overlay_all_apps_hint), 11f, palette.onSurfaceVariant)
                    .apply { setPadding(0, 0, 0, dp(8)) }
            )
            val pinned = pinnedApps().toSet()
            var line: LinearLayout? = null
            floating.launchableApps().forEachIndexed { index, app ->
                if (index % APPS_PER_ROW == 0) {
                    line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                    content.addView(line)
                }
                line?.addView(appTile(app, showLabel = true, pinned = app in pinned))
            }
        }

        private fun appTile(app: String, showLabel: Boolean, pinned: Boolean = false): View {
            val tile =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    background =
                        surface(
                            if (pinned) palette.surfaceContainerHigh else palette.surfaceContainerLow,
                            14f,
                        )
                    setPadding(dp(4), dp(6), dp(4), dp(6))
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
                ImageView(context).apply {
                    setImageDrawable(runCatching { pm.getApplicationIcon(app) }.getOrNull())
                },
                LinearLayout.LayoutParams(dp(34), dp(34)),
            )
            if (showLabel) {
                tile.addView(
                    text(label(app), 10f, palette.onSurfaceVariant).apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        gravity = Gravity.CENTER
                    },
                    LinearLayout.LayoutParams(dp(APP_TILE_WIDTH - 8), WRAP_CONTENT).apply {
                        topMargin = dp(4)
                    },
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
                    background = surface(palette.surfaceContainer, 14f)
                    contentDescription = name
                    setPadding(dp(4), dp(6), dp(4), dp(6))
                    setOnClickListener { onClick() }
                }
            tile.addView(
                ImageView(context).apply {
                    setImageResource(icon)
                    setColorFilter(palette.onSurfaceVariant)
                },
                LinearLayout.LayoutParams(dp(34), dp(34)),
            )
            tile.layoutParams = LinearLayout.LayoutParams(dp(APP_TILE_WIDTH), WRAP_CONTENT)
            return tile
        }

        private fun smallButton(icon: Int, name: Int, onClick: () -> Unit) =
            ImageView(context).apply {
                setImageResource(icon)
                setColorFilter(palette.onSurfaceVariant)
                contentDescription = context.getString(name)
                background = surface(palette.surfaceContainerLow, 16f)
                setPadding(dp(7), dp(7), dp(7), dp(7))
                setOnClickListener { onClick() }
                layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginStart = dp(6) }
            }

        private fun section(title: Int) {
            content.addView(
                text(context.getString(title), 14f, palette.onSurface, bold = true).apply {
                    setPadding(dp(2), dp(15), 0, dp(8))
                }
            )
        }

        private fun row() =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

        /** The panel's short names: a chip has no room for "Battery saver". */
        private fun profileName(profile: Profile): String =
            context.getString(
                when (profile) {
                    Profile.PERFORMANCE -> R.string.overlay_profile_performance
                    Profile.BALANCED -> R.string.overlay_profile_balanced
                    Profile.BATTERY -> R.string.overlay_profile_battery
                }
            )

        private fun label(app: String) =
            runCatching { pm.getApplicationLabel(pm.getApplicationInfo(app, 0)).toString() }
                .getOrDefault(app)
    }

    private class Tile(
        val icon: Int,
        val name: Int,
        val active: Boolean,
        val onClick: () -> Unit,
    )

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

    private fun clearHistory() {
        fpsCount = 0
        fpsNext = 0
        fps = 0f
        handle?.health = -1f
    }

    private fun recordFps(value: Float) {
        if (value <= 0f) return
        fpsHistory[fpsNext] = value
        fpsNext = (fpsNext + 1) % HISTORY_SIZE
        if (fpsCount < HISTORY_SIZE) fpsCount++
    }

    /** The history oldest first; a copy, since the buffer keeps moving. */
    private fun historyInOrder(): FloatArray {
        if (fpsCount < HISTORY_SIZE) return fpsHistory.copyOf(fpsCount)
        val ordered = FloatArray(HISTORY_SIZE)
        for (i in 0 until HISTORY_SIZE) ordered[i] = fpsHistory[(fpsNext + i) % HISTORY_SIZE]
        return ordered
    }

    private fun addFpsCounter() {
        if (fpsView != null) return
        val capsule =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = glass(palette.surfaceContainer)
                setPadding(dp(12), dp(6), dp(14), dp(7))
            }
        capsule.addView(
            text(context.getString(R.string.overlay_fps), 11f, palette.onSurfaceVariant)
                .apply { setPadding(0, 0, dp(8), 0) }
        )
        val value = text(DASH, 15f, palette.primary, bold = true, tabular = true)
        capsule.addView(value)
        val params =
            overlayParams(WRAP_CONTENT, WRAP_CONTENT, touchable = false).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(8)
            }
        if (add(capsule, params)) {
            fpsView = capsule
            fpsValue = value
        }
    }

    private fun removeFpsCounter() {
        fpsView?.let { remove(it) }
        fpsView = null
        fpsValue = null
    }

    private fun onFps(value: Float) {
        fps = value
        recordFps(value)
        GameMetrics.onFps(value)
        GameMetrics.targetHz = targetHz
        val sampled = snapshot
        session.note(
            fps = value,
            cpuLoad = sampled?.cpuLoad,
            gpuLoad = sampled?.gpu?.load,
            cpuMhz = sampled?.clusters?.mapNotNull { it.curKhz }?.maxOrNull(),
            gpuMhz = sampled?.gpu?.curHz,
            cpuTemp = sampled?.temps?.cpu,
            boardTemp = tools.boardTemperature(),
            battery = tools.battery()?.first ?: 0,
        )
        tools.battery()?.let { (level, _) -> GameMetrics.recordBattery(level) }
        GameMetrics.noteClusterCap(
            sampled?.clusters?.mapNotNull { it.maxKhz }?.minOrNull(),
            sampled?.clusters?.mapNotNull { it.hwMaxKhz }?.minOrNull(),
        )
        val health = (value / targetHz).coerceIn(0f, 1f)
        handle?.health = health
        fpsValue?.text = value.roundToInt().toString()
        fpsValue?.setTextColor(palette.frameColor(health))
    }

    /** Shows the frame rate counter or the monitor, whichever is on, over the current game. */
    private fun updateCounters() {
        val showMonitor = game != null && prefs.monitorHud
        val showFps = game != null && prefs.fpsCounter && !showMonitor
        if (showFps) addFpsCounter() else removeFpsCounter()
        if (showMonitor) addMonitor() else removeMonitor()
        updateFpsTracking()
        updateSampling()
    }

    /**
     * Frame rate reports run while the handle, the panel or a readout needs them: the handle's meter
     * is part of the overlay now, and the callback fires once a second.
     */
    private fun updateFpsTracking() {
        val wanted =
            if (game != null &&
                (handle != null || panel != null || fpsView != null || hud != null ||
                    monitorView != null))
                taskId
            else -1
        if (wanted == fpsTask) return
        if (fpsTask != -1) runCatching { windowManager.unregisterTaskFpsCallback(fpsCallback) }
        fpsTask = -1
        fps = 0f
        handle?.health = -1f
        if (wanted != -1) {
            try {
                windowManager.registerTaskFpsCallback(wanted, Runnable::run, fpsCallback)
                fpsTask = wanted
            } catch (e: RuntimeException) {
                Log.e(TAG, "Cannot follow the frame rate of task $wanted", e)
            }
        }
    }

    // System monitor

    private fun addMonitor() {
        if (monitorView != null) return
        val card =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = glass(palette.surfaceContainer)
                setPadding(dp(12), dp(10), dp(14), dp(11))
            }
        val rows = ArrayList<MonitorRow>(MONITOR_LABELS.size)
        MONITOR_LABELS.forEach { name ->
            val line =
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
            line.addView(
                text(name, 11f, palette.onSurfaceVariant),
                LinearLayout.LayoutParams(dp(30), WRAP_CONTENT),
            )
            val value = text(DASH, 11.5f, palette.onSurface, tabular = true).apply { maxLines = 1 }
            line.addView(value, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            card.addView(
                line,
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    if (rows.isNotEmpty()) topMargin = dp(3)
                },
            )
            rows.add(MonitorRow(value))
        }
        val params =
            overlayParams(WRAP_CONTENT, WRAP_CONTENT, touchable = false).apply {
                // Away from the edge handle, under the status bar area
                gravity = Gravity.TOP or if (prefs.handleRight) Gravity.LEFT else Gravity.RIGHT
                x = dp(8)
                y = dp(28)
            }
        if (add(card, params)) {
            monitorView = card
            monitorRows = rows
            renderMonitor()
        }
    }

    private fun removeMonitor() {
        monitorView?.let { remove(it) }
        monitorView = null
        monitorRows = emptyList()
    }

    /** Monitor reads run once a second while the monitor or the panel shows them. */
    private fun updateSampling() {
        val wanted = game != null && (monitorView != null || panel != null)
        if (wanted == sampling) return
        sampling = wanted
        main.removeCallbacks(sample)
        if (wanted) {
            main.post(sample)
        } else {
            snapshot = null
        }
    }

    private fun renderMonitor() {
        val rows = monitorRows
        if (rows.isEmpty()) return
        val s = snapshot
        rows[MONITOR_FPS].value.text = if (fps > 0f) fps.roundToInt().toString() else DASH
        rows[MONITOR_FPS].value.setTextColor(palette.frameColor((fps / targetHz).coerceIn(0f, 1f)))
        if (s == null) {
            for (index in MONITOR_CPU until rows.size) {
                rows[index].value.text = DASH
                rows[index].value.setTextColor(palette.onSurface)
            }
            return
        }
        // Every cluster's clock, slowest cluster first, in GHz
        val clocks = s.clusters.joinToString(" ") { c ->
            c.curKhz?.let { String.format(Locale.US, "%.2f", it / 1e6) } ?: DASH
        }
        rows[MONITOR_CPU].value.text = SystemMonitor.formatPercent(s.cpuLoad, DASH) + "  " + clocks
        rows[MONITOR_CPU].value.setTextColor(palette.loadColor(s.cpuLoad))
        rows[MONITOR_GPU].value.text =
            SystemMonitor.formatPercent(s.gpu.load, DASH) + "  " + SystemMonitor.formatHz(s.gpu.curHz, DASH)
        rows[MONITOR_GPU].value.setTextColor(palette.loadColor(s.gpu.load))
        rows[MONITOR_DDR].value.text = SystemMonitor.formatKhz(s.ddrKhz, DASH)
        rows[MONITOR_DDR].value.setTextColor(palette.onSurface)
        rows[MONITOR_RAM].value.text =
            s.memory?.let {
                SystemMonitor.formatBytes(it.usedBytes) + " / " + SystemMonitor.formatBytes(it.totalBytes)
            } ?: DASH
        rows[MONITOR_RAM].value.setTextColor(palette.onSurface)
        rows[MONITOR_TMP].value.text =
            "CPU " + degrees(s.temps.cpu, precise = false) + "  GPU " +
                degrees(s.temps.gpu, precise = false) + "  BAT " +
                degrees(s.battery.celsius, precise = false)
        rows[MONITOR_TMP].value.setTextColor(palette.temperatureColor(s.temps.cpu, BOARD_COOL, BOARD_HOT))
        rows[MONITOR_PWR].value.text =
            s.battery.watts?.let {
                String.format(Locale.getDefault(), "%.1f W", it) + if (s.battery.charging) " +" else ""
            } ?: DASH
        rows[MONITOR_PWR].value.setTextColor(palette.onSurface)
    }

    /** A reading in degrees, with the decimal the panel shows and the monitor leaves out. */
    private fun degrees(celsius: Float?, precise: Boolean): String =
        celsius?.let { String.format(Locale.getDefault(), if (precise) "%.1f°" else "%.0f°", it) } ?: DASH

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

    /**
     * The sheet's width in dp: a share of the display, kept between the two sizes the layout is
     * tuned for, so a narrow screen still leaves the game visible and a wide one does not stretch
     * the tiles past their labels.
     */
    private fun panelWidthDp(): Int {
        val widthDp = (screen().width() / density).roundToInt()
        return (widthDp * PANEL_WIDTH_FRACTION)
            .roundToInt()
            .coerceIn(PANEL_MIN_WIDTH_DP, PANEL_MAX_WIDTH_DP)
    }

    private fun panelRadius() = SHEET_RADIUS_DP

    /** Rounded on the inner edge only, since the other one sits against the display. */
    private fun innerCorners(): FloatArray {
        val radius = SHEET_RADIUS_DP * density
        return if (prefs.handleRight)
            floatArrayOf(radius, radius, 0f, 0f, 0f, 0f, radius, radius)
        else floatArrayOf(0f, 0f, radius, radius, radius, radius, 0f, 0f)
    }

    /** The scrim: a gradient that fades away from the sheet, so the game stays readable behind it. */
    private fun scrim(): GradientDrawable {
        val edge =
            if (prefs.handleRight) GradientDrawable.Orientation.RIGHT_LEFT
            else GradientDrawable.Orientation.LEFT_RIGHT
        return GradientDrawable(
                edge,
                intArrayOf(
                    palette.shaded(palette.surface, SCRIM_NEAR_ALPHA),
                    palette.shaded(palette.surface, 0x00),
                ),
            )
            .apply { shape = GradientDrawable.RECTANGLE }
    }

    /** The hero: the theme's primary container falling away into a higher surface tone. */
    private fun heroSurface() =
        GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(palette.primaryContainer, palette.surfaceContainerHigh),
            )
            .apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = HERO_RADIUS_DP * density
            }

    /** A tonal surface. M3 separates with tone rather than with an outline. */
    private fun surface(color: Int, radiusDp: Float, corners: FloatArray? = null) =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(color)
            if (corners != null) cornerRadii = corners else cornerRadius = radiusDp * density
        }

    /** A surface a game shows through: readouts must not hide what is underneath them. */
    private fun glass(color: Int) =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(palette.shaded(color, GLASS_ALPHA))
            cornerRadius = PILL_RADIUS_DP * density
        }

    private fun text(
        value: String,
        size: Float,
        color: Int,
        bold: Boolean = false,
        tabular: Boolean = false,
    ) =
        TextView(context).apply {
            text = value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            setTextColor(color)
            if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            // Tabular figures keep the numbers from shifting as they tick
            if (tabular) fontFeatureSettings = "tnum"
            includeFontPadding = false
        }

    /**
     * Lets a label shrink rather than be cut. A chip and a third-width tile both have less room than
     * a long word wants at the size the design asks for, a translated string is longer still, and a
     * user who raised the system font scale makes it longer again. The view must be given a width by
     * its parent before this takes effect.
     */
    private fun TextView.autoSize(minSp: Int, maxSp: Int) {
        setAutoSizeTextTypeUniformWithConfiguration(
            minSp,
            maxSp,
            1,
            TypedValue.COMPLEX_UNIT_SP,
        )
    }

    private class MonitorRow(val value: TextView)

    /** The frame rate over the last minute, drawn against the refresh rate the display runs at. */
    private class Sparkline(context: Context, private val palette: OverlayPalette) : View(context) {

        private val density = resources.displayMetrics.density
        private val stroke =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f * density
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                color = palette.onPrimaryContainer
            }
        private val area = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val baseline =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = max(1, (0.8f * density).roundToInt()).toFloat()
                color = palette.shaded(palette.onPrimaryContainer, 0x59)
            }
        private val line = Path()
        private val fill = Path()
        private var shader: Shader? = null
        private var values: FloatArray = FloatArray(0)
        private var target = DEFAULT_REFRESH_HZ

        fun update(samples: FloatArray, targetHz: Float) {
            values = samples
            target = targetHz
            invalidate()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            shader = null
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            // The window spans half the target to just over it: a drop from 120 to 96 is the point
            // of the graph, so it has to move the line, not flatten it against the ceiling
            val low = (target * 0.5f).coerceAtLeast(1f)
            val high = (target * 1.05f).coerceAtLeast(low + 1f)
            fun y(value: Float): Float {
                val fraction = ((value - low) / (high - low)).coerceIn(0f, 1f)
                return h - h * 0.04f - fraction * h * 0.92f
            }

            // The refresh rate the game is aiming at
            val baselineY = y(target)
            canvas.drawLine(0f, baselineY, w, baselineY, baseline)

            if (values.size < 2) return

            val step = w / (values.size - 1).toFloat()
            line.reset()
            fill.reset()
            values.forEachIndexed { index, value ->
                val x = index * step
                val frameY = y(value)
                if (index == 0) {
                    line.moveTo(x, frameY)
                    fill.moveTo(x, h)
                    fill.lineTo(x, frameY)
                } else {
                    line.lineTo(x, frameY)
                    fill.lineTo(x, frameY)
                }
            }
            fill.lineTo(w, h)
            fill.close()

            val gradient =
                shader
                    ?: LinearGradient(
                            0f,
                            0f,
                            0f,
                            h,
                            palette.shaded(palette.onPrimaryContainer, 0x4D),
                            palette.shaded(palette.onPrimaryContainer, 0x00),
                            Shader.TileMode.CLAMP,
                        )
                        .also { shader = it }
            area.shader = gradient
            canvas.drawPath(fill, area)
            canvas.drawPath(line, stroke)
        }
    }

    /**
     * The edge handle: a slim capsule whose inner bar is the live frame meter, so a glance at the
     * screen edge says whether the session holds its frame rate before the panel is opened. The dot
     * above it wears the theme accent, so the handle belongs to the panel it opens.
     */
    @SuppressLint("ViewConstructor")
    private class Beacon(context: Context) : View(context) {

        var palette: OverlayPalette = OverlayPalette.of(context)
            set(value) {
                field = value
                invalidate()
            }

        var onRight = false
            set(value) {
                field = value
                invalidate()
            }

        /** Fraction of the refresh target, or negative while unknown. */
        var health = -1f
            set(value) {
                if (field != value) {
                    field = value
                    invalidate()
                }
            }

        var onTap: () -> Unit = {}
        var onDoubleTap: () -> Unit = {}
        var onLongPress: () -> Unit = {}
        var onDrag: (Float, Float, Boolean) -> Unit = { _, _, _ -> }

        private val density = resources.displayMetrics.density
        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val meter = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val capsule = RectF()
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private val LONG_PRESS_MS = ViewConfiguration.getLongPressTimeout().toLong()
        private val DOUBLE_TAP_MS = 320L
        private var downX = 0f
        private var downY = 0f
        private var dragging = false
        private var downAt = 0L
        private var lastTapAt = 0L

        override fun onLayout(changed: Boolean, left: Int, top: Int, r: Int, bottom: Int) {
            super.onLayout(changed, left, top, r, bottom)
            // Keep the system back gesture from taking the handle's touches
            systemGestureExclusionRects = listOf(Rect(0, 0, width, height))
        }

        override fun onDraw(canvas: Canvas) {
            val barWidth = 6f * density
            val inset = 7f * density
            val left = if (onRight) width - inset - barWidth else inset
            val trackHeight = height * 0.52f
            val top = (height - trackHeight) / 2f
            capsule.set(left, top, left + barWidth, top + trackHeight)

            track.color = palette.surfaceContainerHighest
            canvas.drawRoundRect(capsule, barWidth, barWidth, track)

            if (health >= 0f) {
                val fraction = health.coerceIn(0f, 1f)
                if (fraction > 0.02f) {
                    meter.color = palette.frameColor(fraction)
                    val meterTop = capsule.bottom - capsule.height() * fraction
                    canvas.drawRoundRect(
                        RectF(capsule.left, meterTop, capsule.right, capsule.bottom),
                        barWidth,
                        barWidth,
                        meter,
                    )
                }
            }

            // The dot above the capsule says the meter is live, and wears the theme's accent
            dot.color = palette.primary
            canvas.drawCircle(capsule.centerX(), capsule.top - 8f * density, 2.5f * density, dot)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    downAt = SystemClock.uptimeMillis()
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging &&
                        (abs(event.rawY - downY) > slop || abs(event.rawX - downX) > slop * 3)
                    ) {
                        dragging = true
                    }
                    if (dragging) onDrag(event.rawX, event.rawY, false)
                }
                MotionEvent.ACTION_UP ->
                    if (dragging) {
                        onDrag(event.rawX, event.rawY, true)
                    } else {
                        val held = SystemClock.uptimeMillis() - downAt
                        val now = SystemClock.uptimeMillis()
                        when {
                            // A long press opens the panel directly, a tap raises the card
                            held >= LONG_PRESS_MS -> onLongPress()
                            now - lastTapAt <= DOUBLE_TAP_MS -> {
                                lastTapAt = 0L
                                onDoubleTap()
                            }
                            else -> {
                                lastTapAt = now
                                onTap()
                            }
                        }
                    }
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
        private const val HISTORY_SIZE = 60
        private const val DEFAULT_REFRESH_HZ = 120f

        private const val HANDLE_TOUCH_WIDTH = 26
        private const val HANDLE_HEIGHT = 104

        private const val HUD_CARD_WIDTH_DP = 208
        private const val HUD_CARD_RADIUS_DP = 24f
        private const val HUD_TILE_RADIUS_DP = 12f
        private const val HUD_ICON_DP = 20
        private const val HUD_BUTTON_DP = 24

        // The panel is tuned for these two widths; anything between is stretched from them
        private const val PANEL_MIN_WIDTH_DP = 288
        private const val PANEL_MAX_WIDTH_DP = 344
        private const val PANEL_WIDTH_FRACTION = 0.88f

        private const val APP_TILE_WIDTH = 58
        private const val APPS_PER_ROW = 5
        private const val TOOLS_PER_ROW = 3
        private const val TOOL_MIN_HEIGHT_DP = 76

        private const val SHEET_RADIUS_DP = 32f
        private const val HERO_RADIUS_DP = 24f
        private const val TILE_RADIUS_DP = 14f
        private const val PILL_RADIUS_DP = 20f
        private const val GLASS_ALPHA = 0xE6
        private const val SCRIM_NEAR_ALPHA = 0xD0

        /** Blocks inset into the hero share the theme ink, laid over the gradient as a scrim. */
        private const val MEDIA_BLOCK_TINT = 0x33000000

        private const val BOARD_COOL = 34f
        private const val BOARD_HOT = 52f

        private const val MONITOR_FPS = 0
        private const val MONITOR_CPU = 1
        private const val MONITOR_GPU = 2
        private const val MONITOR_DDR = 3
        private const val MONITOR_RAM = 4
        private const val MONITOR_TMP = 5
        private const val MONITOR_PWR = 6
        private val MONITOR_LABELS = listOf("FPS", "CPU", "GPU", "DDR", "RAM", "TMP", "PWR")

        private val HUD_STYLES =
            EnginePrefs.RESTING_HUD_STYLES.map { value ->
                value to
                    when (value) {
                        EnginePrefs.HUD_STRIP -> R.string.overlay_hud_strip
                        EnginePrefs.HUD_OFF -> R.string.overlay_hud_off
                        else -> R.string.overlay_hud_beacon
                    }
            }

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
