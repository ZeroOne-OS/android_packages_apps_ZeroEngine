/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.engine

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import android.provider.Settings
import android.util.Log
import com.fakhrads.zeroengine.audio.AudioTuning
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

    private var savedPeak = Float.NaN
    private var savedMin = Float.NaN
    private var bypassed = false
    private val resolution by lazy { ResolutionScale(app) }

    fun apply(pkg: String) {
        // A rate is per game: 0 means this game keeps whatever Settings holds
        applyRefresh(prefs.refreshRate(pkg))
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

    private fun applyRefresh(hz: Float) {
        if (hz <= 0f) return
        if (savedPeak.isNaN()) savedPeak = Settings.System.getFloat(resolver, PEAK, -1f)
        if (savedMin.isNaN()) savedMin = Settings.System.getFloat(resolver, MIN_RATE, -1f)
        runCatching {
            // Both ends, so the panel actually holds that rate instead of dropping when idle
            Settings.System.putFloat(resolver, MIN_RATE, hz)
            Settings.System.putFloat(resolver, PEAK, hz)
        }
            .onFailure { Log.w(TAG, "Cannot set the refresh rate", it) }
    }

    private fun restoreRefresh() {
        if (savedPeak.isNaN() && savedMin.isNaN()) return
        val peak = savedPeak
        val min = savedMin
        savedPeak = Float.NaN
        savedMin = Float.NaN
        runCatching {
            if (!peak.isNaN() && peak > 0f) Settings.System.putFloat(resolver, PEAK, peak)
            if (!min.isNaN() && min > 0f) Settings.System.putFloat(resolver, MIN_RATE, min)
        }
            .onFailure { Log.w(TAG, "Cannot restore the refresh rate", it) }
    }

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

    private companion object {
        const val TAG = "ZeroEngineTuning"
        const val PEAK = "peak_refresh_rate"
        const val MIN_RATE = "min_refresh_rate"

    }
}
