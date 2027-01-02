/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.overlay

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Insets
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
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
import android.provider.Settings
import android.text.TextUtils
import android.text.format.DateFormat
import android.util.Log
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.fakhrads.zeroengine.thermal.ThermalPolicy
import com.fakhrads.zeroengine.thermal.ThermalScenario
import com.fakhrads.zeroengine.ui.kprofilesLabel
import com.fakhrads.zeroengine.ui.thermalLabel
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.danmaku.DanmakuListenerService
import android.content.Intent
import com.fakhrads.zeroengine.capture.CaptureActivity
import com.fakhrads.zeroengine.capture.RecorderEngine
import com.fakhrads.zeroengine.capture.ReplayEngine
import com.fakhrads.zeroengine.engine.GameTuning
import com.fakhrads.zeroengine.metrics.GameMetrics
import com.fakhrads.zeroengine.session.SessionReportActivity
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.floating.FloatingTask
import com.fakhrads.zeroengine.floating.FloatingWindows
import com.fakhrads.zeroengine.games.FrameGeneration
import com.fakhrads.zeroengine.games.FrameGenerationRun
import com.fakhrads.zeroengine.games.GameModes
import com.fakhrads.zeroengine.games.GameRegistry
import com.fakhrads.zeroengine.games.Profile
import com.fakhrads.zeroengine.monitor.SystemMonitor
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The overlay over a game: the edge handle, the game panel it opens, the optional frame rate counter
 * and the optional system monitor. The handle is the one thing that rests over a game, and it is
 * shaped like the navigation gesture so it reads as part of the screen rather than as a widget.
 * Everything here runs on the main thread, except the monitor's reads. [context] is a window context
 * for application overlays.
 *
 * The panel wears the same clothes as the app: Material 3 shapes, tonal surfaces instead of
 * outlines, sentence case labels, and the dark roles of the system's dynamic colour, so it follows
 * the wallpaper the way the rest of the ROM does. Telemetry keeps a thermal ramp of its own, and the
 * handle's meter reports frame health at a glance, so a healthy session still wears the theme accent
 * and only a struggling one leaves the palette.
 */
class GameOverlay(
    private val context: Context,
    private val prefs: EnginePrefs,
    private val registry: GameRegistry,
    private val tools: GameTools,
    private val floating: FloatingWindows,
    private val tuning: GameTuning,
) {
    /** The frame generation tile was tapped; the engine passes it on to the game. */
    var onFramesPaused: () -> Unit = {}

    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density

    /** Resolved when a game starts, so a new wallpaper or custom overlay theme is picked up. */
    private var palette = OverlayPalette.of(context, prefs.overlayTheme)

    private var game: String? = null
    private var taskId = -1

    private var panel: View? = null
    private var panelViews: PanelViews? = null
    // Where the panel was scrolled to. Rebuilding the sheet for a tile reset the list to the top,
    // which read as the panel jumping away under the finger.
    private var panelScrollY = 0
    private var animateOpen = false
    private var fpsView: View? = null
    private var fpsValue: TextView? = null
    private var monitorView: View? = null
    private var monitorRows: List<MonitorRow> = emptyList()

    private val crosshairOverlay = CrosshairOverlay(context)
    private val afkOverlay = AfkBlackoutOverlay(context)
    private val pingMonitor = PingMonitor()

    // The edge handle: a slim capsule shaped like the navigation gesture, resting where the thumb
    // already is. A tap opens the panel; a drag parks it wherever it was dropped.
    private var handle: Beacon? = null
    private var handleParams: WindowManager.LayoutParams? = null

    // The handle, the monitor and the panel are placed from the screen size of the moment they
    // are added. A game that turns to landscape after its task came to the front left a handle
    // parked low in portrait below the bottom of the landscape screen, out of reach.
    private val displays = context.getSystemService(DisplayManager::class.java)
    private var placedRotation = -1
    private val displayListener =
        object : DisplayManager.DisplayListener {
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) onRotationMaybeChanged()
            }

            override fun onDisplayAdded(displayId: Int) {}

            override fun onDisplayRemoved(displayId: Int) {}
        }

    // The quick rail: the first level a tap on the handle opens, next to the handle
    private var rail: View? = null
    private var railFps: TextView? = null
    private val railTiles = mutableListOf<TileView>()
    // The rail's full screen root, which also holds the name bubble of a long press
    private var railRoot: FrameLayout? = null
    private var railBubble: View? = null
    private val hideRailBubble = Runnable {
        railBubble?.let { railRoot?.removeView(it) }
        railBubble = null
    }

    // The panel owns the music views while it is open.
    private var musicViews: MusicViews? = null

    private val mediaSessions by lazy {
        runCatching { context.getSystemService(MediaSessionManager::class.java) }.getOrNull()
    }
    private var mediaController: MediaController? = null
    private var mediaListening = false

    private var fps = 0f
    // What the counter last drew, and when; see onFps
    private var shownFps = -1
    private var shownFpsAt = 0L

    // The last minute of frames, so the panel can show the shape of the session, not only a number
    private val fpsHistory = FloatArray(HISTORY_SIZE)
    private var fpsCount = 0
    private var fpsNext = 0

    /** The frame rate target of the game in front, which the engine works out for each game. */
    private val targetHz: Float
        get() = GameMetrics.targetHz

    // The monitor reads sysfs and /proc off the main thread; only one read is in flight
    private val monitor by lazy { SystemMonitor(context) }
    private val worker by lazy { Handler(HandlerThread("ZeroEngineMonitor").apply { start() }.looper) }
    // Also read by the engine thread, for the session's samples
    @Volatile private var snapshot: SystemMonitor.Snapshot? = null
    private var sampling = false
    private var reading = false

    private val tick =
        object : Runnable {
            override fun run() {
                panelViews?.let(::updateStats)
                panelViews?.let(::refreshTiles)
                if (!mediaListening && prefs.musicPlayer) startMedia()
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
                        }
                    }
                }
                main.postDelayed(this, TICK_MS)
            }
        }

    /**
     * Redraws the monitor after its opacity was changed in the app.
     *
     * The panel is not touched: only the monitor has an adjustable surface, and rebuilding the
     * panel would close it under the user's finger while they are still dragging the slider.
     */
    fun syncMonitorOpacity() {
        if (monitorView != null) {
            removeMonitor()
            addMonitor()
        }
    }

    /** Rebuilds the active overlay surfaces when the user changes theme, corner shape, or opacity. */
    fun syncOverlayStyle() {
        palette = OverlayPalette.of(context, prefs.overlayTheme)
        handle?.palette = palette
        if (panel != null) reopen()
        if (rail != null) {
            closeRail()
            openRail()
        }
        if (fpsView != null) {
            removeFpsCounter()
            addFpsCounter()
        }
        if (monitorView != null) {
            removeMonitor()
            addMonitor()
        }
    }

    fun show(pkg: String, task: Int) {
        if (game == pkg && taskId == task && panel != null) return
        if (game != pkg) {
            clearHistory()
            syncPalette()
        }
        game = pkg
        taskId = task
        syncHandle()
        syncVisualFilter(pkg)
        syncCrosshair(pkg)
        updateCounters()
        if (prefs.musicPlayer) startMedia()
    }

    private fun syncVisualFilter(pkg: String?) {
        val value = if (pkg != null) {
            val mode = prefs.visualFilter(pkg)
            if (mode > 0) "$pkg=$mode" else ""
        } else {
            ""
        }
        runCatching {
            Settings.System.putString(context.contentResolver, "zeroone_game_visual_filter", value)
        }
    }

    private fun syncCrosshair(pkg: String?) {
        val style = if (pkg != null) prefs.crosshairStyle(pkg) else -1
        if (pkg != null && style >= 0) {
            crosshairOverlay.show(
                style = style,
                colorIndex = prefs.crosshairColor(pkg),
                sizePreset = prefs.crosshairSize(pkg),
            )
        } else {
            crosshairOverlay.hide()
        }
    }

    /**
     * Opens the panel from outside the overlay, for the Quick Settings tile.
     *
     * Returns false when there is no game in front, because the panel is a panel *for a game*: it
     * has no meaning on the home screen.
     */
    fun openPanelFromTile(): Boolean {
        if (game == null) return false
        if (panel == null) openPanelFresh()
        return true
    }

    /** Puts the edge handle up while a game is in front, and takes it down when one is not. */
    private fun syncHandle() {
        if (game != null) {
            if (handle == null) addHandle()
        } else {
            removeHandle()
        }
    }

    private fun removeHandle() {
        handle?.let { remove(it) }
        handle = null
        handleParams = null
        runCatching { displays?.unregisterDisplayListener(displayListener) }
        placedRotation = -1
    }

    private fun currentRotation(): Int = context.display?.rotation ?: -1

    /** Puts what is showing back on the screen after the game turned it. */
    private fun onRotationMaybeChanged() {
        val rotation = currentRotation()
        if (rotation == placedRotation) return
        placedRotation = rotation
        val view = handle ?: return
        handleParams?.let { params ->
            params.y = handleTop(prefs.handleY)
            runCatching { windowManager.updateViewLayout(view, params) }
        }
        if (monitorView != null) {
            removeMonitor()
            addMonitor()
        }
        if (rail != null) {
            closeRail()
            openRail()
        }
        // The panel's card and dock were measured for the old orientation
        if (panel != null) {
            closePanel()
            openPanel()
        }
        syncCrosshair(game)
    }

    fun hide() {
        removeHandle()
        closeRail()
        closePanel()
        stopMedia()
        removeFpsCounter()
        removeMonitor()
        crosshairOverlay.hide()
        afkOverlay.hide()
        pingMonitor.stop()
        syncVisualFilter(null)
        game = null
        taskId = -1
        clearHistory()
        updateSampling()
    }

    /** Picks up a new wallpaper theme or overlay theme, rebuilding only the windows that are already showing. */
    private fun syncPalette() {
        val fresh = OverlayPalette.of(context, prefs.overlayTheme)
        if (fresh.themeId == palette.themeId && fresh.primary == palette.primary && fresh.surface == palette.surface) return
        palette = fresh
        handle?.palette = fresh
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




    private fun toast(res: Int) {
        runCatching { Toast.makeText(context, res, Toast.LENGTH_SHORT).show() }
    }


    // Compact HUD











    /** The app's own name, for anything that has to name the game it is talking about. */
    private fun appLabel(pkg: String): String =
        runCatching {
                context.packageManager.getApplicationLabel(
                    context.packageManager.getApplicationInfo(pkg, 0)
                )
                .toString()
            }
            .getOrDefault(pkg)

    // Music

    private var watchedSessions: List<MediaController> = emptyList()

    private val sessionWatchCallback =
        object : MediaController.Callback() {
            override fun onPlaybackStateChanged(state: PlaybackState?) {
                bindMedia(pickSession(watchedSessions))
            }

            override fun onMetadataChanged(metadata: MediaMetadata?) {
                bindMedia(pickSession(watchedSessions))
            }

            override fun onSessionDestroyed() {
                bindMedia(pickSession(watchedSessions))
            }
        }

    private val mediaCallback =
        object : MediaController.Callback() {
            override fun onPlaybackStateChanged(state: PlaybackState?) {
                updateMusic()
            }

            override fun onMetadataChanged(metadata: MediaMetadata?) {
                updateMusic()
            }

            override fun onSessionDestroyed() {
                mediaController?.unregisterCallback(this)
                mediaController = null
                updateMusic()
            }
        }

    private val mediaListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            main.post { watchSessions(controllers) }
        }

    private fun watchSessions(controllers: List<MediaController>?) {
        watchedSessions.forEach { runCatching { it.unregisterCallback(sessionWatchCallback) } }
        val next = controllers.orEmpty()
        watchedSessions = next
        next.forEach { runCatching { it.registerCallback(sessionWatchCallback, main) } }
        bindMedia(pickSession(next))
    }

    /**
     * The session to follow, or null when there is nothing worth showing.
     *
     * Whatever is playing wins. With nothing playing, the session already on the card stays while
     * it is merely paused, so Pause does not make the card vanish with the play button on it; after
     * that, the most recent paused session that actually has a track. A session that is stopped, or
     * has no title (an idle browser tab, a call), is never followed.
     */
    private fun pickSession(controllers: List<MediaController>?): MediaController? {
        val list = controllers.orEmpty()
        list.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }?.let { return it }
        val current = mediaController?.sessionToken
        list.firstOrNull { it.sessionToken == current && isPaused(it) }?.let { return it }
        return list.firstOrNull { isPaused(it) }
    }

    private fun isPaused(controller: MediaController): Boolean =
        controller.playbackState?.state == PlaybackState.STATE_PAUSED &&
            !controller.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).isNullOrBlank()

    /**
     * Sessions are read through the notification listener ZeroEngine already runs, which is the only
     * route an app holds without MEDIA_CONTENT_CONTROL. Watching every active session via callback
     * catches paused players resuming playback immediately without 1 Hz Binder polling.
     */
    private fun startMedia() {
        if (mediaListening) return
        val manager = mediaSessions ?: return
        val component = ComponentName(context, DanmakuListenerService::class.java)
        try {
            manager.addOnActiveSessionsChangedListener(mediaListener, component)
            mediaListening = true
            watchSessions(manager.getActiveSessions(component))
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
        watchedSessions.forEach { runCatching { it.unregisterCallback(sessionWatchCallback) } }
        watchedSessions = emptyList()
        mediaController?.unregisterCallback(mediaCallback)
        mediaController = null
        musicViews = null
    }

    private fun bindMedia(controller: MediaController?) {
        if (controller?.sessionToken == mediaController?.sessionToken) {
            updateMusic()
            return
        }
        mediaController?.unregisterCallback(mediaCallback)
        mediaController = controller
        controller?.registerCallback(mediaCallback, main)
        updateMusic()
    }

    private fun togglePlayback() {
        val controls = mediaController?.transportControls ?: return
        if (mediaController?.playbackState?.state == PlaybackState.STATE_PLAYING) {
            controls.pause()
        } else {
            controls.play()
        }
    }

    /**
     * Writes the current track into the music card, when the panel is open.
     *
     * The card shows for a session that is playing or paused, and hides for anything else: a
     * paused player is still something to press play on, a stopped one is not. The cover is the
     * track's own art, or the player's icon when the track has none, so the card is never blank.
     */
    private fun updateMusic() {
        val views = musicViews ?: return
        val controller = mediaController
        val state = controller?.playbackState
        if (
            controller == null ||
                state == null ||
                (state.state != PlaybackState.STATE_PLAYING &&
                    state.state != PlaybackState.STATE_PAUSED)
        ) {
            views.card.visibility = View.GONE
            return
        }
        views.card.visibility = View.VISIBLE
        val playing = state.state == PlaybackState.STATE_PLAYING
        val metadata = controller.metadata
        val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
        val artist =
            metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM)
        views.title.text = title ?: ""
        views.artist.text = artist ?: ""
        views.artist.visibility = if (artist.isNullOrBlank()) View.GONE else View.VISIBLE

        val art: Bitmap? =
            metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        val coverKey: Any = art ?: controller.packageName
        if (views.coverKey != coverKey) {
            views.coverKey = coverKey
            if (art != null) {
                views.cover.setImageBitmap(art)
            } else {
                views.cover.setImageDrawable(
                    runCatching { context.packageManager.getApplicationIcon(controller.packageName) }
                        .getOrNull()
                )
            }
        }

        val duration = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val timed = duration > 0
        views.progress.visibility = if (timed) View.VISIBLE else View.GONE
        views.times.visibility = if (timed) View.VISIBLE else View.GONE
        if (timed) {
            // The position is only reported when it changes, so a playing track is carried forward
            val elapsed =
                if (playing) {
                    ((SystemClock.elapsedRealtime() - state.lastPositionUpdateTime) *
                            state.playbackSpeed)
                        .toLong()
                } else 0L
            val position = (state.position + elapsed).coerceIn(0L, duration)
            views.progress.fraction = position.toFloat() / duration
            views.position.text = timeText(position)
            views.duration.text = timeText(duration)
        }

        views.playPause.setImageResource(
            if (playing) R.drawable.ic_overlay_pause else R.drawable.ic_overlay_play
        )
        views.playPause.contentDescription =
            context.getString(if (playing) R.string.overlay_music_pause else R.string.overlay_music_play)
    }

    private fun timeText(millis: Long): String {
        val seconds = millis / 1000
        return String.format(Locale.getDefault(), "%d:%02d", seconds / 60, seconds % 60)
    }

    // Panel

    private fun togglePanel() {
        closeRail()
        if (panel != null) closePanel() else openPanelFresh()
    }

    private fun addHandle() {
        // Read before the size, so a turn in between is still seen by the listener
        val rotation = currentRotation()
        val view =
            Beacon(context).apply {
                palette = this@GameOverlay.palette
                onRight = prefs.handleRight
                onTap = { if (prefs.quickRail) toggleRail() else togglePanel() }
                onDoubleTap = {
                    handle?.visibility = View.INVISIBLE
                    main.postDelayed({ tools.takeScreenshot() }, SCREENSHOT_DELAY_MS)
                    main.postDelayed({ handle?.visibility = View.VISIBLE }, SCREENSHOT_DELAY_MS + 1500)
                }
                onLongPress = { togglePanel() }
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
            placedRotation = rotation
            runCatching { displays?.registerDisplayListener(displayListener, main) }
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

    private fun openPanel() {
        val pkg = game ?: return
        val views = PanelBuilder(pkg).build()
        val params = overlayParams(MATCH_PARENT, MATCH_PARENT, touchable = true)
        if (!add(views.root, params)) return
        panel = views.root
        panelViews = views
        if (panelScrollY > 0) {
            // Before the first frame, once the content is laid out: a post ran a frame late (the
            // panel showed at the top for a moment) and could run before the content had a height
            // to scroll in
            val scroll = views.scroll
            val y = panelScrollY
            scroll.viewTreeObserver.addOnPreDrawListener(
                object : ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        scroll.viewTreeObserver.removeOnPreDrawListener(this)
                        scroll.scrollTo(0, y)
                        return true
                    }
                }
            )
        }
        if (animateOpen) {
            // Only when the user opened it. A tile rebuilds the panel, and replaying this on every
            // tap would read as the panel flickering.
            animateOpen = false
            views.root.alpha = 0f
            views.root.translationX = dp(24).toFloat() * if (prefs.handleRight) 1 else -1
            views.root.animate().alpha(1f).translationX(0f).setDuration(OPEN_MS).start()
        }
        updateStats(views)
        updateSampling()
        main.post(tick)
    }

    private fun closePanel() {
        closeRail()
        panelViews?.scroll?.let { panelScrollY = it.scrollY }
        main.removeCallbacks(tick)
        panel?.let { remove(it) }
        panel = null
        panelViews = null
        // The panel is the owner of the music views now. Leaving the reference behind would make
        // updateMusic write into a detached view and, worse, keep it alive.
        musicViews = null
        updateSampling()
    }

    /** The panel is being opened by the user, not rebuilt under them: start at the top. */
    private fun openPanelFresh() {
        panelScrollY = 0
        animateOpen = true
        openPanel()
    }

    private class PanelViews(
        val root: View,
        val scroll: ScrollView,
        val clock: TextView,
        val fps: TextView,
        val min: TextView,
        val spark: Sparkline,
        val battery: TextView,
        val board: TextView,
        val cpuTemp: TextView,
        val cpuLoad: TextView,
        val cpuClock: TextView,
        val cpuBar: LoadBar,
        val gpuLoad: TextView,
        val gpuClock: TextView,
        val gpuBar: LoadBar,
        val batteryLevel: TextView,
        val batteryBar: LoadBar,
        val power: TextView,
        val tiles: List<TileView>,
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
        val cpuBar: LoadBar,
        val gpuLoad: TextView,
        val gpuClock: TextView,
        val gpuBar: LoadBar,
    )

    private class PowerRow(val level: TextView, val bar: LoadBar, val power: TextView)

    /** A tool tile as built: [shown] is what it draws now, [tappedAt] when a tap last flipped it. */
    private class TileView(
        val tile: Tile,
        val container: LinearLayout,
        val icon: ImageView,
        val label: TextView,
        /** A circle in the quick rail: no fill while off, the primary container while on. */
        val round: Boolean = false,
    ) {
        var shown = false
        var tappedAt = 0L
    }


    /** The music card's views; [coverKey] is what the cover shows now, so it is only set on change. */
    private class MusicViews(
        val card: View,
        val cover: ImageView,
        val title: TextView,
        val artist: TextView,
        val progress: Progress,
        val times: View,
        val position: TextView,
        val duration: TextView,
        val playPause: ImageView,
    ) {
        var coverKey: Any? = null
    }

    private fun updateStats(views: PanelViews) {
        views.clock.text = DateFormat.getTimeFormat(context).format(Date())

        val samples = historyInOrder()
        views.fps.text = if (fps > 0f) fps.roundToInt().toString() else DASH
        views.spark.update(samples, targetHz)
        views.min.text =
            samples.minOrNull()?.let { context.getString(R.string.overlay_minimum, it.roundToInt()) }
                ?: DASH

        // The battery's own temperature, since that is what a hot phone is judged by; its level
        // and the power it moves are in the row under the loads
        val battery = tools.battery()
        val batteryTemp = battery?.second
        views.battery.text = degrees(batteryTemp, precise = true)
        views.battery.setTextColor(palette.temperatureColor(batteryTemp, BATTERY_COOL, BATTERY_HOT))
        views.batteryLevel.text = battery?.let { (level, _) -> "$level%" } ?: DASH
        views.batteryBar.update((battery?.first ?: 0) / 100f, palette.primary)
        val board = tools.boardTemperature()
        views.board.text = degrees(board, precise = true)
        views.board.setTextColor(palette.temperatureColor(board, BOARD_COOL, BOARD_HOT))

        val s = snapshot
        val cpuTemp = s?.temps?.cpu
        views.cpuTemp.text = degrees(cpuTemp, precise = true)
        views.cpuTemp.setTextColor(palette.temperatureColor(cpuTemp, BOARD_COOL, BOARD_HOT))

        val watts = s?.battery?.watts
        views.power.text =
            if (watts == null || watts < POWER_MIN_W) DASH
            else String.format(Locale.getDefault(), "%s%.1f W", if (s?.battery?.charging == true) "+" else "\u2212", watts)

        val cpuLoadColor = palette.loadColor(s?.cpuLoad)
        views.cpuLoad.text = SystemMonitor.formatPercent(s?.cpuLoad, DASH)
        views.cpuLoad.setTextColor(cpuLoadColor)
        views.cpuBar.update((s?.cpuLoad ?: 0f) / 100f, cpuLoadColor)
        // The fastest cluster's clock: the one the game is most likely waiting on
        val cpuKhz = s?.clusters?.mapNotNull { it.curKhz }?.maxOrNull()
        views.cpuClock.text = cpuKhz?.let { SystemMonitor.formatKhz(it, DASH) } ?: DASH

        val gpuLoadColor = palette.loadColor(s?.gpu?.load)
        views.gpuLoad.text = SystemMonitor.formatPercent(s?.gpu?.load, DASH)
        views.gpuLoad.setTextColor(gpuLoadColor)
        views.gpuBar.update((s?.gpu?.load ?: 0f) / 100f, gpuLoadColor)
        views.gpuClock.text = s?.gpu?.curHz?.let { SystemMonitor.formatHz(it, DASH) } ?: DASH
    }


    /** An app in the picker, with its label and icon looked up off the main thread. */
    private class PickerApp(val pkg: String, val label: String, val icon: Drawable?)

    private inner class PanelBuilder(private val pkg: String) {

        private val pm = context.packageManager
        // The picker's latest request for the app list; an older answer is dropped
        private var appsRequest = 0

        // Header, hero and loads are the status side; profile, music, tools and windows are the
        // controls. Two panes when the display is wide enough, one column otherwise.
        private lateinit var cardColumn: LinearLayout
        private lateinit var status: LinearLayout
        private lateinit var content: LinearLayout
        private lateinit var controlsScroll: ScrollView
        // The live readouts' column in two panes; the app picker takes its room
        private var statusPane: View? = null
        private lateinit var root: FrameLayout
        private var dockView: View? = null
        private var twoPane = false
        private val tileViews = mutableListOf<TileView>()

        // Where the card and the dock sit, worked out once per build
        private var edge = 0
        private var marginTop = 0
        private var marginBottom = 0

        private val side get() = if (prefs.handleRight) Gravity.RIGHT else Gravity.LEFT

        fun build(): PanelViews {
            val bounds = screen()
            val cutout = cutoutInsets()
            twoPane =
                bounds.width() > bounds.height() &&
                    bounds.width() / density >= TWO_PANE_MIN_SCREEN_DP
            edge = dp(EDGE_MARGIN_DP) + if (prefs.handleRight) cutout.right else cutout.left
            marginTop = max(dp(EDGE_MARGIN_DP), cutout.top)
            marginBottom = max(dp(EDGE_MARGIN_DP), cutout.bottom)

            // No scrim: the game stays as bright as it was. A tap anywhere outside the card closes.
            root = FrameLayout(context).apply { setOnClickListener { closePanel() } }

            status =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, 0, 0, dp(4))
                }
            content =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, 0, 0, dp(8))
                }
            cardColumn =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(14), dp(14), dp(14), dp(14))
                }

            val clock = buildHeader()
            val hero = buildHero()
            val loads = buildLoads()
            val power = buildPower()
            addProfiles()
            addHud()
            addAudio()
            addVisualFilter()
            addCrosshairAndAfk()
            addMusic()
            addTools()
            addOpenWindows()

            controlsScroll = scroller()
            if (twoPane) {
                controlsScroll.addView(content, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                val body =
                    LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        isBaselineAligned = false
                    }
                val statusScroll =
                    scroller().apply { addView(status, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
                statusPane = statusScroll
                body.addView(statusScroll, LinearLayout.LayoutParams(dp(STATUS_PANE_DP), WRAP_CONTENT))
                body.addView(
                    controlsScroll,
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(12) },
                )
                cardColumn.addView(
                    body,
                    LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) },
                )
            } else {
                val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                column.addView(status)
                column.addView(content)
                controlsScroll.addView(column, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                cardColumn.addView(controlsScroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            }

            val card =
                FrameLayout(context).apply {
                    background =
                        surface(
                            color = palette.shaded(palette.surface, panelAlpha()),
                            radiusDp = shapeRadius(CARD_RADIUS_DP),
                            strokeColor = palette.shaded(palette.primary, 0x38),
                        )
                    clipToOutline = true
                    elevation = dp(CARD_ELEVATION_DP).toFloat()
                    // Taps on the card must not reach the root
                    isClickable = true
                }
            val cardHeight = if (twoPane) WRAP_CONTENT else MATCH_PARENT
            card.addView(cardColumn, FrameLayout.LayoutParams(MATCH_PARENT, cardHeight))
            root.addView(
                card,
                FrameLayout.LayoutParams(cardWidth(), cardHeight).apply {
                    gravity = Gravity.CENTER_VERTICAL or side
                    topMargin = marginTop
                    bottomMargin = marginBottom
                    setSideMargin(this, edge + dp(DOCK_WIDTH_DP) + dp(DOCK_GAP_DP))
                },
            )
            addDock()

            return PanelViews(
                root = root,
                scroll = controlsScroll,
                clock = clock,
                fps = hero.fps,
                min = hero.min,
                spark = hero.spark,
                battery = hero.battery,
                board = hero.board,
                cpuTemp = hero.cpuTemp,
                cpuLoad = loads.cpuLoad,
                cpuClock = loads.cpuClock,
                cpuBar = loads.cpuBar,
                gpuLoad = loads.gpuLoad,
                gpuClock = loads.gpuClock,
                gpuBar = loads.gpuBar,
                batteryLevel = power.level,
                batteryBar = power.bar,
                power = power.power,
                tiles = tileViews,
            )
        }

        /**
         * A scroll view that never grows past [scrollCap]. Inside a card that wraps its content, the
         * tools used to be laid out at full height and then cut off by the screen with nothing to
         * scroll; with the cap the extra rows scroll.
         */
        private fun scroller() =
            CappedScrollView(context, scrollCap()).apply {
                isVerticalScrollBarEnabled = true
                isScrollbarFadingEnabled = true
                scrollBarSize = dp(2)
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                // The last row used to end at the card's edge as if cut off; this fades what is
                // still below (and above, once scrolled), and draws nothing when it all fits
                isVerticalFadingEdgeEnabled = true
                setFadingEdgeLength(dp(FADE_EDGE_DP))
            }

        // What is left of the screen for the controls once the card's margins, its padding and the
        // header above them are taken off
        private fun scrollCap(): Int =
            screen().height() - marginTop - marginBottom - dp(2 * CARD_PADDING_DP + HEADER_RESERVE_DP)

        private fun setSideMargin(params: FrameLayout.LayoutParams, value: Int) {
            if (prefs.handleRight) params.rightMargin = value else params.leftMargin = value
        }

        /**
         * The card's width: two panes get their own width, one column keeps the width the layout was
         * tuned for. Either way it leaves room for the dock and the margins on a narrow display.
         */
        private fun cardWidth(): Int {
            val room = screen().width() - 2 * edge - dp(DOCK_WIDTH_DP) - dp(DOCK_GAP_DP)
            val wanted =
                if (twoPane) dp(CARD_TWO_PANE_DP)
                else
                    (screen().width() * PANEL_WIDTH_FRACTION)
                        .roundToInt()
                        .coerceIn(dp(PANEL_MIN_WIDTH_DP), dp(PANEL_MAX_WIDTH_DP))
            return min(wanted, room)
        }

        private fun buildHeader(): TextView {
            val header = row()
            header.addView(
                ImageView(context).apply {
                    setImageDrawable(runCatching { pm.getApplicationIcon(pkg) }.getOrNull())
                    background =
                        surface(
                            color = palette.surfaceContainerHigh,
                            radiusDp = shapeRadius(14f),
                            strokeColor = palette.shaded(palette.onSurface, 0x18),
                        )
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
                text(label(pkg), 19f, palette.onSurface, bold = true).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    // A long game name shrinks before it is cut
                    autoSize(14, 19)
                }
            )
            // Not the profile again, the chips below say it: what applies, which another setting
            // can change (a per-app thermal profile, Ultra Performance)
            val effective =
                ThermalPolicy.resolve(
                    global = prefs.thermalMode,
                    app = prefs.appThermalProfile(pkg),
                    profile = registry.profile(pkg) ?: Profile.DEFAULT,
                    kprofiles = prefs.kprofilesMode,
                    autoScenario = ThermalScenario.NORMAL,
                    interactive = true,
                    gameScenario = prefs.gameScenario(pkg),
                    gameKprofiles = prefs.gameKprofiles(pkg),
                )
            var summary =
                context.getString(
                    R.string.overlay_effective,
                    context.getString(thermalLabel(effective.mode)),
                    context.getString(kprofilesLabel(effective.kprofiles)),
                )
            when (effective.source) {
                ThermalPolicy.Source.OVERRIDE ->
                    summary += " \u00b7 " + context.getString(R.string.overlay_source_override)
                ThermalPolicy.Source.APP ->
                    summary += " \u00b7 " + context.getString(R.string.overlay_source_app)
                else -> {}
            }
            val badgeRow = row().apply { setPadding(0, dp(3), 0, 0) }
            val dot =
                View(context).apply {
                    background = oval(palette.primary)
                }
            badgeRow.addView(dot, LinearLayout.LayoutParams(dp(6), dp(6)).apply { marginEnd = dp(6) })
            badgeRow.addView(
                text(summary, 11.5f, palette.onSurfaceVariant).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    autoSize(9, 11)
                }
            )
            titles.addView(badgeRow)
            header.addView(titles, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

            val styleBtn =
                ImageView(context).apply {
                    setImageResource(R.drawable.ic_overlay_palette)
                    setColorFilter(palette.primary)
                    contentDescription = context.getString(R.string.overlay_style_button)
                    background =
                        surface(
                            color = palette.shaded(palette.primaryContainer, 0x80),
                            radiusDp = shapeRadius(12f),
                            strokeColor = palette.shaded(palette.primary, 0x4D),
                        )
                    setPadding(dp(7), dp(7), dp(7), dp(7))
                    setOnClickListener {
                        haptic()
                        showStyleCustomize()
                    }
                }
            header.addView(
                styleBtn,
                LinearLayout.LayoutParams(dp(32), dp(32)).apply {
                    marginStart = dp(8)
                    marginEnd = dp(10)
                },
            )

            val clockChip =
                text("", 11.5f, palette.onSurface, bold = true, tabular = true).apply {
                    background =
                        surface(
                            color = palette.surfaceContainerHigh,
                            radiusDp = shapeRadius(12f),
                            strokeColor = palette.shaded(palette.outlineVariant, 0x66),
                        )
                    setPadding(dp(10), dp(6), dp(10), dp(6))
                }
            header.addView(clockChip)
            cardColumn.addView(header)
            return clockChip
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
                    if (twoPane) setPadding(dp(12), dp(10), dp(12), dp(10))
                    else setPadding(dp(14), dp(13), dp(14), dp(13))
                    layoutParams =
                        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                            topMargin = if (twoPane) 0 else dp(12)
                        }
                }
            val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

            val top = row()
            val left = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            left.addView(
                text(context.getString(R.string.overlay_frames), 11.5f, palette.onPrimaryContainer, bold = true)
                    .apply { alpha = 0.88f }
            )
            val numberRow =
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.BOTTOM
                }
            val fps =
                text(DASH, if (twoPane) 34f else 40f, palette.onPrimaryContainer, bold = true, tabular = true)
            numberRow.addView(fps)
            numberRow.addView(
                text(context.getString(R.string.overlay_fps), 12.5f, palette.onPrimaryContainer, bold = true)
                    .apply {
                        alpha = 0.78f
                        setPadding(dp(6), 0, 0, dp(6))
                    }
            )
            left.addView(numberRow)
            top.addView(left, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            val min =
                text(DASH, 11f, palette.onPrimaryContainer, bold = true, tabular = true).apply {
                    background = surface(MEDIA_BLOCK_TINT, shapeRadius(10f))
                    setPadding(dp(8), dp(4), dp(8), dp(4))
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
                        LinearLayout.LayoutParams(MATCH_PARENT, dp(if (twoPane) 28 else 36)).apply {
                            topMargin = dp(6)
                            bottomMargin = dp(if (twoPane) 8 else 10)
                        }
                }
            body.addView(spark)

            val media = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            val battery = mediaBlock(media, R.string.overlay_battery, addGap = true)
            val board = mediaBlock(media, R.string.overlay_board, addGap = true)
            val cpuTemp = mediaBlock(media, R.string.overlay_cpu, addGap = false)
            body.addView(media)

            card.addView(body, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            status.addView(card)
            return Hero(fps, min, spark, battery, board, cpuTemp)
        }

        private fun mediaBlock(parent: LinearLayout, name: Int, addGap: Boolean): TextView {
            val block =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    background =
                        surface(
                            color = MEDIA_BLOCK_TINT,
                            radiusDp = shapeRadius(12f),
                            strokeColor = palette.shaded(palette.onPrimaryContainer, 0x22),
                        )
                    if (twoPane) setPadding(dp(8), dp(6), dp(8), dp(7))
                    else setPadding(dp(9), dp(8), dp(9), dp(8))
                }
            block.addView(
                text(context.getString(name), if (twoPane) 10f else 11f, palette.onPrimaryContainer)
                    .apply {
                        alpha = 0.8f
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    }
            )
            val value =
                text(DASH, if (twoPane) 14.5f else 16.5f, palette.onPrimaryContainer, bold = true, tabular = true)
                    .apply {
                        // The widest reading is "47.3°": keep it on one line, never wrapped mid number
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(0, dp(2), 0, 0)
                        if (twoPane) autoSize(11, 15)
                    }
            block.addView(value)
            parent.addView(
                block,
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    if (addGap) marginEnd = dp(if (twoPane) 6 else 8)
                },
            )
            return value
        }

        private fun buildLoads(): Loads {
            val loads = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            val cpu = loadBlock(loads, R.string.overlay_cpu, addGap = true)
            val gpu = loadBlock(loads, R.string.overlay_gpu, addGap = false)
            status.addView(
                loads,
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(7) },
            )
            return Loads(cpu.first, cpu.second, cpu.third, gpu.first, gpu.second, gpu.third)
        }

        /** The battery's level, and the power it moves: plus while it charges, minus while it gives. */
        private fun buildPower(): PowerRow {
            val block =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    background =
                        surface(
                            color = palette.surfaceContainerLow,
                            radiusDp = shapeRadius(14f),
                            strokeColor = palette.shaded(palette.outlineVariant, 0x55),
                        )
                    if (twoPane) setPadding(dp(10), dp(7), dp(10), dp(8))
                    else setPadding(dp(13), dp(10), dp(13), dp(11))
                }
            val topRow = row()
            val left = row()
            val level =
                text(DASH, if (twoPane) 15.5f else 18f, palette.onSurface, bold = true, tabular = true)
                    .apply { maxLines = 1 }
            left.addView(level)
            left.addView(
                text(context.getString(R.string.overlay_battery), 11f, palette.onSurfaceVariant)
                    .apply { setPadding(dp(6), 0, 0, 0) }
            )
            topRow.addView(left, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            val power =
                text(DASH, if (twoPane) 13.5f else 15.5f, palette.primary, bold = true, tabular = true)
                    .apply { maxLines = 1 }
            topRow.addView(power)
            block.addView(topRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

            val bar = LoadBar(context, palette).apply { update(0f, palette.primary) }
            block.addView(
                bar,
                LinearLayout.LayoutParams(MATCH_PARENT, dp(4)).apply { topMargin = dp(6) },
            )
            status.addView(
                block,
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(7) },
            )
            return PowerRow(level, bar, power)
        }

        private fun loadBlock(
            parent: LinearLayout,
            name: Int,
            addGap: Boolean,
        ): Triple<TextView, TextView, LoadBar> {
            val block =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    background =
                        surface(
                            color = palette.surfaceContainerLow,
                            radiusDp = shapeRadius(14f),
                            strokeColor = palette.shaded(palette.outlineVariant, 0x55),
                        )
                    if (twoPane) setPadding(dp(10), dp(8), dp(10), dp(8))
                    else setPadding(dp(12), dp(10), dp(12), dp(10))
                }
            val head = row()
            head.addView(
                text(context.getString(name), 11f, palette.onSurfaceVariant, bold = true),
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
            )
            val value =
                text(DASH, if (twoPane) 15.5f else 18f, palette.onSurface, bold = true, tabular = true)
                    .apply { maxLines = 1 }
            head.addView(value)
            block.addView(head, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

            val detail =
                text(DASH, 11f, palette.onSurfaceVariant, tabular = true).apply {
                    // Single line with autoSize so CPU and GPU cards always have identical height
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    autoSize(9, 11)
                    setPadding(0, dp(3), 0, 0)
                }
            block.addView(detail, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

            val bar = LoadBar(context, palette)
            block.addView(
                bar,
                LinearLayout.LayoutParams(MATCH_PARENT, dp(4)).apply { topMargin = dp(6) },
            )
            parent.addView(
                block,
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    if (addGap) marginEnd = dp(if (twoPane) 6 else 8)
                },
            )
            return Triple(value, detail, bar)
        }

        private fun addProfiles() {
            // In two panes the control stands at the top of its column, its names are the title
            if (!twoPane) section(R.string.profile_title)
            val current = registry.profile(pkg) ?: Profile.DEFAULT
            content.addView(
                segmented(
                    labels = Profile.entries.map(::profileName),
                    selected = Profile.entries.indexOf(current),
                    prominent = true,
                ) { index ->
                    registry.put(pkg, Profile.entries[index])
                    reopen()
                }
            )
            if (current == Profile.BATTERY) {
                content.addView(
                    text(
                            context.getString(R.string.overlay_battery_cap, GameModes.BATTERY_FPS),
                            11f,
                            palette.onSurfaceVariant,
                        )
                        .apply { setPadding(dp(2), dp(6), 0, 0) }
                )
            }
        }

        /**
         * The readout over the game, as one choice with its state in sight: off, the frame rate
         * counter or the system monitor. They were two look-alike tiles in the tool grid that
         * switched each other off without saying so, and the HUD was easy to lose among them.
         */
        private fun addHud() {
            caption(R.string.overlay_hud)
            val selected = prefs.hudModeFor(pkg)
            content.addView(
                segmented(
                    listOf(
                        context.getString(R.string.overlay_hud_off),
                        context.getString(R.string.overlay_hud_fps),
                        context.getString(R.string.overlay_monitor),
                    ),
                    selected,
                ) { index ->
                    prefs.setHudModeFor(pkg, index)
                    updateCounters()
                    reopen()
                }
            )
        }

        /** The game's audio preset by name, instead of a tile that only said whether one was on. */
        private fun addAudio() {
            caption(R.string.overlay_audio)
            val presets = EnginePrefs.AUDIO_PRESETS
            val current = presets.indexOf(prefs.audioPreset(pkg)).coerceAtLeast(0)
            content.addView(
                segmented(presets.map { context.getString(audioName(it)) }, current) { index ->
                    val preset = presets[index]
                    // The engine applies it through GameTuning, which also drops it on leaving
                    prefs.setAudioPreset(pkg, preset)
                    reopen()
                }
            )
        }

        private fun audioName(preset: String): Int =
            when (preset) {
                EnginePrefs.AUDIO_BASS -> R.string.audio_bass
                EnginePrefs.AUDIO_VOCAL -> R.string.audio_vocal
                EnginePrefs.AUDIO_FOOTSTEPS -> R.string.audio_footsteps
                EnginePrefs.AUDIO_FLAT -> R.string.audio_flat
                else -> R.string.audio_off
            }

        private fun addVisualFilter() {
            caption(R.string.overlay_visual_filter)
            val current = prefs.visualFilter(pkg)
            content.addView(
                segmented(
                    listOf(
                        context.getString(R.string.overlay_vfilter_off),
                        context.getString(R.string.overlay_vfilter_shadow),
                        context.getString(R.string.overlay_vfilter_vivid),
                        context.getString(R.string.overlay_vfilter_night),
                    ),
                    current,
                ) { index ->
                    prefs.setVisualFilter(pkg, index)
                    syncVisualFilter(pkg)
                    reopen()
                }
            )
        }

        private fun addCrosshairAndAfk() {
            caption(R.string.overlay_crosshair)
            val style = prefs.crosshairStyle(pkg)
            // 0=Off, 1=Dot, 2=Cross, 3=Ring, 4=Chevron
            val styleIndex = (style + 1).coerceIn(0, 4)
            content.addView(
                segmented(
                    listOf(
                        context.getString(R.string.audio_off),
                        context.getString(R.string.overlay_xhair_dot),
                        context.getString(R.string.overlay_xhair_cross),
                        context.getString(R.string.overlay_xhair_ring),
                        context.getString(R.string.overlay_xhair_chevron),
                    ),
                    styleIndex,
                ) { idx ->
                    val nextStyle = idx - 1
                    prefs.setCrosshairStyle(pkg, nextStyle)
                    syncCrosshair(pkg)
                    reopen()
                }
            )
            if (style >= 0) {
                val colorRow = segmented(
                    listOf(
                        context.getString(R.string.overlay_xhair_cyan),
                        context.getString(R.string.overlay_xhair_green),
                        context.getString(R.string.overlay_xhair_red),
                        context.getString(R.string.overlay_xhair_yellow),
                        context.getString(R.string.overlay_xhair_white),
                    ),
                    prefs.crosshairColor(pkg),
                ) { colorIdx ->
                    prefs.setCrosshairColor(pkg, colorIdx)
                    syncCrosshair(pkg)
                    reopen()
                }
                content.addView(
                    colorRow,
                    LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) },
                )
            }

            // 1-tap AFK OLED Blackout & Touch Lock button (when enabled in Panel settings)
            if (prefs.afkBlackoutEnabled) {
                val afkBtn = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    background = surface(
                        color = palette.secondaryContainer,
                        radiusDp = shapeRadius(PILL_RADIUS_DP),
                        strokeColor = palette.shaded(palette.primary, 0x55),
                    )
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    setOnClickListener {
                        haptic(HapticFeedbackConstants.CONFIRM)
                        closePanel()
                        afkOverlay.updateFps(fps)
                        afkOverlay.show()
                    }
                }
                afkBtn.addView(
                    text(context.getString(R.string.overlay_afk_button), 12f, palette.onSecondaryContainer, bold = true),
                )
                content.addView(
                    afkBtn,
                    LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) },
                )
            }
        }

        /** A row of choices in a pill, the chosen one filled: the panel's segmented button. */
        private fun segmented(
            labels: List<String>,
            selected: Int,
            icons: List<Int>? = null,
            prominent: Boolean = false,
            onSelect: (Int) -> Unit,
        ): LinearLayout {
            val barRadius = shapeRadius(PILL_RADIUS_DP)
            val bar =
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    background =
                        surface(
                            color = palette.surfaceContainerLow,
                            radiusDp = barRadius,
                            strokeColor = palette.shaded(palette.outlineVariant, 0x55),
                        )
                    setPadding(dp(3), dp(3), dp(3), dp(3))
                }
            labels.forEachIndexed { index, name ->
                val chosen = index == selected
                val fillColor = if (prominent) palette.primaryContainer else palette.secondaryContainer
                val textColor =
                    when {
                        chosen && prominent -> palette.onPrimaryContainer
                        chosen -> palette.onSecondaryContainer
                        else -> palette.onSurfaceVariant
                    }
                val strokeColor =
                    when {
                        chosen && prominent -> palette.shaded(palette.primary, 0x80)
                        chosen -> palette.shaded(palette.onSecondaryContainer, 0x33)
                        else -> 0
                    }
                val chip =
                    LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER
                        if (chosen) {
                            background = surface(fillColor, shapeRadius(PILL_RADIUS_DP - 3f), strokeColor = strokeColor)
                        }
                        val vPad = dp(if (prominent) 8 else 7)
                        setPadding(dp(5), vPad, dp(5), vPad)
                        isSelected = chosen
                        contentDescription = name
                        setOnClickListener {
                            if (!chosen) {
                                haptic(HapticFeedbackConstants.CLOCK_TICK)
                                onSelect(index)
                            }
                        }
                    }
                if (icons != null && index < icons.size) {
                    val iconView =
                        ImageView(context).apply {
                            setImageResource(icons[index])
                            setColorFilter(if (chosen) palette.primary else palette.onSurfaceVariant)
                        }
                    chip.addView(
                        iconView,
                        LinearLayout.LayoutParams(dp(13), dp(13)).apply { marginEnd = dp(4) },
                    )
                }
                val labelView =
                    text(
                            name,
                            if (prominent) 11.5f else 12f,
                            textColor,
                            bold = chosen,
                        )
                        .apply {
                            gravity = Gravity.CENTER
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            autoSize(9, 12)
                        }
                chip.addView(
                    labelView,
                    LinearLayout.LayoutParams(
                        if (icons != null) WRAP_CONTENT else MATCH_PARENT,
                        WRAP_CONTENT,
                    ),
                )
                bar.addView(
                    chip,
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                        if (index != labels.lastIndex) marginEnd = dp(3)
                    },
                )
            }
            return bar
        }

        /** The small name over a segmented control: lighter than a section title. */
        private fun caption(title: Int) {
            content.addView(
                text(context.getString(title), 11.5f, palette.onSurfaceVariant, bold = true).apply {
                    setPadding(dp(2), dp(9), 0, dp(5))
                }
            )
        }

        /**
         * The player, in the controls.
         *
         * Cover, title and artist, a progress bar with the time, and the transport. Tapping the
         * cover or the title opens the player in a floating window, over the game. The card is
         * built whenever the setting is on and keeps itself out of sight until a session is
         * playing or paused, so music that starts while the panel is open appears without a rebuild.
         */
        private fun addMusic() {
            if (!prefs.musicPlayer) return
            val card =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    background =
                        surface(
                            color = palette.surfaceContainerHigh,
                            radiusDp = shapeRadius(MUSIC_RADIUS_DP),
                            strokeColor = palette.shaded(palette.outlineVariant, 0x66),
                        )
                    setPadding(dp(12), dp(12), dp(12), dp(8))
                    visibility = View.GONE
                }
            val top = row()
            val cover =
                ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = surface(palette.surfaceContainerLow, shapeRadius(14f))
                    clipToOutline = true
                    setOnClickListener {
                        haptic()
                        openPlayer()
                    }
                }
            top.addView(
                cover,
                LinearLayout.LayoutParams(dp(MUSIC_COVER_DP), dp(MUSIC_COVER_DP)).apply { marginEnd = dp(12) },
            )
            val texts =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_VERTICAL
                    setOnClickListener {
                        haptic()
                        openPlayer()
                    }
                }
            val title =
                text("", 14f, palette.onSurface, bold = true).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
            val artist =
                text("", 11.5f, palette.onSurfaceVariant).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(2), 0, 0)
                }
            texts.addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            texts.addView(artist, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            top.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            card.addView(top, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

            val progress = Progress(context, palette)
            card.addView(
                progress,
                LinearLayout.LayoutParams(MATCH_PARENT, dp(4)).apply { topMargin = dp(12) },
            )
            val times = row()
            val position = text("0:00", 10f, palette.onSurfaceVariant, tabular = true)
            val duration = text("0:00", 10f, palette.onSurfaceVariant, tabular = true)
            times.addView(position)
            times.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            times.addView(duration)
            card.addView(
                times,
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(5) },
            )

            val transport = row().apply { gravity = Gravity.CENTER }
            transport.addView(
                musicButton(R.drawable.ic_overlay_previous, R.string.overlay_music_previous) {
                    mediaController?.transportControls?.skipToPrevious()
                },
                LinearLayout.LayoutParams(dp(40), dp(40)),
            )
            val playPause =
                ImageView(context).apply {
                    setImageResource(R.drawable.ic_overlay_play)
                    setColorFilter(palette.onPrimaryContainer)
                    background =
                        surface(
                            color = palette.primaryContainer,
                            radiusDp = shapeRadius(24f),
                            strokeColor = palette.shaded(palette.primary, 0x80),
                        )
                    setPadding(dp(11), dp(11), dp(11), dp(11))
                    setOnClickListener {
                        haptic(HapticFeedbackConstants.CONFIRM)
                        togglePlayback()
                    }
                }
            transport.addView(
                playPause,
                LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                    marginStart = dp(14)
                    marginEnd = dp(14)
                },
            )
            transport.addView(
                musicButton(R.drawable.ic_overlay_next, R.string.overlay_music_next) {
                    mediaController?.transportControls?.skipToNext()
                },
                LinearLayout.LayoutParams(dp(40), dp(40)),
            )
            card.addView(
                transport,
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) },
            )

            content.addView(
                card,
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) },
            )
            // The panel owns these views now, so the live update path has to write to them.
            musicViews = MusicViews(card, cover, title, artist, progress, times, position, duration, playPause)
            updateMusic()
        }

        /** Opens the player that is on the card in a floating window, over the game. */
        private fun openPlayer() {
            val player = mediaController?.packageName ?: return
            closePanel()
            floating.open(player)
        }

        private fun musicButton(icon: Int, name: Int, onClick: () -> Unit) =
            ImageView(context).apply {
                setImageResource(icon)
                setColorFilter(palette.onSurface)
                contentDescription = context.getString(name)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                setOnClickListener {
                    haptic()
                    onClick()
                }
            }

        private fun addTools() {
            val all = toolTiles(pkg)
            listOf(
                    R.string.overlay_group_capture to ToolGroup.CAPTURE,
                    R.string.overlay_group_focus to ToolGroup.FOCUS,
                    R.string.overlay_group_game to ToolGroup.GAME,
                )
                .forEach { (title, group) ->
                    val tiles = all.filter { it.group == group }
                    if (tiles.isNotEmpty()) toolGrid(title, tiles)
                }
        }

        private fun toolGrid(title: Int, tiles: List<Tile>) {
            section(title)
            val perRow = if (twoPane) TOOLS_PER_ROW_WIDE else TOOLS_PER_ROW
            val gap = dp(if (twoPane) 6 else 7)
            val tileHeight = dp(if (twoPane) TOOL_MIN_HEIGHT_WIDE_DP else TOOL_MIN_HEIGHT_DP)
            tiles.chunked(perRow).forEachIndexed { lineIndex, line ->
                // Explicit height on the row and no negative horizontal margins so ScrollView
                // never collapses or drops touch events on the grid
                val lineRow =
                    row().apply {
                        weightSum = perRow.toFloat()
                    }
                line.forEachIndexed { colIndex, tile ->
                    tool(lineRow, tile, tileHeight, if (colIndex < line.lastIndex) gap else 0)
                }
                content.addView(
                    lineRow,
                    LinearLayout.LayoutParams(MATCH_PARENT, tileHeight).apply {
                        if (lineIndex > 0) topMargin = gap
                    },
                )
            }
        }

        private fun tool(parent: LinearLayout, tile: Tile, tileHeight: Int, endGap: Int) {
            val container =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    minimumHeight = tileHeight
                    if (twoPane) setPadding(dp(4), dp(8), dp(4), dp(7))
                    else setPadding(dp(7), dp(10), dp(7), dp(9))
                }
            val icon =
                ImageView(context).apply { setImageResource(tile.icon) }
            container.addView(icon, LinearLayout.LayoutParams(dp(20), dp(20)))
            val label =
                text(context.getString(tile.name), 10.5f, palette.onSurfaceVariant, bold = true).apply {
                    gravity = Gravity.CENTER
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    autoSize(if (twoPane) 8 else 9, 11)
                    setPadding(0, dp(5), 0, 0)
                }
            container.addView(label, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            container.contentDescription = context.getString(tile.name)
            val view = TileView(tile, container, icon, label)
            styleTile(view, tile.isActive())
            container.setOnClickListener {
                container.haptic(
                    when {
                        tile.action -> HapticFeedbackConstants.CONFIRM
                        view.shown -> HapticFeedbackConstants.TOGGLE_OFF
                        else -> HapticFeedbackConstants.TOGGLE_ON
                    }
                )
                if (tile.optimistic) {
                    // The setting settles a moment after the tap; the tile does not wait for it
                    styleTile(view, !view.shown)
                    view.tappedAt = SystemClock.uptimeMillis()
                }
                tile.onClick()
                panelViews?.let(::refreshTiles)
            }
            tileViews += view
            parent.addView(
                container,
                LinearLayout.LayoutParams(0, tileHeight, 1f).apply {
                    if (endGap > 0) marginEnd = endGap
                },
            )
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
                    background = surface(palette.surfaceContainerLow, shapeRadius(10f))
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

        /**
         * In-game style customizer: lets the user switch accent color palettes, corner shape
         * presets, and panel solidity live over the game.
         */
        private fun showStyleCustomize() {
            statusPane?.visibility = View.GONE
            content.removeAllViews()
            controlsScroll.post { controlsScroll.scrollTo(0, 0) }

            val bar = row()
            bar.addView(
                text(context.getString(R.string.overlay_style_title), 15f, palette.onSurface, bold = true)
                    .apply { setPadding(dp(2), 0, 0, 0) },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
            )
            bar.addView(
                text(
                        context.getString(R.string.overlay_back),
                        12f,
                        palette.onSecondaryContainer,
                        bold = true,
                    )
                    .apply {
                        background =
                            surface(
                                color = palette.secondaryContainer,
                                radiusDp = shapeRadius(PILL_RADIUS_DP),
                                strokeColor = palette.shaded(palette.primary, 0x40),
                            )
                        setPadding(dp(12), dp(6), dp(12), dp(6))
                        setOnClickListener {
                            haptic()
                            closePanel()
                            panelScrollY = 0
                            openPanel()
                        }
                    }
            )
            content.addView(bar)

            // 1. Accent Palette Grid (3x2 cards with color swatches)
            caption(R.string.overlay_theme_title)
            val themes =
                listOf(
                    EnginePrefs.THEME_DYNAMIC to R.string.overlay_theme_dynamic,
                    EnginePrefs.THEME_CYBER to R.string.overlay_theme_cyber,
                    EnginePrefs.THEME_CRIMSON to R.string.overlay_theme_crimson,
                    EnginePrefs.THEME_EMERALD to R.string.overlay_theme_emerald,
                    EnginePrefs.THEME_VIOLET to R.string.overlay_theme_violet,
                    EnginePrefs.THEME_GOLD to R.string.overlay_theme_gold,
                )
            val curTheme = prefs.overlayTheme
            val gap = dp(8)
            themes.chunked(3).forEachIndexed { rowIdx, rowThemes ->
                val lineRow = row().apply { weightSum = 3f }
                rowThemes.forEachIndexed { colIdx, (id, labelRes) ->
                    val chosen = id == curTheme
                    val swatch = OverlayPalette.swatchColor(context, id)
                    val chip =
                        LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            background =
                                surface(
                                    color = if (chosen) palette.primaryContainer else palette.surfaceContainerLow,
                                    radiusDp = shapeRadius(14f),
                                    strokeColor = if (chosen) palette.primary else palette.shaded(palette.outlineVariant, 0x66),
                                )
                            setPadding(dp(10), dp(10), dp(10), dp(10))
                            setOnClickListener {
                                if (!chosen) {
                                    haptic(HapticFeedbackConstants.CLOCK_TICK)
                                    prefs.overlayTheme = id
                                    palette = OverlayPalette.of(context, id)
                                    handle?.palette = palette
                                    showStyleCustomize()
                                }
                            }
                        }
                    val dotView =
                        View(context).apply {
                            background =
                                GradientDrawable().apply {
                                    shape = GradientDrawable.OVAL
                                    setColor(swatch)
                                    setStroke(dp(1), 0x66FFFFFF)
                                }
                        }
                    chip.addView(dotView, LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(8) })
                    chip.addView(
                        text(
                                context.getString(labelRes),
                                12f,
                                if (chosen) palette.onPrimaryContainer else palette.onSurface,
                                bold = chosen,
                            )
                            .apply {
                                maxLines = 1
                                ellipsize = TextUtils.TruncateAt.END
                                autoSize(9, 12)
                            },
                        LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
                    )
                    lineRow.addView(
                        chip,
                        LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                            if (colIdx < rowThemes.lastIndex) marginEnd = gap
                        },
                    )
                }
                content.addView(
                    lineRow,
                    LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                        if (rowIdx > 0) topMargin = gap
                    },
                )
            }

            // 2. Corner Shape Preset
            caption(R.string.overlay_shape_title)
            val shapes =
                listOf(
                    EnginePrefs.SHAPE_ROUNDED to R.string.overlay_shape_rounded,
                    EnginePrefs.SHAPE_SHARP to R.string.overlay_shape_sharp,
                    EnginePrefs.SHAPE_PILL to R.string.overlay_shape_pill,
                )
            val curShapeIdx = shapes.indexOfFirst { it.first == prefs.overlayShape }.coerceAtLeast(0)
            content.addView(
                segmented(
                    labels = shapes.map { context.getString(it.second) },
                    selected = curShapeIdx,
                    prominent = true,
                ) { index ->
                    prefs.overlayShape = shapes[index].first
                    reopen()
                }
            )

            // 3. Panel Solidity / Opacity
            caption(R.string.overlay_opacity_title)
            val opacities = listOf(80, 88, 95, 100)
            val curOpacity = prefs.panelOpacity
            val curOpIdx = opacities.indices.minByOrNull { abs(opacities[it] - curOpacity) } ?: 2
            content.addView(
                segmented(
                    labels = opacities.map { "$it%" },
                    selected = curOpIdx,
                ) { index ->
                    prefs.panelOpacity = opacities[index]
                    reopen()
                }
            )
        }

        /** Replaces the controls with every app that can open in a window. */
        /**
         * The app picker, over the whole card: the pinned apps first, then every app by name. A
         * tap opens the app in a window over the game; the pin on each tile puts it on the dock or
         * takes it off, where a long press nobody could see used to be the only way.
         */
        private fun showAllApps() {
            // In two panes the readouts give their column to the grid
            statusPane?.visibility = View.GONE
            content.removeAllViews()
            controlsScroll.post { controlsScroll.scrollTo(0, 0) }
            val bar = row()
            bar.addView(
                text(context.getString(R.string.overlay_all_apps), 14f, palette.onSurface, bold = true)
                    .apply { setPadding(dp(2), 0, 0, 0) },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
            )
            bar.addView(
                text(
                        context.getString(R.string.overlay_back),
                        12f,
                        palette.onSecondaryContainer,
                        bold = true,
                    )
                    .apply {
                        background =
                            surface(
                                color = palette.secondaryContainer,
                                radiusDp = shapeRadius(PILL_RADIUS_DP),
                                strokeColor = palette.shaded(palette.primary, 0x40),
                            )
                        setPadding(dp(12), dp(6), dp(12), dp(6))
                        setOnClickListener {
                            haptic()
                            closePanel()
                            panelScrollY = 0
                            openPanel()
                        }
                    }
            )
            content.addView(bar)
            content.addView(
                text(context.getString(R.string.overlay_all_apps_hint), 11f, palette.onSurfaceVariant)
                    .apply { setPadding(0, dp(6), 0, dp(4)) }
            )
            // As many tiles as the card holds, now that the grid has its full width
            val usable = cardWidth() - dp(28)
            val perRow = (usable / dp(APP_TILE_WIDTH + 6)).coerceAtLeast(APPS_PER_ROW_WIDE)
            val pinned = pinnedApps()
            if (pinned.isNotEmpty()) {
                caption(R.string.overlay_pinned)
                appGrid(pinned.map { PickerApp(it, label(it), icon(it)) }, perRow, pinned.toSet())
            }
            caption(R.string.overlay_all_apps)
            // Every launchable app's label and icon is a package manager call each, a few hundred
            // milliseconds on the main thread over a game; they are looked up on the worker and the
            // grid is added when they are in, unless the picker was left or built again meanwhile
            val request = ++appsRequest
            val shown = content
            worker.post {
                val apps = floating.launchableApps().map { (app, name) -> PickerApp(app, name, icon(app)) }
                main.post {
                    if (request != appsRequest || !shown.isAttachedToWindow) return@post
                    appGrid(apps, perRow, pinned.toSet())
                }
            }
        }

        private fun appGrid(apps: List<PickerApp>, perRow: Int, pinned: Set<String>) {
            apps.chunked(perRow).forEach { line ->
                val lineRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                line.forEach { app -> lineRow.addView(pickerTile(app, app.pkg in pinned)) }
                content.addView(lineRow)
            }
        }

        private fun icon(app: String): Drawable? = runCatching { pm.getApplicationIcon(app) }.getOrNull()

        private fun pickerTile(entry: PickerApp, pinned: Boolean): View {
            val app = entry.pkg
            val name = entry.label
            val tile =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(dp(2), dp(6), dp(2), dp(6))
                    contentDescription = name
                    setOnClickListener {
                        haptic()
                        closePanel()
                        floating.open(app)
                    }
                }
            val iconBox = FrameLayout(context)
            iconBox.addView(
                ImageView(context).apply {
                    setImageDrawable(entry.icon)
                },
                FrameLayout.LayoutParams(dp(38), dp(38)).apply { gravity = Gravity.CENTER },
            )
            val pin =
                ImageView(context).apply {
                    setImageResource(if (pinned) R.drawable.ic_overlay_pin else R.drawable.ic_overlay_pin_off)
                    setColorFilter(if (pinned) palette.onPrimaryContainer else palette.onSurfaceVariant)
                    background =
                        surface(
                            color = if (pinned) palette.primaryContainer else palette.surfaceContainerHigh,
                            radiusDp = shapeRadius(10f),
                            strokeColor = if (pinned) palette.shaded(palette.primary, 0x80) else 0,
                        )
                    setPadding(dp(3), dp(3), dp(3), dp(3))
                    contentDescription =
                        context.getString(if (pinned) R.string.overlay_unpin else R.string.overlay_pin, name)
                    setOnClickListener {
                        haptic(
                            if (pinned) HapticFeedbackConstants.TOGGLE_OFF
                            else HapticFeedbackConstants.TOGGLE_ON
                        )
                        togglePin(app)
                        addDock()
                        showAllApps()
                    }
                }
            iconBox.addView(
                pin,
                FrameLayout.LayoutParams(dp(20), dp(20)).apply { gravity = Gravity.TOP or Gravity.END },
            )
            tile.addView(iconBox, LinearLayout.LayoutParams(dp(APP_TILE_WIDTH - 4), dp(44)))
            tile.addView(
                text(name, 10f, palette.onSurfaceVariant).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER
                },
                LinearLayout.LayoutParams(dp(APP_TILE_WIDTH - 4), WRAP_CONTENT).apply { topMargin = dp(4) },
            )
            tile.layoutParams = LinearLayout.LayoutParams(dp(APP_TILE_WIDTH + 6), WRAP_CONTENT)
            return tile
        }

        /**
         * The dock: the pinned apps in a capsule of their own, next to the card, like the strip
         * a game launcher keeps beside its panel. A tap opens the app in a window over the game,
         * a long press takes it off the dock, and the last button lists every app to pin from.
         * Built again whenever the pins change.
         */
        private fun addDock() {
            dockView?.let { root.removeView(it) }
            val tile = dp(DOCK_TILE_DP)
            val pad = dp(DOCK_PADDING_DP)
            val gap = dp(DOCK_TILE_GAP_DP)
            val pinned = pinnedApps()
            val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            pinned.forEach { app ->
                column.addView(
                    dockTile(app),
                    LinearLayout.LayoutParams(tile, tile).apply { bottomMargin = gap },
                )
            }
            val scroll =
                scroller().apply { addView(column, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
            val all =
                ImageView(context).apply {
                    setImageResource(R.drawable.ic_overlay_apps)
                    setColorFilter(palette.primary)
                    contentDescription = context.getString(R.string.overlay_all_apps)
                    background =
                        surface(
                            color = palette.surfaceContainerHigh,
                            radiusDp = shapeRadius(14f),
                            strokeColor = palette.shaded(palette.primary, 0x40),
                        )
                    setPadding(dp(9), dp(9), dp(9), dp(9))
                    setOnClickListener {
                        haptic()
                        showAllApps()
                    }
                }
            val dock =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    background =
                        surface(
                            color = palette.shaded(palette.surface, panelAlpha()),
                            radiusDp = shapeRadius(DOCK_RADIUS_DP),
                            strokeColor = palette.shaded(palette.primary, 0x38),
                        )
                    clipToOutline = true
                    elevation = dp(CARD_ELEVATION_DP).toFloat()
                    isClickable = true
                    setPadding(pad, pad, pad, pad)
                }
            dock.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            dock.addView(all, LinearLayout.LayoutParams(tile, tile))
            // Sized to what it holds, up to the height the margins leave
            val wanted = 2 * pad + pinned.size * (tile + gap) + tile
            val room = screen().height() - marginTop - marginBottom
            root.addView(
                dock,
                FrameLayout.LayoutParams(dp(DOCK_WIDTH_DP), min(wanted, room)).apply {
                    gravity = Gravity.CENTER_VERTICAL or side
                    topMargin = marginTop
                    bottomMargin = marginBottom
                    setSideMargin(this, edge)
                },
            )
            dockView = dock
        }

        private fun dockTile(app: String): View =
            ImageView(context).apply {
                setImageDrawable(runCatching { pm.getApplicationIcon(app) }.getOrNull())
                contentDescription = label(app)
                background =
                    surface(
                        color = palette.surfaceContainerLow,
                        radiusDp = shapeRadius(14f),
                        strokeColor = palette.shaded(palette.outlineVariant, 0x45),
                    )
                setPadding(dp(5), dp(5), dp(5), dp(5))
                setOnClickListener {
                    haptic()
                    closePanel()
                    floating.open(app)
                }
                setOnLongClickListener {
                    haptic(HapticFeedbackConstants.LONG_PRESS)
                    togglePin(app)
                    addDock()
                    true
                }
            }

        private fun smallButton(icon: Int, name: Int, onClick: () -> Unit) =
            ImageView(context).apply {
                setImageResource(icon)
                setColorFilter(palette.onSurfaceVariant)
                contentDescription = context.getString(name)
                background =
                    surface(
                        color = palette.surfaceContainerLow,
                        radiusDp = shapeRadius(16f),
                        strokeColor = palette.shaded(palette.outlineVariant, 0x45),
                    )
                setPadding(dp(7), dp(7), dp(7), dp(7))
                setOnClickListener {
                    haptic()
                    onClick()
                }
                layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginStart = dp(6) }
            }

        private fun section(title: Int) {
            content.addView(
                text(context.getString(title), 13.5f, palette.onSurface, bold = true).apply {
                    setPadding(dp(2), dp(12), 0, dp(6))
                }
            )
        }

        private fun row() =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isBaselineAligned = false
            }

        private fun label(app: String) =
            runCatching { pm.getApplicationLabel(pm.getApplicationInfo(app, 0)).toString() }
                .getOrDefault(app)
    }

    private class CappedScrollView(context: Context, private val cap: Int) : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val mode = View.MeasureSpec.getMode(heightMeasureSpec)
            val size = View.MeasureSpec.getSize(heightMeasureSpec)
            val limit = if (mode == View.MeasureSpec.UNSPECIFIED) cap else minOf(size, cap)
            val cappedMode =
                if (mode == View.MeasureSpec.EXACTLY) View.MeasureSpec.EXACTLY
                else View.MeasureSpec.AT_MOST
            super.onMeasure(
                widthMeasureSpec,
                View.MeasureSpec.makeMeasureSpec(limit, cappedMode),
            )
        }
    }

    /**
     * A tool: [isActive] is read whenever the tile is drawn, so the tile follows the setting
     * instead of the state it had when the panel was built. [optimistic] marks the ones whose
     * setting settles after the tap (Do not disturb, the locks): they show the tap at once.
     */
    private class Tile(
        val icon: Int,
        val name: Int,
        val isActive: () -> Boolean,
        val optimistic: Boolean = false,
        val group: ToolGroup = ToolGroup.GAME,
        /** A one-shot action: never "on", drawn with an outline instead of a fill. */
        val action: Boolean = false,
        val onClick: () -> Unit,
    )

    private enum class ToolGroup {
        CAPTURE,
        FOCUS,
        GAME,
    }

    private fun styleTile(view: TileView, active: Boolean) {
        view.shown = active
        if (view.round) {
            val on = active && !view.tile.action
            view.container.background = if (on) oval(palette.primaryContainer) else null
            view.icon.setColorFilter(if (on) palette.onPrimaryContainer else palette.onSurface)
            view.container.stateDescription =
                if (view.tile.action) null
                else context.getString(if (on) R.string.overlay_state_on else R.string.overlay_state_off)
            return
        }
        val radius = shapeRadius(TILE_RADIUS_DP)
        if (view.tile.action) {
            view.container.background =
                surface(
                    color = palette.blendWith(palette.surfaceContainerLow, palette.primaryContainer, 0.22f),
                    radiusDp = radius,
                    strokeColor = palette.shaded(palette.primary, 0x66),
                )
            view.icon.setColorFilter(palette.primary)
            view.label.setTextColor(palette.onSurface)
            view.container.stateDescription = null
            return
        }
        view.container.background =
            surface(
                color = if (active) palette.primaryContainer else palette.surfaceContainerLow,
                radiusDp = radius,
                strokeColor =
                    if (active) palette.shaded(palette.primary, 0xA6)
                    else palette.shaded(palette.outlineVariant, 0x55),
            )
        val iconTint = if (active) palette.primary else palette.onSurfaceVariant
        val textTint = if (active) palette.onPrimaryContainer else palette.onSurfaceVariant
        view.icon.setColorFilter(iconTint)
        view.label.setTextColor(textTint)
        view.container.stateDescription =
            context.getString(if (active) R.string.overlay_state_on else R.string.overlay_state_off)
    }

    /** Redraws the tiles from their settings; one a tap just flipped keeps what the tap showed. */
    private fun refreshTiles(views: PanelViews) = refreshTileViews(views.tiles)

    private fun refreshTileViews(tiles: List<TileView>) {
        val now = SystemClock.uptimeMillis()
        tiles.forEach { view ->
            if (now - view.tappedAt < TILE_SETTLE_MS) return@forEach
            val active = view.tile.isActive()
            if (active != view.shown) styleTile(view, active)
        }
    }

    /**
     * The tools, in three groups: capture, staying focused, and the game itself. One-shot
     * actions (screenshot, save clip, free memory, report) are drawn apart from the switches,
     * which fill when they are on. The HUD and the audio preset are segmented controls above.
     */
    private fun toolTiles(pkg: String): List<Tile> =
        listOfNotNull(
            // Only in a game it is on for: to see the difference, or to rest it for a fight
            if (!FrameGeneration.isOn(context, pkg)) null
            else Tile(R.drawable.ic_overlay_frames, R.string.overlay_frame_generation, { !FrameGenerationRun.paused }, group = ToolGroup.GAME) {
                FrameGenerationRun.paused = !FrameGenerationRun.paused
                onFramesPaused()
            },
            Tile(R.drawable.ic_overlay_screenshot, R.string.overlay_screenshot, { false }, group = ToolGroup.CAPTURE, action = true) {
                closePanel()
                handle?.visibility = View.INVISIBLE
                main.postDelayed({ tools.takeScreenshot() }, SCREENSHOT_DELAY_MS)
                main.postDelayed({ handle?.visibility = View.VISIBLE }, SCREENSHOT_DELAY_MS + 1500)
            },
            Tile(R.drawable.ic_overlay_record, R.string.overlay_record, { RecorderEngine.isRecording() }, group = ToolGroup.CAPTURE) {
                closePanel()
                if (RecorderEngine.isRecording()) {
                    // Stops the encoder and keeps the file; the toast says whether it was kept
                    RecorderEngine.stop { path ->
                        main.post {
                            toast(
                                if (path == null) R.string.overlay_record_failed
                                else R.string.overlay_record_saved
                            )
                        }
                    }
                } else {
                    CaptureActivity.record(context)
                }
            },
            // The buffer's own state, not a setting: a consent that was refused, or a projection
            // the system took back, leaves the tile off instead of claiming a buffer that is not
            // there. Stopping it leaves a recording alone.
            Tile(R.drawable.ic_overlay_replay, R.string.overlay_replay, { ReplayEngine.isRunning() }, group = ToolGroup.CAPTURE) {
                if (ReplayEngine.isRunning()) {
                    ReplayEngine.detach()
                } else {
                    closePanel()
                    CaptureActivity.replay(context)
                }
            },
            Tile(R.drawable.ic_overlay_clip, R.string.overlay_replay_save, { false }, group = ToolGroup.CAPTURE, action = true) {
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
            Tile(R.drawable.ic_overlay_dnd, R.string.overlay_dnd, { tools.dndOn }, optimistic = true, group = ToolGroup.FOCUS) {
                tools.setDnd(!tools.dndOn)
            },
            Tile(
                R.drawable.ic_overlay_danmaku,
                R.string.overlay_danmaku,
                { prefs.danmakuEnabled },
                optimistic = true,
                group = ToolGroup.FOCUS,
            ) {
                val newState = !prefs.danmakuEnabled
                com.fakhrads.zeroengine.danmaku.DanmakuManager.get()?.setDanmakuEnabled(newState)
            },
            Tile(
                R.drawable.ic_overlay_lock,
                R.string.overlay_lock_status_bar,
                { tools.statusBarLocked },
                optimistic = true,
                group = ToolGroup.FOCUS,
            ) {
                tools.setStatusBarLocked(!tools.statusBarLocked)
            },
            Tile(
                R.drawable.ic_overlay_lock_nav,
                R.string.overlay_lock_navigation,
                { tools.navigationLocked },
                optimistic = true,
                group = ToolGroup.FOCUS,
            ) {
                tools.setNavigationLocked(!tools.navigationLocked)
            },
            Tile(
                R.drawable.ic_overlay_lock,
                R.string.overlay_afk_tile,
                { afkOverlay.isShowing },
                group = ToolGroup.FOCUS,
                action = true,
            ) {
                closeRail()
                closePanel()
                afkOverlay.updateFps(fps)
                afkOverlay.show()
            },
            Tile(R.drawable.ic_overlay_touch, R.string.overlay_touch, { prefs.touchGameMode(pkg) }, group = ToolGroup.GAME) {
                prefs.setTouchGameMode(pkg, !prefs.touchGameMode(pkg))
            },
            Tile(
                R.drawable.ic_overlay_brightness,
                R.string.overlay_brightness,
                { tools.brightnessLocked },
                optimistic = true,
                group = ToolGroup.GAME,
            ) {
                tools.setBrightnessLocked(!tools.brightnessLocked)
            },
            Tile(R.drawable.ic_overlay_play, R.string.overlay_music, { prefs.musicPlayer }, group = ToolGroup.GAME) {
                prefs.musicPlayer = !prefs.musicPlayer
                if (prefs.musicPlayer) startMedia() else stopMedia()
                // The player card appears or goes, which only a rebuild lays out
                reopen()
            },
            Tile(R.drawable.ic_overlay_boost, R.string.overlay_boost, { false }, group = ToolGroup.GAME, action = true) {
                // A binder call per background package; on the main thread it stalled the panel,
                // and the game's frames with it
                worker.post {
                    tuning.freeMemory()
                    main.post { if (panel != null) reopen() }
                }
            },
            Tile(R.drawable.ic_overlay_report, R.string.overlay_report_title, { false }, group = ToolGroup.GAME, action = true) {
                closePanel()
                runCatching {
                    context.startActivity(
                        Intent(context, SessionReportActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            },
        )

    /** The panel's short names: a chip has no room for "Battery saver". */
    private fun profileName(profile: Profile): String =
        context.getString(
            when (profile) {
                Profile.HEAVY -> R.string.overlay_profile_heavy
                Profile.PERFORMANCE -> R.string.overlay_profile_performance
                Profile.BALANCED -> R.string.overlay_profile_balanced
                Profile.BATTERY -> R.string.overlay_profile_battery
            }
        )

    // Quick rail

    private fun toggleRail() {
        when {
            rail != null -> closeRail()
            panel != null -> closePanel()
            else -> openRail()
        }
    }

    private fun closeRail() {
        main.removeCallbacks(hideRailBubble)
        railBubble = null
        railRoot = null
        rail?.let { remove(it) }
        rail = null
        railFps = null
        railTiles.clear()
    }

    /**
     * The first level of the panel: a slim capsule beside the handle, one row of icons with what
     * a game needs in one tap, like the sidebar of Xiaomi's Game Turbo. From the handle inward:
     * the frame rate (a tap switches the HUD), the profile (a tap switches it), four tools, the
     * pinned apps and the way to the full panel. No labels: a long press names an item in a
     * bubble. Nothing scrolls, the game stays in sight, and a tap anywhere else closes it.
     *
     * It was a column of big rounded tiles with captions, where a profile name wrapped in two and
     * every tile wore a different colour.
     */
    private fun openRail() {
        val pkg = game ?: return
        val right = prefs.handleRight
        val side = if (right) Gravity.RIGHT else Gravity.LEFT
        val item = dp(RAIL_ITEM_DP)
        val gap = dp(RAIL_GAP_DP)
        val pad = dp(RAIL_PADDING_DP)
        val height = item + 2 * pad
        val margin = dp(EDGE_MARGIN_DP)
        val cutout = cutoutInsets()
        val bounds = screen()
        val sideMargin = dp(HANDLE_TOUCH_WIDTH) + if (right) cutout.right else cutout.left

        val root = FrameLayout(context).apply { setOnClickListener { closeRail() } }
        railRoot = root

        // The row's items in order from the handle; each with the width it takes in the row
        val fixed = mutableListOf<Pair<View, Int>>()
        fixed += railHud() to item
        fixed += railProfile(pkg) to item
        fixed += railDivider() to dp(1)
        val tiles = toolTiles(pkg)
            .filter { it.name != R.string.overlay_afk_tile || prefs.afkBlackoutEnabled }
            .associateBy { it.name }
        RAIL_TOOLS
            .mapNotNull { tiles[it] }
            .forEach { fixed += railTool(it) to item }
        val more =
            railIcon(R.drawable.ic_overlay_apps, R.string.overlay_more) {
                closeRail()
                openPanelFresh()
            }
        // On one line whatever the screen: the pinned apps give way first in a narrow portrait
        val room = bounds.width() - sideMargin - margin
        val fixedWidth = 2 * pad + fixed.sumOf { it.second + gap } + item
        var apps = pinnedApps().take(RAIL_APPS)
        // Each app takes its width and a gap, and the first one a divider with its gap as well
        while (apps.isNotEmpty() && fixedWidth + dp(1) + gap + apps.size * (dp(RAIL_APP_DP) + gap) > room) {
            apps = apps.dropLast(1)
        }
        val entries = fixed.toMutableList()
        if (apps.isNotEmpty()) {
            entries += railDivider() to dp(1)
            apps.forEach { entries += railApp(it) to dp(RAIL_APP_DP) }
        }
        entries += more to item

        val row =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background =
                    surface(palette.shaded(palette.surface, RAIL_ALPHA), RAIL_RADIUS_DP).apply {
                        setStroke(dp(1), palette.shaded(palette.onSurface, RAIL_STROKE_ALPHA))
                    }
                elevation = dp(CARD_ELEVATION_DP).toFloat()
                isClickable = true
                setPadding(pad, pad, pad, pad)
            }
        // With the handle on the right the row is mirrored, so the frame rate stays next to it
        val ordered = if (right) entries.reversed() else entries
        ordered.forEachIndexed { index, (view, width) ->
            val tall = if (width == dp(1)) dp(RAIL_DIVIDER_DP) else if (width == item) item else width
            row.addView(
                view,
                LinearLayout.LayoutParams(width, tall).apply { if (index > 0) marginStart = gap },
            )
        }

        // Centred on the handle, kept on the screen
        val handleCenter = handleTop(prefs.handleY) + dp(HANDLE_HEIGHT) / 2
        val top =
            (handleCenter - height / 2).coerceIn(margin, (bounds.height() - height - margin).coerceAtLeast(margin))
        root.addView(
            row,
            FrameLayout.LayoutParams(WRAP_CONTENT, height).apply {
                gravity = Gravity.TOP or side
                topMargin = top
                if (right) rightMargin = sideMargin else leftMargin = sideMargin
            },
        )
        if (!add(root, overlayParams(MATCH_PARENT, MATCH_PARENT, touchable = true))) return
        rail = root
        refreshTileViews(railTiles)

        // In from the handle's side with a fade, the items one after another along the row. Only
        // alpha and translation, so nothing is laid out again while it plays.
        row.alpha = 0f
        row.translationX = dp(RAIL_SLIDE_DP).toFloat() * if (right) 1 else -1
        row.animate().alpha(1f).translationX(0f).setDuration(RAIL_OPEN_MS).start()
        val count = row.childCount
        for (index in 0 until count) {
            val child = row.getChildAt(index)
            val step = if (right) count - 1 - index else index
            child.alpha = 0f
            child.animate().alpha(1f).setStartDelay(step * RAIL_STAGGER_MS).setDuration(RAIL_OPEN_MS).start()
        }
    }

    private fun hudMode(): Int = prefs.hudModeFor(game)

    private fun hudName(mode: Int): String =
        context.getString(
            when (mode) {
                2 -> R.string.overlay_monitor
                1 -> R.string.overlay_hud_fps
                else -> R.string.overlay_hud_off
            }
        )

    private fun oval(color: Int) =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }

    /**
     * The name of a rail item in a small pill above it, or below it with no room above, for a
     * moment. The rail itself has no labels.
     */
    private fun railBubble(anchor: View, name: String) {
        val root = railRoot ?: return
        railBubble?.let { root.removeView(it) }
        main.removeCallbacks(hideRailBubble)
        val bubble =
            text(name, 12f, palette.onSurface, bold = true).apply {
                maxLines = 1
                background = surface(palette.surfaceContainerHighest, PILL_RADIUS_DP)
                setPadding(dp(10), dp(5), dp(10), dp(5))
                elevation = dp(CARD_ELEVATION_DP).toFloat()
            }
        bubble.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val at = IntArray(2)
        val origin = IntArray(2)
        anchor.getLocationInWindow(at)
        root.getLocationInWindow(origin)
        val anchorLeft = at[0] - origin[0]
        val anchorTop = at[1] - origin[1]
        val margin = dp(EDGE_MARGIN_DP)
        val gapY = dp(8)
        val above = anchorTop - gapY - bubble.measuredHeight
        val top = if (above >= margin) above else anchorTop + anchor.height + gapY
        val left =
            (anchorLeft + anchor.width / 2 - bubble.measuredWidth / 2)
                .coerceIn(margin, (root.width - bubble.measuredWidth - margin).coerceAtLeast(margin))
        root.addView(
            bubble,
            FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                gravity = Gravity.TOP or Gravity.LEFT
                leftMargin = left
                topMargin = top
            },
        )
        railBubble = bubble
        main.postDelayed(hideRailBubble, RAIL_BUBBLE_MS)
    }

    /** A circle that names itself on a long press. */
    private fun View.namedOnLongPress(name: () -> String) {
        setOnLongClickListener {
            haptic(HapticFeedbackConstants.LONG_PRESS)
            railBubble(this, name())
            true
        }
    }

    /**
     * The live frame rate, and under it three dots for the HUD: off, FPS, monitor, the one in use
     * filled. A tap moves the HUD on, a long press opens the full panel.
     */
    private fun railHud(): View {
        val box =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }
        val value =
            text(if (fps > 0f) fps.roundToInt().toString() else DASH, 16f, palette.onSurface, bold = true, tabular = true)
                .apply {
                    gravity = Gravity.CENTER
                    maxLines = 1
                }
        if (fps > 0f) value.setTextColor(palette.frameColor((fps / targetHz).coerceIn(0f, 1f)))
        val dots =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
        val dotViews =
            List(3) { index ->
                View(context).also { dot ->
                    dots.addView(
                        dot,
                        LinearLayout.LayoutParams(dp(RAIL_DOT_DP), dp(RAIL_DOT_DP)).apply {
                            if (index > 0) marginStart = dp(3)
                        },
                    )
                }
            }
        fun show(mode: Int) {
            dotViews.forEachIndexed { index, dot ->
                dot.background =
                    oval(if (index == mode) palette.primary else palette.shaded(palette.onSurface, RAIL_DOT_OFF_ALPHA))
            }
            box.contentDescription = context.getString(R.string.overlay_hud) + ": " + hudName(mode)
        }
        show(hudMode())
        box.addView(value, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        box.addView(dots, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) })
        box.setOnClickListener {
            box.haptic(HapticFeedbackConstants.CLOCK_TICK)
            val next = (hudMode() + 1) % 3
            prefs.setHudModeFor(game, next)
            updateCounters()
            show(next)
            railBubble(box, hudName(next))
        }
        box.setOnLongClickListener {
            box.haptic(HapticFeedbackConstants.LONG_PRESS)
            closeRail()
            openPanelFresh()
            true
        }
        railFps = value
        shownFps = -1 // draw the current rate on the next reading
        shownFpsAt = 0L
        return box
    }

    private fun profileIcon(profile: Profile): Int =
        when (profile) {
            Profile.HEAVY -> R.drawable.ic_overlay_profile_heavy
            Profile.PERFORMANCE -> R.drawable.ic_overlay_profile_performance
            Profile.BALANCED -> R.drawable.ic_overlay_profile_balanced
            Profile.BATTERY -> R.drawable.ic_overlay_profile_battery
        }

    /** The game's profile as an icon on its own accent; a tap moves to the next and names it. */
    private fun railProfile(pkg: String): View {
        val button =
            LinearLayout(context).apply { gravity = Gravity.CENTER }
        val icon = ImageView(context)
        button.addView(icon, LinearLayout.LayoutParams(dp(RAIL_ICON_DP), dp(RAIL_ICON_DP)))
        fun show(profile: Profile) {
            icon.setImageResource(profileIcon(profile))
            val (fill, tint) =
                when (profile) {
                    Profile.HEAVY,
                    Profile.PERFORMANCE -> palette.primaryContainer to palette.onPrimaryContainer
                    Profile.BALANCED -> palette.secondaryContainer to palette.onSecondaryContainer
                    Profile.BATTERY -> palette.tertiaryContainer to palette.onTertiaryContainer
                }
            button.background = oval(fill)
            icon.setColorFilter(tint)
            button.contentDescription = context.getString(R.string.profile_title) + ": " + profileName(profile)
        }
        show(registry.profile(pkg) ?: Profile.DEFAULT)
        button.setOnClickListener {
            button.haptic(HapticFeedbackConstants.CLOCK_TICK)
            val entries = Profile.entries
            val current = registry.profile(pkg) ?: Profile.DEFAULT
            val next = entries[(entries.indexOf(current) + 1) % entries.size]
            registry.put(pkg, next)
            show(next)
            railBubble(button, profileName(next))
        }
        button.namedOnLongPress { profileName(registry.profile(pkg) ?: Profile.DEFAULT) }
        return button
    }

    private fun railDivider(): View =
        View(context).apply { setBackgroundColor(palette.shaded(palette.onSurface, RAIL_DIVIDER_ALPHA)) }

    private fun railTool(tile: Tile): View {
        val container =
            LinearLayout(context).apply {
                gravity = Gravity.CENTER
                contentDescription = context.getString(tile.name)
            }
        val icon = ImageView(context).apply { setImageResource(tile.icon) }
        container.addView(icon, LinearLayout.LayoutParams(dp(RAIL_ICON_DP), dp(RAIL_ICON_DP)))
        // styleTile colours a label too; the rail has none on screen
        val view = TileView(tile, container, icon, TextView(context), round = true)
        styleTile(view, tile.isActive())
        container.setOnClickListener {
            container.haptic(
                when {
                    tile.action -> HapticFeedbackConstants.CONFIRM
                    view.shown -> HapticFeedbackConstants.TOGGLE_OFF
                    else -> HapticFeedbackConstants.TOGGLE_ON
                }
            )
            if (tile.optimistic) {
                styleTile(view, !view.shown)
                view.tappedAt = SystemClock.uptimeMillis()
            }
            tile.onClick()
            refreshTileViews(railTiles)
        }
        container.namedOnLongPress { context.getString(tile.name) }
        railTiles += view
        return container
    }

    private fun railApp(app: String): View {
        val label =
            runCatching {
                    context.packageManager
                        .getApplicationLabel(context.packageManager.getApplicationInfo(app, 0))
                        .toString()
                }
                .getOrDefault(app)
        return ImageView(context).apply {
            setImageDrawable(runCatching { context.packageManager.getApplicationIcon(app) }.getOrNull())
            contentDescription = label
            setOnClickListener {
                haptic()
                closeRail()
                floating.open(app)
            }
            namedOnLongPress { label }
        }
    }

    private fun railIcon(icon: Int, name: Int, onClick: () -> Unit): View {
        val button = LinearLayout(context).apply { gravity = Gravity.CENTER }
        button.addView(
            ImageView(context).apply {
                setImageResource(icon)
                setColorFilter(palette.onSurface)
            },
            LinearLayout.LayoutParams(dp(RAIL_ICON_DP), dp(RAIL_ICON_DP)),
        )
        button.contentDescription = context.getString(name)
        button.setOnClickListener {
            button.haptic()
            onClick()
        }
        button.namedOnLongPress { context.getString(name) }
        return button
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

    private fun clearHistory() {
        fpsCount = 0
        fpsNext = 0
        fps = 0f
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
            shownFps = -1 // draw the current rate on the next reading
            shownFpsAt = 0L
        }
    }

    private fun removeFpsCounter() {
        fpsView?.let { remove(it) }
        fpsView = null
        fpsValue = null
    }

    /**
     * The game's frame rate, once a second, from the engine. The engine follows it whether or not
     * anything here shows it, so the session records with the overlay off too; this only draws it.
     */
    fun onFps(value: Float) {
        if (game == null) return
        fps = value
        recordFps(value)
        // The frame rate comes about 4 times a second. Each redraw of the counter gives the
        // overlay window a new buffer, and over a game that took the display hardware past its
        // layer budget: SurfaceFlinger composed every layer above the game on the GPU, 4 times
        // a second, waiting 3-8 ms each time for the GPU the game was using. So the counter
        // redraws at most once a second, and only when the number shown changes; the samples
        // above still take every reading.
        val rounded = value.roundToInt()
        val now = SystemClock.uptimeMillis()
        if (rounded == shownFps || now - shownFpsAt < FPS_REDRAW_MS) return
        shownFps = rounded
        shownFpsAt = now
        val health = (value / targetHz).coerceIn(0f, 1f)
        handle?.health = health
        fpsValue?.text = value.roundToInt().toString()
        fpsValue?.setTextColor(palette.frameColor(health))
        railFps?.text = value.roundToInt().toString()
        railFps?.setTextColor(palette.frameColor(health))
        if (rail != null) refreshTileViews(railTiles)
    }

    /** The monitor's last reading while it or the panel shows, for the session's samples. */
    fun latestSnapshot(): SystemMonitor.Snapshot? = snapshot

    /** For a HUD setting changed outside the overlay (the app, another game's settings). */
    fun syncCounters() = updateCounters()

    /** Shows the frame rate counter or the monitor, whichever is on, over the current game. */
    private fun updateCounters() {
        val hud = prefs.hudModeFor(game)
        val showMonitor = game != null && hud == EnginePrefs.HUD_MONITOR
        val showFps = game != null && hud == EnginePrefs.HUD_FPS
        if (showFps) addFpsCounter() else removeFpsCounter()
        if (showMonitor) addMonitor() else removeMonitor()
        updateSampling()
    }

    // System monitor

    private fun addMonitor() {
        if (monitorView != null) return
        val card =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = monitorGlass(palette.surfaceContainer)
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
            pingMonitor.start()
        } else {
            snapshot = null
            pingMonitor.stop()
        }
    }

    private fun renderMonitor() {
        val rows = monitorRows
        if (rows.isEmpty()) return
        val s = snapshot
        rows[MONITOR_FPS].value.text = if (fps > 0f) fps.roundToInt().toString() else DASH
        rows[MONITOR_FPS].value.setTextColor(palette.frameColor((fps / targetHz).coerceIn(0f, 1f)))
        if (afkOverlay.isShowing) afkOverlay.updateFps(fps)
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
        val ping = pingMonitor.latest
        if (MONITOR_NET < rows.size) {
            if (ping != null) {
                rows[MONITOR_NET].value.text = "${ping.rttMs}ms ±${ping.jitterMs}"
                rows[MONITOR_NET].value.setTextColor(
                    when {
                        ping.rttMs <= 55 -> 0xFF7BD88F.toInt()
                        ping.rttMs <= 110 -> 0xFFFFB74D.toInt()
                        else -> 0xFFFF6B6B.toInt()
                    },
                )
            } else {
                rows[MONITOR_NET].value.text = DASH
                rows[MONITOR_NET].value.setTextColor(palette.onSurfaceVariant)
            }
        }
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

    private fun View.haptic(type: Int = HapticFeedbackConstants.CONTEXT_CLICK) {
        performHapticFeedback(type, HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING)
    }

    /** The display cutout's insets, so the card and the dock keep clear of a punch hole in landscape. */
    private fun cutoutInsets(): Insets =
        runCatching {
                windowManager.currentWindowMetrics.windowInsets.getInsets(WindowInsets.Type.displayCutout())
            }
            .getOrDefault(Insets.NONE)

    private fun panelAlpha(): Int =
        (prefs.panelOpacity * 0xFF / 100).coerceIn(0x99, 0xFF)

    private fun shapeRadius(baseDp: Float): Float =
        when (prefs.overlayShape) {
            EnginePrefs.SHAPE_SHARP -> (baseDp * 0.42f).coerceAtLeast(4f)
            EnginePrefs.SHAPE_PILL -> (baseDp * 1.38f).coerceAtMost(36f)
            else -> baseDp
        }

    /** The hero: the theme's primary container falling away into a higher surface tone. */
    private fun heroSurface() =
        GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    palette.primaryContainer,
                    palette.blendWith(palette.surfaceContainerHigh, palette.primaryContainer, 0.35f),
                ),
            )
            .apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = shapeRadius(HERO_RADIUS_DP) * density
                setStroke(max(1, (1f * density).roundToInt()), palette.shaded(palette.primary, 0x59))
            }

    /** A tonal surface, optionally accented with a crisp 1dp border stroke. */
    private fun surface(
        color: Int,
        radiusDp: Float,
        corners: FloatArray? = null,
        strokeColor: Int = 0,
    ) =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(color)
            if (corners != null) cornerRadii = corners else cornerRadius = radiusDp * density
            if (strokeColor != 0) {
                setStroke(max(1, (1f * density).roundToInt()), strokeColor)
            }
        }

    /** A surface a game shows through: readouts must not hide what is underneath them. */
    private fun glass(color: Int, alpha: Int = GLASS_ALPHA) =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(palette.shaded(color, alpha))
            cornerRadius = PILL_RADIUS_DP * density
        }

    /**
     * The monitor's own solidity, from the slider in the app.
     *
     * Resolved here rather than stored as an alpha: the layer is re-drawn on every sample anyway,
     * and the pref can change while the overlay is up, so reading it each time keeps the panel and
     * the monitor from disagreeing about what the setting says.
     */
    private fun monitorGlass(color: Int): GradientDrawable =
        glass(color, (prefs.monitorOpacity * 0xFF / 100).coerceIn(0, 0xFF))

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

    /** A slim horizontal meter for CPU load, GPU load, and Battery percentage. */
    private class LoadBar(context: Context, private val palette: OverlayPalette) : View(context) {
        private var fraction = 0f
        private val track =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.shaded(palette.onSurface, 0x22)
            }
        private val fill =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.primary
            }
        private val bounds = RectF()

        fun update(value: Float, color: Int) {
            val clamped = value.coerceIn(0f, 1f)
            if (clamped != fraction || fill.color != color) {
                fraction = clamped
                fill.color = color
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val radius = height / 2f
            bounds.set(0f, 0f, width.toFloat(), height.toFloat())
            canvas.drawRoundRect(bounds, radius, radius, track)
            if (fraction > 0f) {
                bounds.right = max(width * fraction, height.toFloat())
                canvas.drawRoundRect(bounds, radius, radius, fill)
            }
        }
    }

    /** The music card's thin progress bar: a track and the part that has played. Not touchable. */
    private class Progress(context: Context, private val palette: OverlayPalette) : View(context) {
        var fraction = 0f
            set(value) {
                val clamped = value.coerceIn(0f, 1f)
                if (clamped != field) {
                    field = clamped
                    invalidate()
                }
            }

        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.outlineVariant }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.primary }
        private val bounds = RectF()

        override fun onDraw(canvas: Canvas) {
            val radius = height / 2f
            bounds.set(0f, 0f, width.toFloat(), height.toFloat())
            canvas.drawRoundRect(bounds, radius, radius, track)
            if (fraction > 0f) {
                bounds.right = max(width * fraction, height.toFloat())
                canvas.drawRoundRect(bounds, radius, radius, fill)
            }
        }
    }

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
                            held >= LONG_PRESS_MS -> {
                                performHapticFeedback(
                                    HapticFeedbackConstants.LONG_PRESS,
                                    HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING,
                                )
                                onLongPress()
                            }
                            now - lastTapAt <= DOUBLE_TAP_MS -> {
                                lastTapAt = 0L
                                performHapticFeedback(
                                    HapticFeedbackConstants.CONFIRM,
                                    HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING,
                                )
                                onDoubleTap()
                            }
                            else -> {
                                lastTapAt = now
                                performHapticFeedback(
                                    HapticFeedbackConstants.CONTEXT_CLICK,
                                    HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING,
                                )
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
        private const val FPS_REDRAW_MS = 1000L
        // A tapped tile keeps what the tap showed this long, while the setting it flips settles
        private const val TILE_SETTLE_MS = 1500L
        private const val SCREENSHOT_DELAY_MS = 300L
        private const val HISTORY_SIZE = 60
        private const val DEFAULT_REFRESH_HZ = 120f

        private const val HANDLE_TOUCH_WIDTH = 26
        // The quick rail: a 56 dp pill of 44 dp circles
        private const val RAIL_ITEM_DP = 44
        private const val RAIL_GAP_DP = 4
        private const val RAIL_PADDING_DP = 6
        private const val RAIL_RADIUS_DP = 28f
        private const val RAIL_ICON_DP = 22
        private const val RAIL_APP_DP = 40
        private const val RAIL_DOT_DP = 4
        private const val RAIL_DIVIDER_DP = 24
        private const val RAIL_APPS = 3
        // 85% surface, a 10% hairline, 12% dividers, 30% for the HUD dots not in use
        private const val RAIL_ALPHA = 0xD9
        private const val RAIL_STROKE_ALPHA = 0x1A
        private const val RAIL_DIVIDER_ALPHA = 0x1F
        private const val RAIL_DOT_OFF_ALPHA = 0x4D
        private const val RAIL_SLIDE_DP = 12
        private const val RAIL_OPEN_MS = 160L
        private const val RAIL_STAGGER_MS = 15L
        private const val RAIL_BUBBLE_MS = 1200L
        /** The rail's tools, picked from the full list by name. */
        private val RAIL_TOOLS =
            listOf(
                R.string.overlay_screenshot,
                R.string.overlay_record,
                R.string.overlay_dnd,
                R.string.overlay_brightness,
                R.string.overlay_afk_tile,
            )
        private const val HANDLE_HEIGHT = 104

        private const val OPEN_MS = 180L

        // The card floats: margins all round, rounded on every corner, the game left undimmed
        private const val EDGE_MARGIN_DP = 10
        private const val FADE_EDGE_DP = 24
        private const val CARD_PADDING_DP = 14
        private const val HEADER_RESERVE_DP = 52
        private const val CARD_RADIUS_DP = 26f
        private const val CARD_ELEVATION_DP = 12
        private const val CARD_ALPHA = 0xF2

        // Two panes (status | controls) once the display is this wide in landscape
        private const val TWO_PANE_MIN_SCREEN_DP = 720
        private const val CARD_TWO_PANE_DP = 536
        private const val STATUS_PANE_DP = 202

        // The dock: pinned apps in a capsule beside the card
        private const val DOCK_TILE_DP = 40
        private const val DOCK_PADDING_DP = 6
        private const val DOCK_WIDTH_DP = DOCK_TILE_DP + 2 * DOCK_PADDING_DP
        private const val DOCK_TILE_GAP_DP = 6
        private const val DOCK_GAP_DP = 8
        private const val DOCK_RADIUS_DP = 26f

        private const val MUSIC_RADIUS_DP = 22f
        private const val MUSIC_COVER_DP = 52

        // The panel is tuned for these two widths; anything between is stretched from them
        private const val PANEL_MIN_WIDTH_DP = 276
        private const val PANEL_MAX_WIDTH_DP = 328
        private const val PANEL_WIDTH_FRACTION = 0.80f

        private const val APP_TILE_WIDTH = 54
        private const val APPS_PER_ROW_WIDE = 4
        private const val TOOLS_PER_ROW = 3
        private const val TOOLS_PER_ROW_WIDE = 3
        private const val TOOL_MIN_HEIGHT_DP = 74
        private const val TOOL_MIN_HEIGHT_WIDE_DP = 60

        private const val HERO_RADIUS_DP = 22f
        private const val TILE_RADIUS_DP = 14f
        private const val PILL_RADIUS_DP = 18f
        private const val GLASS_ALPHA = 0xE6

        /** Blocks inset into the hero share the theme ink, laid over the gradient as a scrim. */
        private const val MEDIA_BLOCK_TINT = 0x33000000

        private const val POWER_MIN_W = 0.05
        private const val BATTERY_COOL = 33f
        private const val BATTERY_HOT = 44f
        private const val BOARD_COOL = 34f
        private const val BOARD_HOT = 52f

        private const val MONITOR_FPS = 0
        private const val MONITOR_CPU = 1
        private const val MONITOR_GPU = 2
        private const val MONITOR_DDR = 3
        private const val MONITOR_RAM = 4
        private const val MONITOR_TMP = 5
        private const val MONITOR_PWR = 6
        private const val MONITOR_NET = 7
        private val MONITOR_LABELS = listOf("FPS", "CPU", "GPU", "DDR", "RAM", "TMP", "PWR", "NET")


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
