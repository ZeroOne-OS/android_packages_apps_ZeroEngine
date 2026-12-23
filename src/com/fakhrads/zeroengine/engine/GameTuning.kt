/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.engine

import android.app.ActivityManager
import android.app.GameManager
import android.content.ContentResolver
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Process
import android.provider.Settings
import android.util.Log
import android.view.Display
import com.fakhrads.zeroengine.audio.AudioTuning
import com.fakhrads.zeroengine.games.FrameGeneration
import com.fakhrads.zeroengine.games.GameModes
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
    private val audio by lazy { AudioTuning() }
    private val registry = GameRegistry(app)

    private var savedPeak: Float? = null
    private var savedMin: Float? = null
    // What this class actually wrote. The restore only puts back a setting that still holds our
    // value: if something else changed it while the game was running, that is the newer intent and
    // overwriting it with a snapshot from before the game started would be wrong.
    private var wrotePeak: Float? = null
    private var wroteMin: Float? = null
    // Whether the two above are a real snapshot: an unset setting reads as null and must go back to
    // unset, not to the rate the game left behind.
    private var savedRates = false
    // Whether the game's battery hold is on because this class asked for it
    private var bypassed = false
    // A release that failed and has to be asked again; KEY_BYPASS_HELD stays set meanwhile
    @Volatile private var releasePending = false

    fun apply(pkg: String) {
        // A rate is per game: 0 means this game keeps whatever Settings holds, and the switch turns
        // the whole per game rate off for anyone who would rather pick it once in Settings.
        applyRefresh(gameRate(pkg))
        if (prefs.autoBoost) freeMemory()
        if (prefs.autoBypassCharging) holdBypass()
        // The preset is per game, so it is applied on entry and dropped on exit
        applyAudio(pkg)
    }

    /**
     * What a profile change while [pkg] runs moves: the refresh rate. The rest of [apply] is for
     * entering a game; run again it detached and reattached the audio effects and killed the
     * background apps a second time on every profile switch.
     */
    fun reapply(pkg: String) {
        val hz = gameRate(pkg)
        // A profile that follows the system gives the panel back its own rate, instead of keeping
        // the one the previous profile set
        if (hz > 0f) applyRefresh(hz) else restoreRefresh()
    }

    /**
     * The audio preset of [pkg], also when it is changed while the game runs. This class is the
     * one owner of the effects on the global output: the panel once kept a second set of its own,
     * which restore() never saw, so a preset picked over a game stayed on every sound afterwards.
     */
    fun applyAudio(pkg: String) {
        audio.attachPreset(prefs.audioPreset(pkg))
    }

    /**
     * Put back what an engine that died in a game left applied. Its restore never ran and the
     * snapshot it held in memory is gone, so this goes by what was written to disk. Called once
     * when the engine starts, before the first game is tuned: tuning first would take the leaked
     * state as the one to return to.
     */
    fun repairLeaked() {
        repairLeakedRate(app)
        // The render scale is per game through GameManager now and never leaks; this is a
        // display size the old whole display scale left behind
        ResolutionScale(app).repairLeaked()
        if (EnginePrefs.store(app).getBoolean(KEY_BYPASS_HELD, false)) {
            releasePending = true
            releaseHold()
        }
    }

    /**
     * Holds the battery for the game through BypassCharging's game hold, which leaves the user's
     * stored mode alone. set_bypass used to stand in for it, and with the stored Smart mode it
     * went on charging to the Smart limit through the game. Only a hold this class asked for is
     * let go again, and a mark on disk says so for an engine that dies before it gets there.
     */
    private fun holdBypass() {
        if (bypassed) return
        val store = EnginePrefs.store(app)
        store.edit().putBoolean(KEY_BYPASS_HELD, true).commit()
        bypassed = charging.setGameHold(true) == null
        if (bypassed) {
            releasePending = false
        } else if (!releasePending) {
            store.edit().remove(KEY_BYPASS_HELD).apply()
        }
    }

    /**
     * Lets go of the hold. One that BypassCharging refused or did not answer stays marked and is
     * asked again by [retryBypassRelease]: forgetting it left the battery held for good.
     */
    private fun releaseHold() {
        val error = charging.setGameHold(false)
        if (error == null) {
            releasePending = false
            EnginePrefs.store(app).edit().remove(KEY_BYPASS_HELD).apply()
            Log.i(TAG, "Let go of the game's battery hold")
        } else {
            releasePending = true
            Log.w(TAG, "Cannot let go of the game's battery hold, will ask again: $error")
        }
    }

    /** Asks again for a hold release that failed; the engine calls this on its events. */
    fun retryBypassRelease() {
        if (releasePending && !bypassed) releaseHold()
    }

    fun restore() {
        restoreRefresh()
        audio.detach()
        if (bypassed) {
            bypassed = false
            releaseHold()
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
            // Made frames need the whole panel: 60 shown as 120
            Profile.BALANCED -> if (FrameGeneration.isOn(app, pkg)) 0f else BALANCED_HZ
            else -> 0f
        }
        // Only a rate this panel actually has; a device without a 90 Hz mode keeps "follow system"
        return if (step > 0f && supports(step)) step else 0f
    }

    /**
     * The frame rate [pkg] can reach, for the frame health and the drops: the rate this class
     * gives the panel for it (or the panel's own when it follows the system), capped by the game
     * mode's frame rate cap. It was the display's rate when the first game opened, kept for the
     * life of the process, so a 60 fps Battery game counted every second as a drop under 120.
     */
    fun frameTarget(pkg: String): Float {
        val rate = displayRate(pkg)
        val cap =
            if (registry.profile(pkg)?.gameMode == GameManager.GAME_MODE_BATTERY) GameModes.BATTERY_FPS.toFloat()
            else Float.MAX_VALUE
        return minOf(rate, cap)
    }

    /** The highest rate the panel runs at while [pkg] is in front. */
    fun displayRate(pkg: String): Float = gameRate(pkg).takeIf { it > 0f } ?: panelRate()

    /** The highest rate the panel runs at with no game holding it: the peak setting, or its top mode. */
    private fun panelRate(): Float {
        val top =
            runCatching {
                    app.getSystemService(DisplayManager::class.java)
                        ?.getDisplay(Display.DEFAULT_DISPLAY)
                        ?.supportedModes
                        ?.maxOf { it.refreshRate }
                }
                .getOrNull()
                ?.takeIf { it > 1f } ?: DEFAULT_PANEL_HZ
        val peak = readRate(PEAK)?.takeIf { it > 1f } ?: return top
        return minOf(peak, top)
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
            rememberRate(app, savedPeak, savedMin, hz)
        }
        runCatching {
            // Both ends, so the panel actually holds that rate instead of dropping when idle
            Settings.System.putFloat(resolver, MIN_RATE, hz)
            Settings.System.putFloat(resolver, PEAK, hz)
            wroteMin = hz
            wrotePeak = hz
            // The disk copy follows every write, not just the first: a profile change mid game
            // moves the rate, and a repair that compared against the stale number would refuse to
            // put the pre-game value back and leave the panel pinned.
            markWrote(app, hz)
        }
            .onFailure { Log.w(TAG, "Cannot set the refresh rate", it) }
    }

    private fun restoreRefresh() {
        if (!savedRates) {
            wrotePeak = null
            wroteMin = null
            return
        }
        val peak = savedPeak
        val min = savedMin
        savedRates = false
        savedPeak = null
        savedMin = null
        runCatching {
            if (unchanged(PEAK, wrotePeak)) writeRateStatic(resolver, PEAK, peak)
            if (unchanged(MIN_RATE, wroteMin)) writeRateStatic(resolver, MIN_RATE, min)
            wrotePeak = null
            wroteMin = null
            forgetRate(app)
        }
            .onFailure { Log.w(TAG, "Cannot restore the refresh rate", it) }
    }

    private fun readRate(key: String): Float? = runCatching { Settings.System.getFloat(resolver, key) }.getOrNull()

    /** Whether [key] still holds the value this class put there, so undoing it is safe. */
    private fun unchanged(key: String, wrote: Float?): Boolean {
        if (wrote == null) return false
        val current = readRate(key)
        return current != null && kotlin.math.abs(current - wrote) < 0.5f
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

    companion object {
        private const val TAG = "ZeroEngineTuning"
        const val PEAK = "peak_refresh_rate"
        // What "follow the system" means per profile: Battery matches the 60 fps cap the game mode
        // already asks of the game, Balanced takes the middle mode of this panel.
        const val BALANCED_HZ = 90f
        const val BATTERY_HZ = 60f
        private const val DEFAULT_PANEL_HZ = 120f
        const val MIN_RATE = "min_refresh_rate"

        // The snapshot, written before the game's rate replaces it and cleared once it is back
        const val KEY_SAVED_SET = "rate_saved_set"
        const val KEY_SAVED_PEAK = "rate_saved_peak"
        const val KEY_SAVED_MIN = "rate_saved_min"
        const val KEY_SAVED_WROTE = "rate_saved_wrote"
        // Set while the game's battery hold is on because this class asked for it, and until it is
        // let go of
        const val KEY_BYPASS_HELD = "bypass_held"

        private fun rememberRate(context: Context, peak: Float?, min: Float?, wrote: Float) {
            val store = EnginePrefs.store(context)
            store
                .edit()
                .putBoolean(KEY_SAVED_SET, true)
                .putString(KEY_SAVED_PEAK, peak?.toString())
                .putString(KEY_SAVED_MIN, min?.toString())
                .putString(KEY_SAVED_WROTE, wrote.toString())
                // On disk before the rate is written: a process that dies right after the write
                // must not take the only copy of the snapshot with it
                .commit()
        }

        /** Keep the persisted "what this app wrote" in step with the live one. */
        private fun markWrote(context: Context, hz: Float) {
            val store = EnginePrefs.store(context)
            if (!store.getBoolean(KEY_SAVED_SET, false)) return
            store.edit().putString(KEY_SAVED_WROTE, hz.toString()).apply()
        }

        private fun forgetRate(context: Context) {
            EnginePrefs.store(context)
                .edit()
                .remove(KEY_SAVED_SET)
                .remove(KEY_SAVED_PEAK)
                .remove(KEY_SAVED_MIN)
                .remove(KEY_SAVED_WROTE)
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
            val wrote = store.getString(KEY_SAVED_WROTE, null)?.toFloatOrNull()
            runCatching {
                    // A rate that no longer matches what this app wrote was changed by someone
                    // else after the engine died; that is the newer intent, so leave it alone.
                    var undone = false
                    for ((key, original) in listOf(PEAK to peak, MIN_RATE to min)) {
                        val current = readRateStatic(resolver, key)
                        if (wrote == null || current == null) continue
                        if (kotlin.math.abs(current - wrote) >= 0.5f) continue
                        writeRateStatic(resolver, key, original)
                        undone = true
                    }
                    if (!undone) Log.i(TAG, "Left a refresh rate alone: it is not ours any more")
                }
                .onSuccess { Log.i(TAG, "Put back a refresh rate a game left behind") }
                .onFailure { Log.w(TAG, "Cannot put back the refresh rate", it) }
            forgetRate(context)
        }

        private fun readRateStatic(target: ContentResolver, key: String): Float? =
            runCatching { Settings.System.getFloat(target, key) }.getOrNull()

        fun writeRateStatic(target: ContentResolver, key: String, value: Float?) {
            if (value != null) Settings.System.putFloat(target, key, value)
            else Settings.System.putString(target, key, null)
        }
    }
}
