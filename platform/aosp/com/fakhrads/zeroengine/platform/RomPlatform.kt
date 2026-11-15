/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.platform

import android.content.ContentResolver
import android.content.Context
import android.net.Uri

/**
 * What ZeroEngine takes from the ROM, on one without Lineage settings or Axion's platform hooks:
 * nothing. The same object as platform/evo; Android.bp picks one.
 */
object RomPlatform {
    /** No per-game Build spoofing in the framework of this ROM. */
    const val gamePropsSpoof: Boolean = false

    val highTouchPollingRateUri: Uri? = null

    fun highTouchPollingRate(resolver: ContentResolver): Boolean = false

    val gestureLockSetting: String? = null

    fun toggleScreenRecord(context: Context): Boolean = false
}
