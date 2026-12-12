/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.touch

import android.os.SystemProperties
import android.util.Log
import com.fakhrads.zeroengine.device.DeviceConfig
import com.fakhrads.zeroengine.device.FeatureName

/**
 * Wet touch rejection of the THP algorithm. It follows persist.vendor.hostprocess.waterproof, but
 * reads it with a bool parser that knows only "true" and "false" and keeps its default (on) for
 * anything else. The touchfeature HAL (mode 100, as stock TouchService uses it) writes "0" or "1"
 * there before it makes the algorithm read it again, so through the HAL it can only be turned on.
 *
 * Off goes through init instead: the device tree writes "false" there when [PROP] turns false,
 * and the algorithm reads it when it starts, so it applies after a restart. Nothing may send
 * mode 100 while it is off, or the HAL writes "0" over it.
 */
object Waterproof {

    private const val TAG = "ZeroEngineWaterproof"

    // touchfeature cloud mode for water rejection
    private const val MODE = 100

    // The user's choice; the device tree mirrors it to the vendor property. Stock has it on.
    private const val PROP = "persist.sys.touch.waterproof"

    fun isAvailable(): Boolean =
        !DeviceConfig.isFeatureDisabled(FeatureName.WET_TOUCH) && HalBackend.isDeclared()

    fun isEnabled(): Boolean = SystemProperties.getBoolean(PROP, true)

    fun setEnabled(enabled: Boolean) {
        runCatching { SystemProperties.set(PROP, enabled.toString()) }
            .onFailure { e -> Log.e(TAG, "Cannot save $enabled to $PROP", e) }
        Log.i(TAG, "Wet touch rejection $enabled" + if (enabled) "" else ", after a restart")
        // On: make the algorithm read it again now
        if (enabled) HalBackend.setModeValue(MODE, 1)
    }
}
