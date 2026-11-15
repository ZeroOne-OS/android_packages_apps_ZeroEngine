/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.platform

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import com.android.axion.platform.AxPlatformClient
import lineageos.providers.LineageSettings

/**
 * What ZeroEngine takes from the ROM, on Evolution X: Lineage settings and Axion's platform
 * hooks. platform/aosp has the same object for a ROM without them; Android.bp picks one.
 */
object RomPlatform {
    /** GamePropsSpoofService reads Settings.Secure spoof_gameprops_config (EvoX, Axion spoof). */
    const val gamePropsSpoof: Boolean = true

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
     * Evolution X ignores swipes from every screen edge while this secure setting is 1, so the
     * system bars cannot slide in over a game; null where the ROM has no such setting.
     */
    val gestureLockSetting: String? = "ax_gaming_gesture_lock"

    @Volatile private var axionReady = false

    /** Starts or stops SystemUI's screen recorder; false where the ROM cannot. */
    fun toggleScreenRecord(context: Context): Boolean {
        val platform = AxPlatformClient.getInstance()
        if (!axionReady) {
            platform.init(context)
            axionReady = true
        }
        platform.toggle(AxPlatformClient.FEATURE_SCREEN_RECORD)
        return true
    }
}
