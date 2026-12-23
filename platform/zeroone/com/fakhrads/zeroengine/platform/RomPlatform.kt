/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.platform

import android.content.ContentResolver
import android.content.Context
import android.content.res.Resources
import android.net.Uri
import android.os.ServiceManager
import android.os.SystemProperties
import android.os.UserHandle
import android.provider.Settings
import android.util.BoostFramework
import android.util.Log
import com.fakhrads.zeroengine.games.GameSpoof
import lineageos.providers.LineageSettings

/**
 * What ZeroEngine takes from the ROM, on ZeroOne OS: Lineage settings, the window manager gesture
 * lock, CLO's BoostFramework and the framework's per-app device spoof (PerAppsPropsUtils). The same
 * object as platform/evo and platform/aosp; Android.bp picks one.
 */
object RomPlatform {
    private const val TAG = "ZeroEngineRom"

    /** Lineage's high touch polling rate switch, which its touch HAL applies everywhere. */
    val highTouchPollingRateUri: Uri? =
        LineageSettings.System.getUriFor(LineageSettings.System.HIGH_TOUCH_POLLING_RATE_ENABLE)

    fun highTouchPollingRate(resolver: ContentResolver): Boolean =
        LineageSettings.System.getInt(
            resolver,
            LineageSettings.System.HIGH_TOUCH_POLLING_RATE_ENABLE,
            0,
        ) == 1

    /**
     * The window manager (InsetsPolicy) keeps the system bars from sliding in on an edge swipe while
     * this system setting is 1 and shows a "gestures locked" toast instead.
     */
    val gestureLockSetting: String? = Settings.System.LOCK_GESTURE_STATUS

    fun gestureLock(resolver: ContentResolver): Int =
        Settings.System.getIntForUser(resolver, Settings.System.LOCK_GESTURE_STATUS, 0, UserHandle.USER_CURRENT)

    fun setGestureLock(resolver: ContentResolver, value: Int) {
        Settings.System.putIntForUser(resolver, Settings.System.LOCK_GESTURE_STATUS, value, UserHandle.USER_CURRENT)
    }

    /*
     * The framework's auto-brightness (AutomaticBrightnessController, MiuiAmbientPolicy) keeps
     * the darker front-sensor samples out while this secure setting is 1: for a minute after a
     * game starts and for three after the last touch over the sensor, as HyperOS does in games.
     * Nothing else sets it on ZeroOne OS, so the engine does for the game in front.
     */
    private const val GAME_SCENE = "ax_gaming_mode_active"

    fun setGameScene(resolver: ContentResolver, active: Boolean) {
        runCatching {
            Settings.Secure.putIntForUser(resolver, GAME_SCENE, if (active) 1 else 0, UserHandle.USER_CURRENT)
        }
            .onFailure { Log.e(TAG, "Cannot write $GAME_SCENE", it) }
    }

    /** The framework loads ZeroFrame (native/zeroframe) into the games on ZeroEngine's list. */
    const val frameGeneration: Boolean = true

    /** Whether the ROM can show a game another phone ([spoofedDevice], [spoofDevice]). */
    const val gamePropsSpoof: Boolean = true

    /** The framework's per-app spoof (PerAppsPropsUtils) sets the phone (brand, model, ...), not the CPU. */
    const val spoofsSoc: Boolean = false

    /*
     * PerAppsPropsUtils (framework) reads Settings.Secure per_apps_device_spoof when an app's
     * process starts, "pkg:PROFILE,pkg:PROFILE", and sets the Build fields of its built-in profile.
     * Spoof settings keep every entry in per_apps_device_spoof_cache as well and empty the live
     * list while per_apps_device_spoof_enabled is 0 (on when unset). Writes here
     * follow the same rules and keep the entries they do not touch.
     */
    private const val SPOOFED_APPS = "per_apps_device_spoof"
    private const val SPOOFED_APPS_CACHE = "per_apps_device_spoof_cache"
    private const val SPOOFED_APPS_ENABLED = "per_apps_device_spoof_enabled"

    // Our phones by the framework's built-in profile of the same phone (PerAppsPropsUtils)
    private val PROFILES =
        mapOf(
            "rog9p" to "ROG9P",
            "rm10p" to "RM10P",
            "s25u" to "S25U",
            "op13" to "OP13",
            "mi14p" to "MI14P",
            "bs4" to "BS4C",
        )

    private fun readMap(resolver: ContentResolver, key: String): LinkedHashMap<String, String> {
        val map = linkedMapOf<String, String>()
        val stored = runCatching { Settings.Secure.getString(resolver, key) }.getOrNull() ?: return map
        stored.split(",").forEach { entry ->
            val parts = entry.split(":")
            if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) map[parts[0]] = parts[1]
        }
        return map
    }

    private fun writeMap(resolver: ContentResolver, key: String, map: Map<String, String>): Boolean =
        Settings.Secure.putString(resolver, key, map.entries.joinToString(",") { "${it.key}:${it.value}" })

    private fun spoofEnabled(resolver: ContentResolver): Boolean =
        Settings.Secure.getInt(resolver, SPOOFED_APPS_ENABLED, 1) == 1

    /** The phone [pkg] sees now, or null for none of [devices] (its own, or another profile). */
    fun spoofedDevice(context: Context, pkg: String, devices: List<GameSpoof.Device>): GameSpoof.Device? {
        val resolver = context.contentResolver
        if (!spoofEnabled(resolver)) return null
        val profile = readMap(resolver, SPOOFED_APPS)[pkg] ?: return null
        val id = PROFILES.entries.firstOrNull { it.value == profile }?.key ?: return null
        return devices.firstOrNull { it.id == id }
    }

    /** Shows [device] to [pkg] (null shows it this phone again); false when it cannot be written. */
    fun spoofDevice(context: Context, pkg: String, device: GameSpoof.Device?): Boolean {
        val resolver = context.contentResolver
        val profile = device?.let { PROFILES[it.id] ?: return false }
        return runCatching {
                val cache = readMap(resolver, SPOOFED_APPS_CACHE)
                // Entries only in the live list (written before the cache existed) are kept too
                readMap(resolver, SPOOFED_APPS).forEach { (key, value) -> cache.putIfAbsent(key, value) }
                if (profile == null) cache.remove(pkg) else cache[pkg] = profile
                // A phone picked here has to apply; the master switch is only turned on, never off
                if (profile != null && !spoofEnabled(resolver)) {
                    Settings.Secure.putInt(resolver, SPOOFED_APPS_ENABLED, 1)
                }
                val live = if (spoofEnabled(resolver)) cache else emptyMap()
                writeMap(resolver, SPOOFED_APPS_CACHE, cache) && writeMap(resolver, SPOOFED_APPS, live)
            }
            .onFailure { Log.e(TAG, "Cannot write $SPOOFED_APPS", it) }
            .getOrDefault(false)
    }

    /*
     * WALT sched_boost through perfd: a BoostFramework perf lock on resource 0x40C00000, perfd's
     * sched_boost node (/proc/sys/walt/sched_boost). perfd weighs it against its own launch and
     * scroll boosts, as libperfmgr did with ZEROENGINE_SCHED_BOOST. A perf lock ends after its
     * duration, so PerfHold renews a held one; the same BoostFramework object passes perfd its
     * earlier handle, so a renewal replaces the lock instead of adding one.
     */
    private const val PERF_SCHED_BOOST = 0x40C00000
    private const val PERF_HAL = "vendor.qti.hardware.perf2.IPerf/default"
    private const val PROP_BOOST_FRAMEWORK_SUPPORTED = "ro.zeroone.boost_framework.supported"
    // The GPU floor in MHz, perfd's kgsl min_clock_mhz node: the resource its own boosts use
    private const val PERF_GPU_MIN_MHZ = 0x4280C000
    private var perfLock: BoostFramework? = null
    // One BoostFramework object holds one lock
    private var gpuFloorLock: BoostFramework? = null

    /** Whether perfd runs and the framework sends it BoostFramework's requests. */
    fun perfLocksSupported(): Boolean =
        runCatching {
            val res = Resources.getSystem()
            val id = res.getIdentifier("config_supportsBoostFramework", "bool", "android")
            val supported = (id != 0 && res.getBoolean(id))
                || SystemProperties.getBoolean(PROP_BOOST_FRAMEWORK_SUPPORTED, false)
            supported && ServiceManager.isDeclared(PERF_HAL)
        }
            .onFailure { Log.e(TAG, "Cannot check for perfd", it) }
            .getOrDefault(false)

    /** Holds sched_boost 1 for [durationMs] (again before it ends to keep it), or drops it. */
    @Synchronized
    fun perfSchedBoost(on: Boolean, durationMs: Int): Boolean =
        runCatching {
            val lock = perfLock ?: BoostFramework().also { perfLock = it }
            if (on) {
                lock.perfLockAcquire(durationMs, PERF_SCHED_BOOST, 1) > 0
            } else {
                lock.perfLockRelease()
                true
            }
        }
            .onFailure { Log.e(TAG, "perf lock on sched_boost ($on) failed", it) }
            .getOrDefault(false)

    /** Holds the GPU at [mhz] or above for [durationMs]; again before it ends to keep it. */
    @Synchronized
    fun perfGpuFloor(mhz: Int, durationMs: Int): Boolean =
        runCatching {
            val lock = gpuFloorLock ?: BoostFramework().also { gpuFloorLock = it }
            lock.perfLockAcquire(durationMs, PERF_GPU_MIN_MHZ, mhz) > 0
        }
            .onFailure { Log.e(TAG, "perf lock on the GPU floor ($mhz MHz) failed", it) }
            .getOrDefault(false)

    /** Drops the floor [perfGpuFloor] holds. */
    @Synchronized
    fun perfGpuFloorRelease(): Boolean =
        runCatching { gpuFloorLock?.perfLockRelease() }
            .onFailure { Log.e(TAG, "Cannot drop the GPU floor", it) }
            .isSuccess
}
