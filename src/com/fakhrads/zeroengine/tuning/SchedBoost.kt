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
 * The Expert-mode sched_boost: WALT full throttle while the user holds it. Games do not get it by
 * themselves (Heavy held it until 2026-12): any sched_boost turns off WALT's auto pipeline
 * (pipeline.c, find_heaviest_topapp), the one QAPE's game profiles turn on, so it took the game's
 * main thread off its own prime core and put every task in the system on the big cores instead.
 * The same goes for /proc/sys/walt/input_boost/sched_boost_on_input, 0 on onyx: above 0, every
 * touch under KProfiles 4 or 5 (Performance, Heavy) would take a sched_boost (input-boost.c).
 *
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
    private var held = false
    private var renewal: ScheduledFuture<*>? = null

    fun isSupported(): Boolean = RomPlatform.perfSchedBoostSupported()

    /** Manual Expert-mode toggle (KernelTweaks). */
    @Synchronized
    fun set(enabled: Boolean): Boolean {
        manualHeld = enabled
        return syncLocked()
    }

    private fun syncLocked(): Boolean {
        val want = manualHeld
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
