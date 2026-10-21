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
import android.os.PowerManager
import android.util.Log
import android.view.Display
import com.fakhrads.zeroengine.games.GameDetector
import com.fakhrads.zeroengine.games.GameModes
import com.fakhrads.zeroengine.games.GameRegistry
import com.fakhrads.zeroengine.games.Profile
import com.fakhrads.zeroengine.thermal.ThermalScenario
import com.fakhrads.zeroengine.touch.Touch

/**
 * Follows the foreground app and sets the thermal scenario for it, and while a game is in front
 * its touch game mode, tuning and game mode profile. Everything runs on one thread.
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

    private var foreground: String? = null
    private var activeGame: String? = null
    private var touchActive = false
    private var rotation = -1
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
                handler.post { onPackageAdded(pkg) }
            }
        }

    private val prefsListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            handler.post {
                when {
                    key == EnginePrefs.KEY_THERMAL_MODE -> update()
                    key != null && activeGame?.let { EnginePrefs.isTouchKey(key, it) } == true ->
                        activeGame?.let(::applyTouch)
                }
            }
        }

    private val displayListener =
        object : DisplayManager.DisplayListener {
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY && touchActive) updateRotation()
            }

            override fun onDisplayAdded(displayId: Int) {}

            override fun onDisplayRemoved(displayId: Int) {}
        }

    override fun onCreate() {
        super.onCreate()
        Touch.attach(this)
        prefs = EnginePrefs(this)
        registry = GameRegistry(this)
        detector = GameDetector(this)
        gameModes = GameModes(this)
        power = getSystemService(PowerManager::class.java)
        keyguard = getSystemService(KeyguardManager::class.java)
        displays = getSystemService(DisplayManager::class.java)
        thread = HandlerThread(TAG).apply { start() }
        handler = Handler(thread.looper)
        watcher = ForegroundWatcher(this, handler, ::onForeground)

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
            IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply { addDataScheme("package") },
            null,
            handler,
            RECEIVER_NOT_EXPORTED,
        )
        gameListObserver = registry.observe(handler) { update() }
        EnginePrefs.store(this).registerOnSharedPreferenceChangeListener(prefsListener)
        displays.registerDisplayListener(displayListener, handler)

        handler.post {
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
        registry.unobserve(gameListObserver)
        EnginePrefs.store(this).unregisterOnSharedPreferenceChangeListener(prefsListener)
        displays.unregisterDisplayListener(displayListener)
        // On the engine thread, so it cannot race an update that is still running
        handler.post { leaveGame() }
        thread.quitSafely()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun onForeground(pkg: String?) {
        foreground = pkg
        update()
    }

    private fun update() {
        // Nothing is in front while the screen is off or locked
        val awake = power.isInteractive && !keyguard.isKeyguardLocked
        val pkg = foreground?.takeIf { awake }
        val profile = pkg?.let(registry::profile)
        val game = pkg?.takeIf { profile != null }

        ThermalScenario.apply(
            when (prefs.thermalMode) {
                ThermalScenario.MODE_NORMAL -> ThermalScenario.NORMAL
                ThermalScenario.MODE_GAME -> ThermalScenario.GAME
                ThermalScenario.MODE_NO_LIMITS ->
                    if (power.isInteractive) ThermalScenario.NO_LIMITS else ThermalScenario.NORMAL
                else -> ThermalScenario.forApp(this, pkg, profile)
            }
        )

        if (game != activeGame) {
            leaveGame()
            if (game != null) enterGame(game)
        }
        if (game != null && profile != null) gameModes.apply(game, profile)
    }

    private fun enterGame(pkg: String) {
        Log.i(TAG, "Game $pkg")
        activeGame = pkg
        applyTouch(pkg)
    }

    private fun leaveGame() {
        val game = activeGame ?: return
        Log.i(TAG, "Left $game")
        activeGame = null
        setTouch(false)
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
        if (enabled) {
            savedTuning =
                (Touch.TUNING.keys + Touch.EXPERT_MODE)
                    .mapNotNull { mode -> Touch.queryMode(mode).cur?.let { mode to it } }
                    .toMap()
            Touch.setGameMode(true)
            rotation = -1
            updateRotation()
        } else {
            Touch.setGameMode(false)
            savedTuning.forEach { (mode, value) -> Touch.setTuning(mode, value) }
            savedTuning = emptyMap()
        }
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

    companion object {
        private const val TAG = "ZeroEngine"

        fun start(context: Context) {
            context.startService(Intent(context, EngineService::class.java))
        }
    }
}
