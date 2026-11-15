/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.platform

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import lineageos.providers.LineageSettings

/**
 * What ZeroEngine takes from the ROM, on DerpFest: Lineage settings. DerpFest has no Axion
 * platform hooks, so there is no edge swipe lock and no screen recorder toggle. The same object
 * as platform/evo and platform/aosp; Android.bp picks one.
 */
object RomPlatform {
    /** DerpFest spoofs through AdvancedAppSpoofUtils, not spoof_gameprops_config. */
    const val gamePropsSpoof: Boolean = false


    /** Lineage's high touch polling rate switch, which its touch HAL applies everywhere. */
    val highTouchPollingRateUri: Uri? =
        LineageSettings.System.getUriFor(LineageSettings.System.HIGH_TOUCH_POLLING_RATE_ENABLE)

    fun highTouchPollingRate(resolver: ContentResolver): Boolean =
        LineageSettings.System.getInt(
            resolver,
            LineageSettings.System.HIGH_TOUCH_POLLING_RATE_ENABLE,
            0,
        ) == 1

    val gestureLockSetting: String? = null

    fun toggleScreenRecord(context: Context): Boolean = false
}
