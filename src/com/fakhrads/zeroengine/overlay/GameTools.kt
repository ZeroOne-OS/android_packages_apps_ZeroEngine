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
import com.android.axion.platform.AxPlatformClient
import com.android.internal.util.ScreenshotHelper
import java.io.File

/** What the game panel's buttons do, and what it shows. */
class GameTools(private val context: Context, private val handler: Handler) {

    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val platform = AxPlatformClient.getInstance()
    private val statusBar = context.getSystemService(StatusBarManager::class.java)
    private var platformReady = false

    // Do not disturb and brightness as they were before ZeroEngine changed them; null when it
    // did not change them
    private var dndBefore: Int? = null
    private var brightnessModeBefore: Int? = null

    fun takeScreenshot() {
        ScreenshotHelper(context).takeScreenshot(
            WindowManager.ScreenshotSource.SCREENSHOT_OTHER,
            handler,
            null,
        )
    }

    /** Starts or stops SystemUI's screen recorder. */
    fun toggleScreenRecord() {
        if (!platformReady) {
            platform.init(context)
            platformReady = true
        }
        platform.toggle(AxPlatformClient.FEATURE_SCREEN_RECORD)
    }

    val dndOn: Boolean
        get() = notifications.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL

    fun setDnd(on: Boolean) {
        if (on == dndOn) return
        if (on) {
            dndBefore = dndBefore ?: notifications.currentInterruptionFilter
            notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        } else {
            notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            dndBefore = null
        }
    }

    /** Puts do not disturb back the way it was, when ZeroEngine turned it on. */
    fun restoreDnd() {
        val before = dndBefore ?: return
        dndBefore = null
        if (dndOn) notifications.setInterruptionFilter(before)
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

    fun releaseLocks() = applyLocks(false, false)

    /**
     * The status bar keeps one set of flags per caller, so both locks go in together. The flags
     * belong to this process: the status bar drops them if ZeroEngine dies.
     */
    private fun applyLocks(statusBarLock: Boolean, navigationLock: Boolean) {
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

    /** The board temperature the thermal engine and the touch boost go by, in degrees Celsius. */
    fun boardTemperature(): Float? =
        try {
            File(BOARD_TEMP).readText().trim().toInt() / 1000f
        } catch (e: Exception) {
            Log.w(TAG, "Cannot read $BOARD_TEMP: ${e.message}")
            null
        }

    companion object {
        private const val TAG = "ZeroEngineTools"
        private const val BOARD_TEMP = "/sys/devices/virtual/thermal/thermal_message/board_sensor_temp"
    }
}
