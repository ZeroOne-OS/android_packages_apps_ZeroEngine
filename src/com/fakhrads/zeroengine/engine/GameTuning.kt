/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.engine

import android.app.ActivityManager
import android.content.ContentResolver
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Process
import android.provider.Settings
import android.util.Log
import android.view.Display
import com.fakhrads.zeroengine.audio.AudioTuning
import com.fakhrads.zeroengine.games.GameRegistry
import com.fakhrads.zeroengine.games.Profile
import com.fakhrads.zeroengine.ui.charging.ProviderChargingControl

/**
 * What a game gets beyond its CPU and GPU profile: the refresh rate it wants, memory freed before
 * the match, and charging bypassed so the battery does not heat the SoC up.
 *
 * Everything applied here is put back when the game leaves; a setting left behind by a crashed
 * engine is the one bug this class must not have.
 */
class GameTuning(context: Context, private val prefs: EnginePrefs) {

    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val charging by lazy { ProviderChargingControl(app) }
    private val audio by lazy { AudioTuning(app) }
    private val registry = GameRegistry(app)

    private var savedPeak: Float? = null
    private var savedMin: Float? = null
    // Whether the two above are a real snapshot: an unset setting reads as null and must go back to
    // unset, not to the rate the game left behind.
    private var savedRates = false
    private var bypassed = false
    private val resolution by lazy { ResolutionScale(app) }

    fun apply(pkg: String) {
        // A rate is per game: 0 means this game keeps whatever Settings holds, and the switch turns
        // the whole per game rate off for anyone who would rather pick it once in Settings.
        applyRefresh(gameRate(pkg))
        if (prefs.autoBoost) freeMemory()
        val scale = prefs.resolutionScale(pkg)
        if (scale < 0.99f) resolution.apply(scale)
        if (prefs.autoBypassCharging) bypassed = charging.setBypass(true) == null
        // The preset is per game, so it is applied on entry and dropped on exit
        audio.attachPreset(prefs.audioPreset(pkg))
    }

    fun restore() {
        restoreRefresh()
        resolution.restore()
        audio.detach()
        if (bypassed) {
            charging.setBypass(false)
            bypassed = false
        }
    }

    /**
     * The rate this game runs at: what the picker says, or the profile's step when the picker says
     * "follow the system".
     *
     * 0 used to mean "whatever Settings holds", which on this panel is 120 Hz everywhere, so every
     * profile below Performance ran the panel flat out for no reason. 90 Hz and 60 Hz are both real
     * modes of this display; that is the whole ladder below Performance.
     */
    private fun gameRate(pkg: String): Float {
        if (!prefs.refreshRatePerGame) return 0f
        val chosen = prefs.refreshRate(pkg)
        if (chosen > 0f) return chosen
        val profile = registry.profile(pkg) ?: Profile.DEFAULT
        // A step for each profile below Performance, so the picker's "follow the system" is not the
        // same answer everywhere. Performance is the one that must not be held back.
        val step = when (profile) {
            Profile.BATTERY -> BATTERY_HZ
            Profile.BALANCED -> BALANCED_HZ
            else -> 0f
        }
        // Only a rate this panel actually has; a device without a 90 Hz mode keeps "follow system"
        return if (step > 0f && supports(step)) step else 0f
    }

    private fun supports(hz: Float): Boolean =
        runCatching {
                app.getSystemService(DisplayManager::class.java)
                    ?.getDisplay(Display.DEFAULT_DISPLAY)
                    ?.supportedModes
                    ?.any { kotlin.math.abs(it.refreshRate - hz) < 1f } == true
            }
            .getOrDefault(false)

    private fun applyRefresh(hz: Float) {
        if (hz <= 0f) return
        if (!savedRates) {
            savedPeak = readRate(PEAK)
            savedMin = readRate(MIN_RATE)
            savedRates = true
            // On disk as well as in memory. The engine is started by the framework and killed by
            // it too; a rate this app wrote would then outlive the snapshot that knew how to put it
            // back, and the panel would stay pinned at the game's rate for good.
            rememberRate(app, savedPeak, savedMin)
        }
        runCatching {
            // Both ends, so the panel actually holds that rate instead of dropping when idle
            Settings.System.putFloat(resolver, MIN_RATE, hz)
            Settings.System.putFloat(resolver, PEAK, hz)
        }
            .onFailure { Log.w(TAG, "Cannot set the refresh rate", it) }
    }

    private fun restoreRefresh() {
        if (!savedRates) return
        val peak = savedPeak
        val min = savedMin
        savedRates = false
        savedPeak = null
        savedMin = null
        runCatching {
            writeRateStatic(resolver, PEAK, peak)
            writeRateStatic(resolver, MIN_RATE, min)
            forgetRate(app)
        }
            .onFailure { Log.w(TAG, "Cannot restore the refresh rate", it) }
    }

    /**
     * A rate the app wrote has to leave no trace. Writing back a value that was never there is not
     * enough: an unset setting reads as null, and the only way back to unset is to delete the row,
     * otherwise the game's rate stays the phone's rate after it exits.
     */
    private fun readRate(key: String): Float? = runCatching { Settings.System.getFloat(resolver, key) }.getOrNull()

    fun freeMemory() {
        val manager = app.getSystemService(ActivityManager::class.java) ?: return
        val processes = runCatching { manager.runningAppProcesses }.getOrNull() ?: return
        var freed = 0
        for (info in processes) {
            if (info.uid == Process.SYSTEM_UID || info.uid == Process.myUid()) continue
            if (info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) {
                continue
            }
            for (pkg in info.pkgList ?: emptyArray()) {
                if (runCatching { manager.killBackgroundProcesses(pkg) }.isSuccess) freed++
            }
        }
        Log.i(TAG, "Freed $freed background packages")
    }

    companion object {
        private const val TAG = "ZeroEngineTuning"
        const val PEAK = "peak_refresh_rate"
        // What "follow the system" means per profile: Battery matches the 60 fps cap the game mode
        // already asks of the game, Balanced takes the middle mode of this panel.
        const val BALANCED_HZ = 90f
        const val BATTERY_HZ = 60f
        const val MIN_RATE = "min_refresh_rate"

        // The snapshot, written before the game's rate replaces it and cleared once it is back
        const val KEY_SAVED_SET = "rate_saved_set"
        const val KEY_SAVED_PEAK = "rate_saved_peak"
        const val KEY_SAVED_MIN = "rate_saved_min"

        private fun rememberRate(context: Context, peak: Float?, min: Float?) {
            val store = EnginePrefs.store(context)
            store
                .edit()
                .putBoolean(KEY_SAVED_SET, true)
                .putString(KEY_SAVED_PEAK, peak?.toString())
                .putString(KEY_SAVED_MIN, min?.toString())
                .apply()
        }

        private fun forgetRate(context: Context) {
            EnginePrefs.store(context)
                .edit()
                .remove(KEY_SAVED_SET)
                .remove(KEY_SAVED_PEAK)
                .remove(KEY_SAVED_MIN)
                .apply()
        }

        /**
         * Put back a rate whose restore never ran, because the engine was killed while a game held
         * it. Only a snapshot this app wrote is acted on: a rate the user picked in Settings is not
         * ours to change back.
         */
        fun repairLeakedRate(context: Context) {
            val store = EnginePrefs.store(context)
            if (!store.getBoolean(KEY_SAVED_SET, false)) return
            val resolver = context.applicationContext.contentResolver
            val peak = store.getString(KEY_SAVED_PEAK, null)?.toFloatOrNull()
            val min = store.getString(KEY_SAVED_MIN, null)?.toFloatOrNull()
            runCatching {
                    writeRateStatic(resolver, PEAK, peak)
                    writeRateStatic(resolver, MIN_RATE, min)
                }
                .onSuccess { Log.i(TAG, "Put back a refresh rate a game left behind") }
                .onFailure { Log.w(TAG, "Cannot put back the refresh rate", it) }
            forgetRate(context)
        }

        fun writeRateStatic(target: ContentResolver, key: String, value: Float?) {
            if (value != null) Settings.System.putFloat(target, key, value)
            else Settings.System.putString(target, key, null)
        }
    }
}
