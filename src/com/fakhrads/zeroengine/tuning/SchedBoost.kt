/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.tuning

import android.util.Log
import com.fakhrads.zeroengine.platform.RomPlatform
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * WALT sched_boost through perfd, not the sysctl: perfd writes sched_boost for its own hints
 * (launch, scroll) and puts 0 back when they end, and 0 clears every boost in WALT, so a value
 * written next to it would not last past the next touch. A perf lock on sched_boost
 * (BoostFramework, RomPlatform) is weighed against perfd's own boosts instead.
 *
 * A perf lock ends after its duration, so a held boost is renewed; if ZeroEngine dies it ends by
 * itself within [LOCK_MS].
 *
 * Only full throttle (1) is offered: WALT counts boosts per type and only 0 resets them, so a
 * lower boost held under perfd's launch boost (1) would leave full throttle on after the launch.
 */
object SchedBoost {

    private const val TAG = "ZeroEngineSchedBoost"
    private const val LOCK_MS = 30_000
    private const val RENEW_MS = 20_000L

    private val renewer =
        Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "ZeroEngineSchedBoost").apply { isDaemon = true }
        }
    private var manualHeld = false
    private var gameHeavyHeld = false
    private var held = false
    private var renewal: ScheduledFuture<*>? = null

    fun isSupported(): Boolean = RomPlatform.perfSchedBoostSupported()

    /** Manual Expert-mode toggle (KernelTweaks). */
    @Synchronized
    fun set(enabled: Boolean): Boolean {
        manualHeld = enabled
        return syncLocked()
    }

    /** Automatic hold while a Heavy-profile game is active in the foreground. */
    @Synchronized
    fun setGameHeavy(enabled: Boolean): Boolean {
        if (gameHeavyHeld == enabled) return true
        gameHeavyHeld = enabled
        return syncLocked()
    }

    private fun syncLocked(): Boolean {
        val want = manualHeld || gameHeavyHeld
        if (want == held) return true
        renewal?.cancel(false)
        renewal = null
        held = false
        if (!want) return RomPlatform.perfSchedBoost(false, 0)
        if (!RomPlatform.perfSchedBoost(true, LOCK_MS)) return false
        held = true
        renewal =
            renewer.scheduleWithFixedDelay({ renew() }, RENEW_MS, RENEW_MS, TimeUnit.MILLISECONDS)
        return true
    }

    // A renewal that runs after set(false) must not take the boost again
    @Synchronized
    private fun renew() {
        if (held && !RomPlatform.perfSchedBoost(true, LOCK_MS)) {
            Log.w(TAG, "Could not renew the sched_boost perf lock")
        }
    }
}
