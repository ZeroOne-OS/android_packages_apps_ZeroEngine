/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.kprofiles

import android.util.Log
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

    fun isAvailable(): Boolean {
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

    fun setMode(mode: String): Boolean {
        return try {
            val file = File(NODE_KP_MODE)
            if (file.exists() && file.canWrite()) {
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
