/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.overlay

import android.app.NotificationManager
import android.app.StatusBarManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Handler
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import com.android.internal.util.ScreenshotHelper
import com.fakhrads.zeroengine.danmaku.DanmakuManager
import com.fakhrads.zeroengine.device.DeviceConfig
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.platform.RomPlatform
import java.io.File

/** What the game panel's buttons do, and what it shows. */
class GameTools(private val context: Context, private val handler: Handler) {

    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val statusBar = context.getSystemService(StatusBarManager::class.java)

    // Do not disturb and brightness as they were before ZeroEngine changed them; null when it
    // did not change them. Both are settings that outlive this process, so the values are also on
    // disk, like the gesture lock's, for [repairLeaked] after an engine that died in a game.
    private var dndBefore: Int? = null
    private var brightnessModeBefore: Int? = null

    fun takeScreenshot() {
        ScreenshotHelper(context).takeScreenshot(
            WindowManager.ScreenshotSource.SCREENSHOT_OTHER,
            handler,
            null,
        )
    }

    val dndOn: Boolean
        get() = notifications.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL

    fun setDnd(on: Boolean) {
        if (on == dndOn) {
            DanmakuManager.get()?.onDndChanged(on)
            return
        }
        if (on) {
            if (dndBefore == null) {
                dndBefore = notifications.currentInterruptionFilter
                remember(KEY_DND_BEFORE, dndBefore)
            }
            notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        } else {
            notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            dndBefore = null
            remember(KEY_DND_BEFORE, null)
        }
        DanmakuManager.get()?.onDndChanged(on)
    }

    /** Puts do not disturb back the way it was, when ZeroEngine turned it on. */
    fun restoreDnd() {
        val before = dndBefore ?: return
        dndBefore = null
        if (dndOn) notifications.setInterruptionFilter(before)
        remember(KEY_DND_BEFORE, null)
        DanmakuManager.get()?.onDndChanged(false)
    }

    /**
     * Puts back the do not disturb and brightness mode an engine that died in a game left
     * changed. Called once when the engine starts, before a game is entered: a game still in front
     * then turns them on again, with the right values to return to.
     */
    fun repairLeaked() {
        val store = EnginePrefs.store(context)
        if (store.contains(KEY_DND_BEFORE)) {
            val before = store.getInt(KEY_DND_BEFORE, NotificationManager.INTERRUPTION_FILTER_ALL)
            runCatching { if (dndOn) notifications.setInterruptionFilter(before) }
                .onFailure { Log.w(TAG, "Cannot put do not disturb back: ${it.message}") }
            remember(KEY_DND_BEFORE, null)
            Log.i(TAG, "Put back the do not disturb a game left behind")
        }
        if (store.contains(KEY_BRIGHTNESS_BEFORE)) {
            val before = store.getInt(KEY_BRIGHTNESS_BEFORE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            runCatching {
                    Settings.System.putInt(
                        context.contentResolver,
                        Settings.System.SCREEN_BRIGHTNESS_MODE,
                        before,
                    )
                }
                .onFailure { Log.w(TAG, "Cannot put the brightness mode back: ${it.message}") }
            remember(KEY_BRIGHTNESS_BEFORE, null)
            Log.i(TAG, "Put back the brightness mode a game left behind")
        }
    }

    /** On disk before the setting changes, so a process that dies right after keeps the value. */
    private fun remember(key: String, value: Int?) {
        EnginePrefs.store(context)
            .edit()
            .apply { if (value == null) remove(key) else putInt(key, value) }
            .commit()
    }

    /**
     * Whether the notification shade and quick settings are locked, so a swipe from the top edge
     * does nothing.
     */
    var statusBarLocked = false
        private set

    /** Whether back, home, recents and the assistant are locked, buttons and gestures alike. */
    var navigationLocked = false
        private set

    fun setStatusBarLocked(locked: Boolean) {
        if (locked == statusBarLocked) return
        applyLocks(locked, navigationLocked)
    }

    fun setNavigationLocked(locked: Boolean) {
        if (locked == navigationLocked) return
        applyLocks(statusBarLocked, locked)
    }

    // The locks set aside while the screen is locked, put back when the game comes back
    private var heldLocks: Pair<Boolean, Boolean>? = null

    fun releaseLocks() {
        heldLocks = null
        applyLocks(false, false)
    }

    /**
     * Lifts the locks for the lock screen, where a closed shade would hide the notifications,
     * and keeps them for [resumeLocks].
     */
    fun suspendLocks() {
        if (heldLocks != null || !(statusBarLocked || navigationLocked)) return
        heldLocks = statusBarLocked to navigationLocked
        applyLocks(false, false)
    }

    /** Puts back the locks [suspendLocks] lifted. */
    fun resumeLocks() {
        val (statusBarLock, navigationLock) = heldLocks ?: return
        heldLocks = null
        applyLocks(statusBarLock, navigationLock)
    }

    /**
     * The status bar keeps one set of flags per caller, so both locks go in together. The flags
     * belong to this process: the status bar drops them if ZeroEngine dies.
     *
     * The flags only close the shade and the buttons. A swipe from an edge still slides the system
     * bars in over a game, which the window manager decides, so [setGestureLock] stops that too.
     */
    private fun applyLocks(statusBarLock: Boolean, navigationLock: Boolean) {
        setGestureLock(statusBarLock || navigationLock)
        var flags = StatusBarManager.DISABLE_NONE
        var flags2 = StatusBarManager.DISABLE2_NONE
        if (statusBarLock) {
            flags = flags or StatusBarManager.DISABLE_EXPAND
            flags2 =
                flags2 or
                    StatusBarManager.DISABLE2_NOTIFICATION_SHADE or
                    StatusBarManager.DISABLE2_QUICK_SETTINGS
        }
        if (navigationLock) {
            flags =
                flags or
                    StatusBarManager.DISABLE_BACK or
                    StatusBarManager.DISABLE_HOME or
                    StatusBarManager.DISABLE_RECENT or
                    StatusBarManager.DISABLE_SEARCH
        }
        try {
            statusBar.disable(flags)
            statusBar.disable2(flags2)
            statusBarLocked = statusBarLock
            navigationLocked = navigationLock
        } catch (e: Exception) {
            Log.w(TAG, "Cannot change the status bar and navigation locks: ${e.message}")
        }
    }

    /**
     * The ROM's edge swipe lock ([RomPlatform.gestureLockSetting]), so the system bars cannot
     * slide in over a game. The setting outlives this process, so what it was before is kept in
     * the preferences, and the engine puts it back when it starts again.
     */
    private fun setGestureLock(locked: Boolean) {
        val setting = RomPlatform.gestureLockSetting ?: return
        try {
            writeGestureLock(setting, locked)
        } catch (e: Exception) {
            Log.w(TAG, "Cannot change $setting: ${e.message}")
        }
    }

    private fun writeGestureLock(setting: String, locked: Boolean) {
        val store = EnginePrefs.store(context)
        val resolver = context.contentResolver
        val before = store.getInt(KEY_GESTURE_LOCK_BEFORE, NOT_LOCKED)
        if (locked) {
            if (before == NOT_LOCKED) {
                store.edit().putInt(KEY_GESTURE_LOCK_BEFORE, RomPlatform.gestureLock(resolver)).apply()
            }
            RomPlatform.setGestureLock(resolver, 1)
            return
        }
        if (before == NOT_LOCKED) return
        RomPlatform.setGestureLock(resolver, before)
        store.edit().putInt(KEY_GESTURE_LOCK_BEFORE, NOT_LOCKED).apply()
    }

    /** Locked brightness: automatic brightness off, at the level it has now. */
    val brightnessLocked: Boolean
        get() = brightnessModeBefore != null

    fun setBrightnessLocked(locked: Boolean) {
        val resolver = context.contentResolver
        if (locked && brightnessModeBefore == null) {
            brightnessModeBefore =
                Settings.System.getInt(
                    resolver,
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
                )
            remember(KEY_BRIGHTNESS_BEFORE, brightnessModeBefore)
            Settings.System.putInt(
                resolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
            )
        } else if (!locked) {
            restoreBrightness()
        }
    }

    fun restoreBrightness() {
        val before = brightnessModeBefore ?: return
        brightnessModeBefore = null
        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, before)
        remember(KEY_BRIGHTNESS_BEFORE, null)
    }

    /** Battery level in percent, and its temperature in degrees Celsius. */
    fun battery(): Pair<Int, Float>? {
        val intent =
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val temperature = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        if (level < 0 || temperature == Int.MIN_VALUE) return null
        return level * 100 / scale to temperature / 10f
    }

    fun isCharging(): Boolean =
        (context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0

    /** The board temperature the thermal engine and the touch boost go by, in degrees Celsius. */
    fun boardTemperature(): Float? =
        try {
            File(DeviceConfig.boardTempPath).readText().trim().toInt() / 1000f
        } catch (e: Exception) {
            // Once: a node that is missing stays missing, and this is asked every few seconds
            if (!boardTempWarned) Log.w(TAG, "Cannot read ${DeviceConfig.boardTempPath}: ${e.message}")
            boardTempWarned = true
            null
        }

    @Volatile private var boardTempWarned = false

    companion object {
        private const val TAG = "ZeroEngineTools"
        private const val KEY_GESTURE_LOCK_BEFORE = "gesture_lock_before"
        private const val KEY_DND_BEFORE = "dnd_before"
        private const val KEY_BRIGHTNESS_BEFORE = "brightness_mode_before"
        private const val NOT_LOCKED = -1
    }
}
