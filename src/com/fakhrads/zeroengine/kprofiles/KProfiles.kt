/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.kprofiles

import android.util.Log
import com.fakhrads.zeroengine.device.DeviceConfig
import com.fakhrads.zeroengine.device.FeatureName
import com.fakhrads.zeroengine.thermal.ThermalScenario
import java.io.File

/**
 * Interface to KernelSpace Profiles (KProfiles) sysfs node.
 * Modes:
 *   0 = Disabled
 *   1 = Cool Battery
 *   2 = Battery
 *   3 = Balance (Default)
 *   4 = High Performance
 *   5 = Ultra High Performance
 */
object KProfiles {
    private const val TAG = "KProfiles"
    private const val NODE_KP_MODE = "/sys/kernel/kprofiles/kp_mode"

    const val MODE_DISABLED = "0"
    const val MODE_COOL_BATTERY = "1"
    const val MODE_BATTERY = "2"
    const val MODE_BALANCED = "3"
    const val MODE_HIGH_PERFORMANCE = "4"
    const val MODE_ULTRA_HIGH_PERFORMANCE = "5"

    /**
     * The CPU profile a thermal mode brings with it, or null to keep the KProfiles setting.
     * Only the extreme thermal modes pick one. Normal and Normal+ are everyday thermal scenarios:
     * Normal used to force Battery, which turns off the touch boost and capped scrolling in every
     * app while the card read Balance.
     */
    fun forThermalMode(mode: String): String? =
        when (mode) {
            ThermalScenario.MODE_BYPASS,
            ThermalScenario.MODE_NO_LIMITS -> MODE_ULTRA_HIGH_PERFORMANCE
            ThermalScenario.MODE_PERFORMANCE,
            ThermalScenario.MODE_GAME -> MODE_HIGH_PERFORMANCE
            ThermalScenario.MODE_ULTRA_COOL -> MODE_COOL_BATTERY
            else -> null
        }

    fun isAvailable(): Boolean {
        if (DeviceConfig.isFeatureDisabled(FeatureName.KPROFILES)) return false
        val file = File(NODE_KP_MODE)
        return file.exists() && file.canWrite()
    }

    fun getMode(): String {
        return try {
            val file = File(NODE_KP_MODE)
            if (file.exists() && file.canRead()) {
                file.readText().trim()
            } else {
                MODE_BALANCED
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read $NODE_KP_MODE", e)
            MODE_BALANCED
        }
    }

    /**
     * The mode node takes one line and no more; writing the same value again is pure cost.
     *
     * The engine walks the foreground on every switch between apps, and every walk ends here. A
     * write wakes the kernel's own readers of this node even when nothing changed, so the value is
     * read back first and a matching one is left alone.
     */
    fun setMode(mode: String): Boolean {
        return try {
            val file = File(NODE_KP_MODE)
            if (file.exists() && file.canWrite()) {
                val current = runCatching { file.readText().trim() }.getOrNull()
                if (current == mode) return true
                file.writeText(mode)
                Log.i(TAG, "Set KProfiles mode to $mode")
                true
            } else {
                Log.w(TAG, "$NODE_KP_MODE not writable")
                false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to write $mode to $NODE_KP_MODE", e)
            false
        }
    }
}
