/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.tuning

import android.os.Binder
import android.os.ServiceManager
import android.util.Log
import google.hardware.power.extension.pixel.IPowerExt

/**
 * WALT sched_boost through the power HAL, not the sysctl: the HAL writes sched_boost for its own
 * hints (LAUNCH 1, INTERACTION 2) and puts 0 back when they end, and 0 clears every boost in WALT,
 * so a value written next to it would not last past the next touch. The HAL's power extension
 * (IPowerExt) takes ZEROENGINE_SCHED_BOOST from powerhint.json as a mode instead, held until it is
 * turned off, and arbitrates it with its own hints.
 *
 * Only full throttle (1) is offered: WALT counts boosts per type and only 0 resets them, so a
 * lower boost held under the HAL's LAUNCH (1) would leave full throttle on after the launch.
 */
object SchedBoost {

    private const val TAG = "ZeroEngineSchedBoost"
    private const val POWER = "android.hardware.power.IPower/default"
    const val HINT = "ZEROENGINE_SCHED_BOOST"

    @Volatile private var ext: IPowerExt? = null

    @Synchronized
    private fun ext(): IPowerExt? =
        ext
            ?: runCatching {
                    val power = Binder.allowBlocking(ServiceManager.waitForDeclaredService(POWER))
                    IPowerExt.Stub.asInterface(power.extension ?: return null)
                }
                .onSuccess { ext = it }
                .onFailure { e -> Log.e(TAG, "Cannot get the power HAL extension", e) }
                .getOrNull()

    fun isSupported(): Boolean =
        runCatching { ext()?.isModeSupported(HINT) == true }
            .onFailure { e -> Log.e(TAG, "isModeSupported($HINT) failed", e) }
            .getOrDefault(false)

    fun set(enabled: Boolean): Boolean {
        val hal = ext() ?: return false
        return runCatching { hal.setMode(HINT, enabled) }
            .onFailure { e ->
                Log.e(TAG, "setMode($HINT, $enabled) failed", e)
                ext = null
            }
            .isSuccess
    }
}
