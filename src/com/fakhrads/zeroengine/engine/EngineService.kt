/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.engine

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
import android.util.Log
import android.view.Display
import android.view.WindowManager
import lineageos.providers.LineageSettings
import com.fakhrads.zeroengine.danmaku.DanmakuManager
import com.fakhrads.zeroengine.floating.FloatingWindows
import com.fakhrads.zeroengine.games.GameDetector
import com.fakhrads.zeroengine.games.GameModes
import com.fakhrads.zeroengine.games.GameRegistry
import com.fakhrads.zeroengine.games.Profile
import com.fakhrads.zeroengine.kprofiles.KProfiles
import com.fakhrads.zeroengine.overlay.GameOverlay
import com.fakhrads.zeroengine.overlay.GameTools
import com.fakhrads.zeroengine.thermal.ThermalScenario
import com.fakhrads.zeroengine.touch.Touch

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
    private val main = Handler(Looper.getMainLooper())
    private lateinit var tools: GameTools
    private lateinit var overlay: GameOverlay

    private var foreground: Foreground? = null
    private var activeTask = -1
    private var activeGame: String? = null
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
            override fun onReceive(context: Context, intent: Intent) = watcher.schedule()
        }

    private val packageReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val pkg = intent.data?.schemeSpecificPart ?: return
                if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
                when (intent.action) {
                    Intent.ACTION_PACKAGE_ADDED -> handler.post { onPackageAdded(pkg) }
                    Intent.ACTION_PACKAGE_FULLY_REMOVED -> handler.post { onPackageRemoved(pkg) }
                }
            }
        }

    private val floatingReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val pkg = intent.getStringExtra("packageName") ?: return
                if (pkg.isNotEmpty()) {
                    val cls = intent.getStringExtra("activityName") ?: ""
                    val lmoIntent = Intent("com.libremobileos.freeform.START_FREEFORM").apply {
                        setPackage("com.libremobileos.freeform")
                        putExtra("packageName", pkg)
                        if (cls.isNotEmpty()) {
                            putExtra("activityName", cls)
                        }
                    }
                    context.sendBroadcast(lmoIntent)
                }
            }
        }

    private val prefsListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            handler.post {
                when {
                    key == EnginePrefs.KEY_THERMAL_MODE ||
                        (key != null && key.startsWith(EnginePrefs.PREFIX_APP_THERMAL)) -> update()
                    key == EnginePrefs.KEY_KPROFILES_MODE -> updateKProfiles()
                    key == EnginePrefs.KEY_OVERLAY -> activeGame?.let(::showOverlay)
                    key != null && activeGame?.let { EnginePrefs.isTouchKey(key, it) } == true ->
                        activeGame?.let(::applyTouch)
                }
            }
        }

    private val displayListener =
        object : DisplayManager.DisplayListener {
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY && (touchActive || highRateEverywhere)) {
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
        tools = GameTools(windowContext, main)
        // A lock left by a ZeroEngine that died in a game is not ours to keep
        tools.releaseLocks()
        val floating = FloatingWindows(windowContext)
        floating.enableFreeform()
        overlay = GameOverlay(windowContext, prefs, registry, tools, floating)
        DanmakuManager.init(windowContext)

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
            floatingReceiver,
            IntentFilter("com.fakhrads.zeroengine.action.OPEN_FLOATING"),
            null,
            handler,
            RECEIVER_EXPORTED,
        )
        gameListObserver = registry.observe(handler) { update() }
        highRateObserver =
            object : ContentObserver(handler) {
                override fun onChange(selfChange: Boolean) = updateHighRateEverywhere()
            }
        contentResolver.registerContentObserver(
            LineageSettings.System.getUriFor(LineageSettings.System.HIGH_TOUCH_POLLING_RATE_ENABLE),
            false,
            highRateObserver,
        )
        EnginePrefs.store(this).registerOnSharedPreferenceChangeListener(prefsListener)
        displays.registerDisplayListener(displayListener, handler)

        handler.post {
            updateHighRateEverywhere()
            scanOnce()
            registry.games().keys.forEach(gameModes::configure)
        }
        watcher.start()
        Log.i(TAG, "Started")
    }

    override fun onDestroy() {
        watcher.stop()
        unregisterReceiver(screenReceiver)
        unregisterReceiver(packageReceiver)
        unregisterReceiver(floatingReceiver)
        registry.unobserve(gameListObserver)
        contentResolver.unregisterContentObserver(highRateObserver)
        EnginePrefs.store(this).unregisterOnSharedPreferenceChangeListener(prefsListener)
        displays.unregisterDisplayListener(displayListener)
        // On the engine thread, so it cannot race an update that is still running
        handler.post {
            leaveGame()
            if (!highRateEverywhere) Touch.setSuperReport(false)
            ThermalScenario.apply(ThermalScenario.NORMAL)
        }
        thread.quitSafely()
        main.post { overlay.hide() }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun onForeground(top: Foreground?) {
        foreground = top
        update()
    }

    private fun update() {
        // Nothing is in front while the screen is off or locked
        val awake = power.isInteractive && !keyguard.isKeyguardLocked
        val top = foreground?.takeIf { awake }
        val pkg = top?.pkg
        val profile = pkg?.let(registry::profile)
        val game = pkg?.takeIf { profile != null }
        val task = top?.taskId ?: -1
        val appThermal = pkg?.let { prefs.appThermalProfile(it) } ?: ThermalScenario.MODE_AUTO

        val scenario = when {
            prefs.thermalMode != ThermalScenario.MODE_AUTO ->
                ThermalScenario.modeToScenario(prefs.thermalMode, power.isInteractive)
            appThermal != ThermalScenario.MODE_AUTO ->
                ThermalScenario.modeToScenario(appThermal, power.isInteractive)
            else -> ThermalScenario.forApp(this, pkg, profile)
        }
        ThermalScenario.apply(scenario)

        updateKProfiles(profile, appThermal)

        if (game != activeGame) {
            leaveGame()
            if (game != null) enterGame(game, task)
        } else if (game != null && task != activeTask) {
            activeTask = task
            showOverlay(game)
        }
        if (game != null && profile != null) gameModes.apply(game, profile)
        applyReportRate()
    }

    private fun updateKProfiles(
        profile: Profile? = null,
        appThermal: String = ThermalScenario.MODE_AUTO
    ) {
        val mode = when {
            prefs.thermalMode != ThermalScenario.MODE_AUTO ->
                modeToKProfiles(prefs.thermalMode) ?: prefs.kprofilesMode
            appThermal != ThermalScenario.MODE_AUTO ->
                modeToKProfiles(appThermal) ?: prefs.kprofilesMode
            profile == Profile.PERFORMANCE -> KProfiles.MODE_HIGH_PERFORMANCE
            profile == Profile.BATTERY -> KProfiles.MODE_BATTERY
            profile == Profile.BALANCED -> KProfiles.MODE_BALANCED
            else -> prefs.kprofilesMode
        }
        KProfiles.setMode(mode)
    }

    private fun modeToKProfiles(mode: String): String? =
        when (mode) {
            ThermalScenario.MODE_BYPASS,
            ThermalScenario.MODE_NO_LIMITS -> KProfiles.MODE_ULTRA_HIGH_PERFORMANCE
            ThermalScenario.MODE_PERFORMANCE,
            ThermalScenario.MODE_GAME -> KProfiles.MODE_HIGH_PERFORMANCE
            ThermalScenario.MODE_NORMAL_PLUS -> KProfiles.MODE_BALANCED
            ThermalScenario.MODE_NORMAL -> KProfiles.MODE_BATTERY
            ThermalScenario.MODE_ULTRA_COOL -> KProfiles.MODE_COOL_BATTERY
            else -> null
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
        activeGame = pkg
        activeTask = taskId
        applyTouch(pkg)
        val autoDnd = prefs.autoDnd
        val lockStatusBar = prefs.autoLockStatusBar
        val lockNavigation = prefs.autoLockNavigation
        main.post {
            if (autoDnd) tools.setDnd(true)
            if (lockStatusBar) tools.setStatusBarLocked(true)
            if (lockNavigation) tools.setNavigationLocked(true)
        }
        DanmakuManager.get()?.onGameEntered(pkg)
        showOverlay(pkg)
    }

    private fun leaveGame() {
        val game = activeGame ?: return
        Log.i(TAG, "Left $game")
        activeGame = null
        activeTask = -1
        setTouch(false)
        DanmakuManager.get()?.onGameLeft()
        main.post {
            overlay.hide()
            // What the game changed goes back; a DND or brightness lock set by hand too
            tools.restoreDnd()
            tools.restoreBrightness()
            tools.releaseLocks()
        }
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
            return
        }
        Touch.setTuning(Touch.EXPERT_MODE, 0)
        Touch.TUNING.keys.forEach { mode -> Touch.setTuning(mode, prefs.tuning(pkg, mode)) }
    }

    private fun setTouch(enabled: Boolean) {
        if (enabled == touchActive) return
        touchActive = enabled
        // Game mode sets the report rate with it, so it is sent again after the game
        reportRate = null
        if (enabled) {
            savedTuning =
                (Touch.TUNING.keys + Touch.EXPERT_MODE)
                    .mapNotNull { mode -> Touch.queryMode(mode).cur?.let { mode to it } }
                    .toMap()
            Touch.setGameMode(true)
            rotation = -1
            updateRotation()
        } else {
            if (!highRateEverywhere) Touch.setGameMode(false)
            savedTuning.forEach { (mode, value) -> Touch.setTuning(mode, value) }
            savedTuning = emptyMap()
        }
    }

    /** The touch HAL sets the touch mode itself; this follows it and keeps the edges right. */
    private fun updateHighRateEverywhere() {
        val enabled =
            LineageSettings.System.getInt(
                contentResolver,
                LineageSettings.System.HIGH_TOUCH_POLLING_RATE_ENABLE,
                0,
            ) == 1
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

    /** Adds the games installed before ZeroEngine, once. */
    private fun scanOnce() {
        if (prefs.scanned) return
        val found = detector.installedGames().filter { !registry.isGame(it) && !registry.isDenied(it) }
        found.forEach { registry.put(it, Profile.DEFAULT) }
        Log.i(TAG, "Scan added ${found.size} games")
        prefs.scanned = true
    }

    // The framework adds new CATEGORY_GAME installs; this covers the games found by their engine
    private fun onPackageAdded(pkg: String) {
        if (!registry.autoDetect || registry.isGame(pkg) || registry.isDenied(pkg)) return
        if (detector.isGame(pkg)) {
            registry.put(pkg, Profile.DEFAULT)
            gameModes.configure(pkg)
        }
    }

    private fun onPackageRemoved(pkg: String) {
        prefs.setAppThermalProfile(pkg, ThermalScenario.MODE_AUTO)
    }

    companion object {
        private const val TAG = "ZeroEngine"

        fun start(context: Context) {
            context.startService(Intent(context, EngineService::class.java))
        }
    }
}
