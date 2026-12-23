/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.engine

import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.database.ContentObserver
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.WindowManager
import android.widget.Toast
import android.window.TaskFpsCallback
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.capture.ReplayEngine
import com.fakhrads.zeroengine.danmaku.DanmakuManager
import com.fakhrads.zeroengine.floating.FloatingWindows
import com.fakhrads.zeroengine.games.FrameGeneration
import com.fakhrads.zeroengine.games.FrameGenerationRun
import com.fakhrads.zeroengine.games.GameDetector
import com.fakhrads.zeroengine.games.GameModes
import com.fakhrads.zeroengine.games.GameRegistry
import com.fakhrads.zeroengine.platform.RomPlatform
import com.fakhrads.zeroengine.session.SessionRecorder
import com.fakhrads.zeroengine.games.Profile
import com.fakhrads.zeroengine.kprofiles.KProfiles
import com.fakhrads.zeroengine.metrics.GameMetrics
import com.fakhrads.zeroengine.net.MobileDataAlwaysOn
import com.fakhrads.zeroengine.overlay.GameOverlay
import com.fakhrads.zeroengine.overlay.HeatGuard
import com.fakhrads.zeroengine.overlay.NetworkNotice
import com.fakhrads.zeroengine.overlay.GameTools
import com.fakhrads.zeroengine.thermal.GameSkinLoop
import com.fakhrads.zeroengine.thermal.VirtualSkin
import com.fakhrads.zeroengine.thermal.ThermalPolicy
import com.fakhrads.zeroengine.thermal.ThermalScenario
import com.fakhrads.zeroengine.thermal.VideoCallWatcher
import com.fakhrads.zeroengine.wifi.WifiPowerSave
import com.fakhrads.zeroengine.touch.Touch
import com.fakhrads.zeroengine.tuning.KernelTweaks
import kotlin.math.roundToInt

/**
 * Follows the foreground app and sets the thermal scenario for it, and while a game is in front
 * its touch game mode, tuning, game mode profile and the game overlay. The engine runs on one
 * thread; the overlay and its tools on the main thread.
 */
class EngineService : Service() {

    private lateinit var prefs: EnginePrefs
    private lateinit var registry: GameRegistry
    private lateinit var detector: GameDetector
    private lateinit var gameModes: GameModes
    private lateinit var power: PowerManager
    private lateinit var keyguard: KeyguardManager
    private lateinit var displays: DisplayManager
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private lateinit var watcher: ForegroundWatcher
    private lateinit var gameListObserver: ContentObserver
    private lateinit var highRateObserver: ContentObserver
    private lateinit var mobileDataObserver: ContentObserver
    private lateinit var heatGuard: HeatGuard
    private lateinit var skinLoop: GameSkinLoop
    private lateinit var videoCall: VideoCallWatcher
    private val main = Handler(Looper.getMainLooper())

    /**
     * The connection figures, driven from the service rather than from the overlay: they are worth
     * having with the HUD switched off, and with no panel open at all. The notice refreshes itself
     * no faster than NetworkNotice allows, so this is free when the game has no ping sample.
     */
    private val noticeTick =
        object : Runnable {
            override fun run() {
                if (suspended || activeGame == null || !prefs.networkNotice) return
                NetworkNotice.update(this@EngineService, activeLabel)
                main.postDelayed(this, NETWORK_NOTICE_MS)
            }
        }

    // The label of the game in front, looked up once when it is entered rather than on every
    // notice refresh, which ran a package manager call on the main thread every five seconds
    @Volatile private var activeLabel = ""

    private fun gameLabel(pkg: String) =
        runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
    // The game's frame rate, once a second on the engine thread. The overlay used to own this
    // callback, so a session only recorded while the overlay was up; now the engine follows the
    // rate for the session and hands it to the overlay to draw.
    private lateinit var windowManager: WindowManager
    private lateinit var overlayContext: Context
    private var fpsTask = -1
    private var fpsNotes = 0
    private var fpsBattery = 0
    private var fpsBoardTemp: Float? = null
    private var fpsSkinTemp: Float? = null
    private var fpsCharging = false
    private val fpsCallback =
        object : TaskFpsCallback() {
            override fun onFpsReported(fps: Float) = onFps(fps)
        }
    private lateinit var tools: GameTools
    private lateinit var overlay: GameOverlay
    private lateinit var session: SessionRecorder
    private lateinit var tuning: GameTuning
    private lateinit var frames: FrameGenerationRun
    // The profile the running game was last tuned for, so a change mid game is noticed
    private var appliedProfile: Profile? = null

    private var foreground: Foreground? = null
    private var activeTask = -1
    private var activeGame: String? = null
    // The game is set aside, not left, while the screen is off or locked, see suspendGame()
    @Volatile private var suspended = false
    // The game scene last told to auto-brightness; null until the first update writes it, which
    // also clears a 1 left behind by an engine that died in a game
    private var gameScene: Boolean? = null
    private val leaveSuspended = Runnable {
        if (suspended) {
            leaveGame()
            applyReportRate()
            updateFpsFeed()
            syncGameScene()
        }
    }
    // An alarm, not a handler delay: handler time stops in deep sleep, so a phone locked in a game
    // and left overnight kept what the game holds (the bypass charging hold among them) until
    // SUSPEND_MS of awake time had added up, often the next morning.
    private val leaveSuspendedAlarm = AlarmManager.OnAlarmListener { leaveSuspended.run() }
    private var touchActive = false
    // The report rate last sent to the touch driver; null when the driver's state is not known
    private var reportRate: Boolean? = null
    private var rotation = -1
    // Settings > Display > High touch polling rate: the onyx touch HAL keeps the touch game mode
    // on outside games, so leaving a game must not turn it off
    private var highRateEverywhere = false
    // Driver values from before the game, put back when it leaves
    private var savedTuning: Map<Int, Int> = emptyMap()

    private val screenReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                watcher.schedule()
                heatGuard.onScreenChanged(power.isInteractive)
            }
        }

    private val packageReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val pkg = intent.data?.schemeSpecificPart ?: return
                // An update can add or drop a camera activity too
                ThermalScenario.invalidatePackages()
                if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
                when (intent.action) {
                    Intent.ACTION_PACKAGE_ADDED -> handler.post { onPackageAdded(pkg) }
                    Intent.ACTION_PACKAGE_FULLY_REMOVED -> handler.post { onPackageRemoved(pkg) }
                }
            }
        }

    // A charger plugged in is when a battery hold left on matters, so a failed release is asked
    // again then too
    private val powerReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = tuning.retryBypassRelease()
        }

    // The Quick Settings tile's way in. Nothing rests over a game on its own, so the panel's door
    // from outside a game is this broadcast.
    private val panelReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                main.post {
                    if (!overlay.openPanelFromTile()) {
                        Toast.makeText(overlayContext, R.string.hud_tile_no_game, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

    private val prefsListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            handler.post {
                when {
                    key == EnginePrefs.KEY_THERMAL_MODE -> {
                        // Full range holds only while the thermal mode is Bypass
                        KernelTweaks.enforceSafe(this)
                        update()
                    }
                    key != null && key.startsWith(EnginePrefs.PREFIX_APP_THERMAL) -> update()
                    // Through update(), so a game in front keeps the CPU profile of its own profile
                    key == EnginePrefs.KEY_KPROFILES_MODE -> update()
                    key == EnginePrefs.KEY_SYSTEM_MODE || key == EnginePrefs.KEY_GLOBAL_EXPERT -> update()
                    key != null && EnginePrefs.isHeatGuardKey(key) -> heatGuard.sync()
                    key == EnginePrefs.KEY_MOBILE_DATA_ALWAYS_ON ->
                        MobileDataAlwaysOn.enforce(this@EngineService, prefs)
                    // A game's own scenario or CPU profile, applied while it is in front
                    key != null && EnginePrefs.isGameThermalKey(key) -> update()
                    key != null && EnginePrefs.isFrameKey(key) -> frames.sync()
                    // The HUD, global or the game's own, follows at once over a game
                    key != null && EnginePrefs.isHudKey(key) -> main.post { overlay.syncCounters() }
                    key == EnginePrefs.KEY_DANMAKU -> DanmakuManager.get()?.syncState()
                    key == EnginePrefs.KEY_BLOCK_HEADSUP ->
                        DanmakuManager.get()?.syncHeadsUpSuppression()
                    key == EnginePrefs.KEY_OVERLAY -> {
                        if (!suspended) activeGame?.let(::showOverlay)
                        updateFpsFeed()
                    }
                    key == EnginePrefs.KEY_SESSION_HISTORY -> updateFpsFeed()
                    key == EnginePrefs.KEY_NETWORK_NOTICE -> syncNetworkNotice()
                    // Live, so the slider shows the change on the monitor behind it
                    // and on the main thread like every other overlay call: it rebuilds a window
                    key == EnginePrefs.KEY_MONITOR_OPACITY ->
                        main.post { overlay.syncMonitorOpacity() }
                    key != null && EnginePrefs.isOverlayStyleKey(key) ->
                        main.post { overlay.syncOverlayStyle() }
                    key != null && activeGame?.let { EnginePrefs.isTouchKey(key, it) } == true ->
                        activeGame?.let(::applyTouch)
                    // Into the game's GameManager configuration; it takes effect the next time
                    // the game starts
                    key != null && EnginePrefs.scalePackage(key) != null -> {
                        val pkg = EnginePrefs.scalePackage(key)!!
                        val profile = registry.profile(pkg)
                        if (profile != null) gameModes.apply(pkg, profile) else gameModes.configure(pkg)
                    }
                    // From the panel or the game's page: GameTuning owns the effects, and puts
                    // them back when the game leaves
                    key != null && activeGame?.let { EnginePrefs.isAudioKey(key, it) } == true ->
                        activeGame?.let(tuning::applyAudio)
                }
            }
        }

    private val displayListener =
        object : DisplayManager.DisplayListener {
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) {
                    // Always keep the touch driver's panel orientation synced, including when a
                    // landscape game exits back to portrait (otherwise landscape corner/edge grip
                    // zones stay active on portrait screens).
                    updateRotation()
                }
            }

            override fun onDisplayAdded(displayId: Int) {}

            override fun onDisplayRemoved(displayId: Int) {}
        }

    override fun onCreate() {
        super.onCreate()
        Touch.attach(this)
        prefs = EnginePrefs(this)
        prefs.migrateKProfilesMode()
        registry = GameRegistry(this)
        detector = GameDetector(this)
        gameModes = GameModes(this)
        power = getSystemService(PowerManager::class.java)
        keyguard = getSystemService(KeyguardManager::class.java)
        displays = getSystemService(DisplayManager::class.java)
        thread = HandlerThread(TAG).apply { start() }
        handler = Handler(thread.looper)
        watcher = ForegroundWatcher(this, handler, ::onForeground)

        // Overlays need a window context; the service itself is not one
        val windowContext =
            createDisplayContext(displays.getDisplay(Display.DEFAULT_DISPLAY))
                .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        overlayContext = windowContext
        windowManager = windowContext.getSystemService(WindowManager::class.java)
        tools = GameTools(windowContext, main)
        // A lock, DND or brightness mode left by a ZeroEngine that died in a game is not ours to
        // keep
        tools.releaseLocks()
        tools.repairLeaked()
        val floating = FloatingWindows(windowContext)
        floating.enableFreeform()
        session = SessionRecorder(this)
        tuning = GameTuning(this, prefs)
        frames = FrameGenerationRun(this, prefs, handler) { notice -> main.post { tellFrames(notice) } }
        handler.post { frames.reset() }
        // First on the engine thread, ahead of anything that could tune a game: what an engine
        // that died in a game left applied is put back before a new snapshot is taken of it.
        handler.post { tuning.repairLeaked() }
        // Apply at boot's trial, when the ZeroEngine that started it died before it was over
        KernelTweaks.resumeTrial(this)
        Thread { KernelTweaks.resumeHolds(applicationContext) }.start()
        heatGuard = HeatGuard(applicationContext, windowContext, prefs, handler, main)
        skinLoop = GameSkinLoop(this, handler)
        // Limits a ZeroEngine that died in a game left applied, before anything new is applied
        handler.post { skinLoop.repair() }
        videoCall = VideoCallWatcher(this, handler) { update() }
        overlay = GameOverlay(windowContext, prefs, registry, tools, floating, tuning)
        overlay.onFramesPaused = { handler.post { frames.sync() } }
        DanmakuManager.init(windowContext)
        // A heads-up setting an earlier run suppressed and never put back
        DanmakuManager.get()?.restoreStaleHeadsUp()

        registerReceiver(
            screenReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            null,
            handler,
            RECEIVER_NOT_EXPORTED,
        )
        registerReceiver(
            packageReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_FULLY_REMOVED)
                addDataScheme("package")
            },
            null,
            handler,
            RECEIVER_NOT_EXPORTED,
        )
        registerReceiver(
            powerReceiver,
            IntentFilter(Intent.ACTION_POWER_CONNECTED),
            null,
            handler,
            RECEIVER_NOT_EXPORTED,
        )
        registerReceiver(
            panelReceiver,
            IntentFilter(ACTION_OPEN_PANEL),
            null,
            handler,
            RECEIVER_NOT_EXPORTED,
        )
        gameListObserver = registry.observe(handler) { update() }
        highRateObserver =
            object : ContentObserver(handler) {
                override fun onChange(selfChange: Boolean) = updateHighRateEverywhere()
            }
        RomPlatform.highTouchPollingRateUri?.let {
            contentResolver.registerContentObserver(it, false, highRateObserver)
        }
        // Developer options turns "Mobile data always active" back on when it is switched off
        mobileDataObserver =
            object : ContentObserver(handler) {
                override fun onChange(selfChange: Boolean) =
                    MobileDataAlwaysOn.enforce(this@EngineService, prefs)
            }
        contentResolver.registerContentObserver(MobileDataAlwaysOn.uri, false, mobileDataObserver)
        EnginePrefs.store(this).registerOnSharedPreferenceChangeListener(prefsListener)
        displays.registerDisplayListener(displayListener, handler)
        // A little later than the death itself, so the HAL is back up when it is asked again
        Touch.onHalDied = { handler.postDelayed(::onTouchHalDied, TOUCH_HAL_RESTART_MS) }
        // A daemon that dies in a game hands the game back to this process's own loop
        NativeEngine.onDaemonDied = { handler.post { skinLoop.daemonDied() } }

        handler.post {
            updateHighRateEverywhere()
            // A ZeroEngine that died in a game left the touch driver in game mode, or the report
            // rate up. What it holds outside a game is what the high touch polling rate setting
            // says, so both are set to that before a game can come in front.
            Touch.setGameMode(highRateEverywhere)
            Touch.setSmotion(0, 0)
            reportRate = highRateEverywhere
            rotation = -1
            updateRotation()
            MobileDataAlwaysOn.enforce(this, prefs)
            heatGuard.sync()
            scanOnce()
            registry.games().keys.forEach(gameModes::configure)
        }
        watcher.start()
        videoCall.start()
        handler.post { syncGameScene() }
        Log.i(TAG, "Started")
    }

    override fun onDestroy() {
        watcher.stop()
        unregisterReceiver(screenReceiver)
        unregisterReceiver(packageReceiver)
        unregisterReceiver(powerReceiver)
        unregisterReceiver(panelReceiver)
        registry.unobserve(gameListObserver)
        contentResolver.unregisterContentObserver(highRateObserver)
        contentResolver.unregisterContentObserver(mobileDataObserver)
        heatGuard.stop()
        EnginePrefs.store(this).unregisterOnSharedPreferenceChangeListener(prefsListener)
        displays.unregisterDisplayListener(displayListener)
        Touch.onHalDied = null
        NativeEngine.onDaemonDied = null
        // On the engine thread, so it cannot race an update that is still running
        handler.post {
            leaveGame()
            updateFpsFeed()
            syncGameScene(false)
            if (!highRateEverywhere) Touch.setSuperReport(false)
            skinLoop.track(null)
            videoCall.stop()
            ThermalScenario.apply(ThermalScenario.NORMAL)
            // With no engine to follow the foreground, the CPU profile is the one the user set
            KProfiles.setMode(prefs.kprofilesMode)
            // After leaveGame, which hands the session its last write: shut down first, the
            // session thread dropped that write and the game's row stayed unfinished
            session.shutdown()
        }
        thread.quitSafely()
        main.post { overlay.hide() }
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        handler.post { heatGuard.sync() }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun onForeground(top: Foreground?) {
        foreground = top
        update()
    }

    private fun update() {
        // Nothing is in front while the screen is off or locked
        val awake = power.isInteractive && !keyguard.isKeyguardLocked
        val playing = activeGame
        val top =
            foreground?.takeIf { awake }?.let { front ->
                // ZeroEngine's own screens open from the panel over the game (the capture
                // consent, SystemUI's dialog, runs in the task of the activity that asked for
                // it). The game is still the one being played under them; taking them as the
                // front app left the game and entered it again behind a recording's consent.
                if (playing != null && (front.pkg == packageName || front.base == packageName)) {
                    Foreground(playing, activeTask)
                } else {
                    front
                }
            }
        val pkg = top?.pkg
        val profile = pkg?.let(registry::profile)
        val game = pkg?.takeIf { profile != null }
        val task = top?.taskId ?: -1
        val appThermal = pkg?.let { prefs.appThermalProfile(it) } ?: ThermalScenario.MODE_AUTO

        // One place decides, and the screens ask the same one: the most specific setting wins
        val effective = ThermalPolicy.resolve(
            global = prefs.thermalMode,
            app = appThermal,
            profile = profile,
            kprofiles = prefs.kprofilesMode,
            // A video call wherever it is, in front or in picture in picture
            autoScenario =
                if (videoCall.active) ThermalScenario.VIDEOCHAT else ThermalScenario.forApp(this, pkg),
            interactive = power.isInteractive,
            gameScenario = game?.let(prefs::gameScenario) ?: EnginePrefs.FOLLOW,
            gameKprofiles = game?.let(prefs::gameKprofiles),
        )
        ThermalScenario.apply(effective.scenario)
        KProfiles.setMode(effective.kprofiles)
        // If this process dies, zeroengined writes what onDestroy would have: the normal scenario
        // and the CPU profile the user set
        NativeEngine.setDeathFallback(
            listOfNotNull(ThermalScenario.fallbackEntry(), KProfiles.fallbackEntry(prefs.kprofilesMode)).toMap()
        )
        if (KProfiles.isFrameBoostAvailable()) {
            KProfiles.setFrameBoostEnabled(prefs.frameBoostEnabled)
        }
        // A Balanced or Battery game held at a skin temperature, unless Ultra Performance or the
        // app's own thermal profile decides instead
        skinLoop.track(
            game?.takeIf {
                effective.source == ThermalPolicy.Source.GAME &&
                    (profile == Profile.BALANCED || profile == Profile.BATTERY)
            }
        )

        if (game != activeGame) {
            if (game == null && !awake && activeGame != null) {
                suspendGame()
            } else {
                leaveGame()
                if (game != null) enterGame(game, task)
            }
        } else if (game != null && suspended) {
            resumeGame(task)
        } else if (game != null && task != activeTask) {
            activeTask = task
            showOverlay(game)
        }
        updateFpsFeed()
        if (game != null && profile != null) gameModes.apply(game, profile)
        // The profile picks the refresh rate when the picker says "follow the system", so switching
        // it mid game has to land now rather than the next time the game is opened. Re-applying is
        // safe: the snapshot is only taken once, so this cannot lose the pre-game values.
        if (game != null && game == activeGame && profile != null && profile != appliedProfile) {
            appliedProfile = profile
            tuning.reapply(game)
            GameMetrics.targetHz = tuning.frameTarget(game)
            frames.display(tuning.displayRate(game).roundToInt())
        }
        // Cheap when nothing failed: a flag
        tuning.retryBypassRelease()
        applyReportRate()
        syncGameScene()
    }

    /** Auto-brightness's game scene follows the game being played, not one set aside. */
    private fun syncGameScene(active: Boolean = activeGame != null && !suspended) {
        if (gameScene == active) return
        gameScene = active
        RomPlatform.setGameScene(contentResolver, active)
    }

    /**
     * The report rate stays high while a game is on, or everywhere with the high touch polling
     * rate setting. Game mode sets it with the rest of its tuning, and this sends it again after
     * the game mode changes, since the mode resets it.
     */
    private fun applyReportRate() {
        val wanted = touchActive || highRateEverywhere
        if (reportRate == wanted) return
        reportRate = wanted
        Touch.setSuperReport(wanted)
    }

    private fun enterGame(pkg: String, taskId: Int) {
        Log.i(TAG, "Game $pkg")
        activeLabel = gameLabel(pkg)
        activeGame = pkg
        activeTask = taskId
        applyTouch(pkg)
        val autoDnd = prefs.autoDndFor(pkg)
        val lockStatusBar = prefs.autoLockStatusBar
        val lockNavigation = prefs.autoLockNavigation
        main.post {
            if (autoDnd) tools.setDnd(true)
            if (lockStatusBar) tools.setStatusBarLocked(true)
            if (lockNavigation) tools.setNavigationLocked(true)
        }
        GameMetrics.begin(this, pkg)
        main.removeCallbacks(noticeTick)
        main.post(noticeTick)
        tuning.apply(pkg)
        appliedProfile = registry.profile(pkg)
        GameMetrics.targetHz = tuning.frameTarget(pkg)
        frames.enter(pkg, tuning.displayRate(pkg).roundToInt())
        if (prefs.wifiLowLatency) WifiPowerSave.apply(this, true)
        if (prefs.sessionHistory) session.start(pkg, appliedProfile?.name)
        DanmakuManager.get()?.onGameEntered(pkg)
        showOverlay(pkg)
    }

    /**
     * The screen went off or locked with a game in front. The phone is usually picked up again
     * into the same game (a lobby, a break between matches), so the game is only set aside: the
     * thermal scenario and CPU profile already went back to normal in update(), and the overlay,
     * the connection notice and the shade locks are taken off the lock screen. What the game holds
     * (refresh rate, resolution, touch mode, DND, the session) stays until [SUSPEND_MS] has
     * passed. Leaving at once used to turn the display size back and forth, split the session and
     * drop a DND or lock set by hand, on every glance at the lock screen.
     */
    private fun suspendGame() {
        if (suspended) return
        suspended = true
        Log.i(TAG, "Set $activeGame aside")
        getSystemService(AlarmManager::class.java)?.setExact(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + SUSPEND_MS,
            "$TAG:leaveSuspended",
            leaveSuspendedAlarm,
            handler,
        )
        main.removeCallbacks(noticeTick)
        main.post {
            NetworkNotice.hide(this)
            overlay.hide()
            tools.suspendLocks()
        }
        updateFpsFeed()
    }

    /** The game set aside by [suspendGame] is in front again. */
    private fun resumeGame(task: Int) {
        val game = activeGame ?: return
        suspended = false
        getSystemService(AlarmManager::class.java)?.cancel(leaveSuspendedAlarm)
        Log.i(TAG, "Back to $game")
        activeTask = task
        main.post { tools.resumeLocks() }
        main.removeCallbacks(noticeTick)
        main.post(noticeTick)
        showOverlay(game)
    }

    private fun leaveGame() {
        if (suspended) {
            suspended = false
            getSystemService(AlarmManager::class.java)?.cancel(leaveSuspendedAlarm)
        }
        val game = activeGame ?: return
        Log.i(TAG, "Left $game")
        activeGame = null
        activeTask = -1
        appliedProfile = null
        // What the game changed outside the engine's own state goes back whatever happens in the
        // steps before it. They used to come first, so one of them failing skipped the heads-up
        // restore, the danmaku listener release, the overlay and the DND and lock restore.
        try {
            frames.leave()
            setTouch(false)
            val stats = GameMetrics.summary(GameMetrics.targetHz)
            session.stop(
                SessionRecorder.Summary(
                    low5 = stats.low5,
                    low1 = stats.low1,
                    drops = stats.drops,
                    throttles = GameMetrics.thermalCount(),
                )
            )
            GameMetrics.end()
            main.removeCallbacks(noticeTick)
            main.post { NetworkNotice.hide(this) }
            tuning.restore()
            WifiPowerSave.apply(this, false)
            // The replay buffer keeps the last half minute of this game; it has nothing to keep
            // once the game is gone, and its projection would otherwise run on for good
            ReplayEngine.detach()
        } finally {
            DanmakuManager.get()?.onGameLeft()
            main.post {
                overlay.hide()
                // What the game changed goes back; a DND or brightness lock set by hand too
                tools.restoreDnd()
                tools.restoreBrightness()
                tools.releaseLocks()
            }
        }
    }

    /** The connection notice switched on or off with a game in front. */
    private fun syncNetworkNotice() {
        main.removeCallbacks(noticeTick)
        if (prefs.networkNotice && activeGame != null) {
            GameMetrics.ping.start(prefs.pingHost)
            if (!suspended) main.post(noticeTick)
        } else {
            GameMetrics.ping.stop()
            main.post { NetworkNotice.hide(this) }
        }
    }

    /**
     * Follows the frame rate of the game in front while something wants it: the overlay, or the
     * session history. With both off it costs nothing, as before; with the overlay on the handle
     * always wanted it, so following it for the session as well adds nothing.
     */
    private fun updateFpsFeed() {
        val wanted =
            if (activeGame != null && !suspended && (prefs.overlayEnabled || prefs.sessionHistory || frames.active)) {
                activeTask
            } else {
                -1
            }
        if (wanted == fpsTask) return
        if (fpsTask != -1) runCatching { windowManager.unregisterTaskFpsCallback(fpsCallback) }
        fpsTask = -1
        fpsNotes = 0
        if (wanted == -1) return
        try {
            windowManager.registerTaskFpsCallback(wanted, handler::post, fpsCallback)
            fpsTask = wanted
        } catch (e: RuntimeException) {
            Log.e(TAG, "Cannot follow the frame rate of task $wanted", e)
        }
    }

    /** One frame rate report, on the engine thread. */
    private fun onFps(value: Float) {
        if (activeGame == null || suspended) return
        GameMetrics.onFps(value)
        val sampled = overlay.latestSnapshot()
        // The battery and the board temperature move slowly; reading them every fifth second
        // keeps a sticky broadcast and a sysfs read out of every report
        if (fpsNotes++ % SLOW_READ_EVERY == 0) {
            fpsBattery = tools.battery()?.first ?: fpsBattery
            fpsBoardTemp = tools.boardTemperature()
            // What the hand feels. The skin zone alone sits next to the chips, about 6 °C hotter:
            // it called every longer game overheated and would rest the frame generation early
            fpsSkinTemp = VirtualSkin.readMilliC()?.let { it / 1000f }
            fpsCharging = tools.isCharging()
            frames.check(fpsSkinTemp, fpsBattery, fpsCharging)
            GameMetrics.noteCpuLimits()
        }
        session.note(
            fps = value,
            cpuLoad = sampled?.cpuLoad,
            gpuLoad = sampled?.gpu?.load,
            cpuMhz = sampled?.clusters?.mapNotNull { it.curKhz }?.maxOrNull(),
            gpuMhz = sampled?.gpu?.curHz,
            cpuTemp = sampled?.temps?.cpu,
            boardTemp = fpsBoardTemp,
            skinTemp = fpsSkinTemp,
            battery = sampled?.battery?.level ?: fpsBattery,
            charging = fpsCharging,
        )
        main.post { overlay.onFps(value) }
    }

    private fun showOverlay(pkg: String) {
        val task = activeTask
        val enabled = prefs.overlayEnabled
        main.post { if (enabled) overlay.show(pkg, task) else overlay.hide() }
    }

    private fun applyTouch(pkg: String) {
        if (!prefs.touchGameMode(pkg)) {
            setTouch(false)
            return
        }
        setTouch(true)
        if (prefs.isExpert(pkg)) {
            Touch.setTuning(Touch.EXPERT_MODE, prefs.expertPreset(pkg))
        } else {
            Touch.setTuning(Touch.EXPERT_MODE, 0)
            Touch.TUNING.keys.forEach { mode -> Touch.setTuning(mode, prefs.tuning(pkg, mode)) }
        }
        val core = if (prefs.smotionSuperCoreEnabled(pkg)) prefs.smotionSuperCoreLevel(pkg) else 0
        val algo = if (prefs.smotionSuperAlgoEnabled(pkg)) prefs.smotionSuperAlgoLevel(pkg) else 0
        Touch.setSmotion(core, algo)
    }

    private fun setTouch(enabled: Boolean) {
        if (enabled == touchActive) return
        touchActive = enabled
        if (enabled) {
            // 0 is a real value for every filter, but all of them reading 0 means the driver has
            // none yet: then, and for a filter it does not report, leaving restores the default.
            val current = Touch.TUNING.keys.associateWith { Touch.queryMode(it).cur }
            val unset = current.values.all { it == null || it == 0 }
            savedTuning =
                Touch.TUNING.entries.associate { (mode, range) ->
                    mode to (current[mode]?.takeUnless { unset } ?: range.def)
                }
            Touch.setGameMode(true)
            // setGameMode(true) already calls setSuperReport(true); record it so applyReportRate()
            // does not issue a duplicate THP_REPORT_RATE SPI write holding ts->lock.
            reportRate = true
            rotation = -1
            updateRotation()
        } else {
            if (!highRateEverywhere) {
                Touch.setGameMode(false)
                reportRate = false
            }
            Touch.setSmotion(0, 0)
            Touch.setTuning(Touch.EXPERT_MODE, 0)
            savedTuning.forEach { (mode, value) -> Touch.setTuning(mode, value) }
            savedTuning = emptyMap()
            rotation = -1
            updateRotation()
        }
    }

    /**
     * The touch HAL restarted and lost the game mode, the tuning, the panel orientation and the
     * report rate it was given; a game in front ran on with plain touch until it was left. All of
     * it is sent again.
     */
    private fun onTouchHalDied() {
        Log.i(TAG, "Touch HAL restarted, setting the touch state again")
        reportRate = null
        rotation = -1
        val game = activeGame
        if (touchActive && game != null) {
            Touch.setGameMode(true)
            applyTouch(game)
        } else if (highRateEverywhere) {
            Touch.setGameMode(true)
        }
        if (touchActive || highRateEverywhere) updateRotation()
        applyReportRate()
    }

    /** The touch HAL sets the touch mode itself; this follows it and keeps the edges right. */
    private fun updateHighRateEverywhere() {
        val enabled = RomPlatform.highTouchPollingRate(contentResolver)
        if (enabled == highRateEverywhere) return
        highRateEverywhere = enabled
        reportRate = null
        if (enabled && !touchActive) {
            rotation = -1
            updateRotation()
        }
        applyReportRate()
    }

    /** The touch driver filters edges by how the panel is held. */
    private fun updateRotation() {
        val current = displays.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: return
        if (current == rotation) return
        rotation = current
        Touch.setPanelOrientation(current)
    }

    /** Adds the games installed before ZeroEngine, once. Heavy (48 C) stays strictly manual. */
    private fun scanOnce() {
        if (prefs.scanned) return
        val found = detector.installedGames().filter { !registry.isGame(it) && !registry.isDenied(it) }
        found.forEach { pkg ->
            registry.put(pkg, Profile.DEFAULT)
        }
        Log.i(TAG, "Scan added ${found.size} games")
        prefs.scanned = true
    }

    // New installs: CATEGORY_GAME apps and the games found by their engine (GameDetector)
    private fun onPackageAdded(pkg: String) {
        if (!registry.autoDetect || registry.isGame(pkg) || registry.isDenied(pkg)) return
        if (detector.isGame(pkg)) {
            registry.put(pkg, Profile.DEFAULT)
            gameModes.configure(pkg)
        }
    }

    private fun onPackageRemoved(pkg: String) {
        prefs.setAppThermalProfile(pkg, ThermalScenario.MODE_AUTO)
        FrameGeneration.set(this, pkg, on = false, stop = false)
    }

    private fun tellFrames(notice: FrameGenerationRun.Notice) {
        val text =
            when (notice) {
                FrameGenerationRun.Notice.HOT -> R.string.frame_held_hot
                FrameGenerationRun.Notice.SAVER -> R.string.frame_held_saver
                FrameGenerationRun.Notice.LOW_BATTERY -> R.string.frame_held_battery
                FrameGenerationRun.Notice.CRASHED -> R.string.frame_off_crashed
            }
        Toast.makeText(overlayContext, text, Toast.LENGTH_LONG).show()
    }

    companion object {
        // A number a person can read, and no more often than that
        private const val NETWORK_NOTICE_MS = 5_000L
        // How long a game set aside by a locked screen is kept before it is left
        private const val SUSPEND_MS = 5 * 60_000L
        private const val SLOW_READ_EVERY = 5
        private const val TOUCH_HAL_RESTART_MS = 2_000L
        private const val TAG = "ZeroEngine"

        /** Broadcast the Quick Settings tile sends to raise the panel over the running game. */
        const val ACTION_OPEN_PANEL = "com.fakhrads.zeroengine.action.OPEN_PANEL"

        fun start(context: Context) {
            context.startService(Intent(context, EngineService::class.java))
        }

        fun openPanel(context: Context) {
            context.sendBroadcast(Intent(ACTION_OPEN_PANEL).setPackage(context.packageName))
        }
    }
}
