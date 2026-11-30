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
import android.util.BoostFramework
import android.util.Log
import com.fakhrads.zeroengine.games.GameSpoof
import lineageos.providers.LineageSettings

/**
 * What ZeroEngine takes from the ROM, on ZeroOne OS (LineageOS base): Lineage settings and CLO's
 * BoostFramework. The same object as platform/evo and platform/aosp; Android.bp picks one.
 *
 * Not on this ROM (yet): a gesture lock in the window manager and a per-app device spoof in the
 * framework (DerpFest had both), so those report "not supported" and the app hides them.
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

    /** No window manager gesture lock on this ROM. */
    val gestureLockSetting: String? = null

    fun gestureLock(resolver: ContentResolver): Int = 0

    fun setGestureLock(resolver: ContentResolver, value: Int) {}

    /** No per-game Build spoofing in the framework of this ROM. */
    const val gamePropsSpoof: Boolean = false

    const val spoofsSoc: Boolean = false

    fun spoofedDevice(context: Context, pkg: String, devices: List<GameSpoof.Device>): GameSpoof.Device? =
        null

    fun spoofDevice(context: Context, pkg: String, device: GameSpoof.Device?): Boolean = false

    /*
     * WALT sched_boost through perfd: a BoostFramework perf lock on resource 0x40C00000, perfd's
     * sched_boost node (/proc/sys/walt/sched_boost). perfd weighs it against its own launch and
     * scroll boosts, as libperfmgr did with ZEROENGINE_SCHED_BOOST. A perf lock ends after its
     * duration, so SchedBoost renews a held one; the same BoostFramework object passes perfd its
     * earlier handle, so a renewal replaces the lock instead of adding one.
     */
    private const val PERF_SCHED_BOOST = 0x40C00000
    private const val PERF_HAL = "vendor.qti.hardware.perf2.IPerf/default"
    private var perfLock: BoostFramework? = null

    /** Whether perfd runs and the framework sends it BoostFramework's requests. */
    fun perfSchedBoostSupported(): Boolean =
        runCatching {
            val res = Resources.getSystem()
            val id = res.getIdentifier("config_supportsBoostFramework", "bool", "android")
            id != 0 && res.getBoolean(id) && ServiceManager.isDeclared(PERF_HAL)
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
}
