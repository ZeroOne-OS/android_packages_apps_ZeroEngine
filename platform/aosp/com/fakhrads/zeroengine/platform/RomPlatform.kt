/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.platform

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import com.fakhrads.zeroengine.games.GameSpoof

/**
 * What ZeroEngine takes from the ROM, on one without Lineage settings or a ROM's game hooks:
 * nothing. The same object as platform/evo and platform/zeroone; Android.bp picks one.
 */
object RomPlatform {
    val highTouchPollingRateUri: Uri? = null

    fun highTouchPollingRate(resolver: ContentResolver): Boolean = false

    val gestureLockSetting: String? = null

    fun gestureLock(resolver: ContentResolver): Int = 0

    fun setGestureLock(resolver: ContentResolver, value: Int) {}

    /** No game scene in this ROM's auto-brightness. */
    fun setGameScene(resolver: ContentResolver, active: Boolean) {}

    /** Frame generation needs changes to the framework that only ZeroOne OS has. */
    const val frameGeneration: Boolean = false

    /** No per-game Build spoofing in the framework of this ROM. */
    const val gamePropsSpoof: Boolean = false

    const val spoofsSoc: Boolean = false

    fun spoofedDevice(context: Context, pkg: String, devices: List<GameSpoof.Device>): GameSpoof.Device? =
        null

    fun spoofDevice(context: Context, pkg: String, device: GameSpoof.Device?): Boolean = false
}
