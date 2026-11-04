/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.touch

import android.os.SystemProperties
import android.util.Log

/**
 * Wet touch rejection of the THP algorithm, switched like stock TouchService does it: through the
 * touchfeature HAL, which writes persist.vendor.hostprocess.waterproof (0 or 1) itself and makes
 * the algorithm read it again. Nothing else may set that property (vendor_touch_hostprocess_prop).
 */
object Waterproof {

    private const val TAG = "ZeroEngineWaterproof"

    // touchfeature cloud mode for water rejection; 100 as the value initialises it
    private const val MODE = 100
    private const val VALUE_INIT = 100

    // The user's choice. Stock turns it on unless the cloud says otherwise.
    private const val PROP = "persist.sys.touch.waterproof"

    fun isEnabled(): Boolean = SystemProperties.getBoolean(PROP, true)

    fun setEnabled(enabled: Boolean) {
        runCatching { SystemProperties.set(PROP, enabled.toString()) }
            .onFailure { e -> Log.e(TAG, "Cannot save $enabled to $PROP", e) }
        send(enabled)
    }

    /** At boot, like stock TouchService: initialise the mode, then send the saved value. */
    fun restore() {
        HalBackend.setModeValue(MODE, VALUE_INIT)
        send(isEnabled())
    }

    private fun send(enabled: Boolean) {
        Log.i(TAG, "Wet touch rejection $enabled")
        HalBackend.setModeValue(MODE, if (enabled) 1 else 0)
    }
}
