/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.net

import android.content.Context
import android.net.Uri
import android.provider.Settings
import android.util.Log
import com.fakhrads.zeroengine.engine.EnginePrefs

/**
 * "Mobile data always active" from Developer options, held by ZeroEngine.
 *
 * With it on, the mobile data link stays up while Wi-Fi is connected, so a switch to mobile data is
 * quicker, but the modem stays awake: on the night of a long Wi-Fi video call it was active for over
 * three hours. Developer options writes the setting back to on whenever developer options are turned
 * off (each of its controllers resets its own setting), so a choice made there does not last. Once
 * a choice is made in ZeroEngine the engine keeps it: written when the engine starts, and again
 * whenever something else changes it.
 */
object MobileDataAlwaysOn {
    private const val TAG = "ZeroEngineMobileData"
    // Settings.Global.MOBILE_DATA_ALWAYS_ON, hidden from the SDK
    private const val SETTING = "mobile_data_always_on"

    val uri: Uri = Settings.Global.getUriFor(SETTING)

    /** What the system has now; on when the setting was never written, as Android defaults it. */
    fun current(context: Context): Boolean =
        Settings.Global.getInt(context.contentResolver, SETTING, 1) != 0

    /** Puts ZeroEngine's choice back when the system holds another one. No choice, nothing to do. */
    fun enforce(context: Context, prefs: EnginePrefs) {
        val wanted = prefs.mobileDataAlwaysOn ?: return
        if (current(context) == wanted) return
        runCatching { Settings.Global.putInt(context.contentResolver, SETTING, if (wanted) 1 else 0) }
            .onSuccess { Log.i(TAG, "Mobile data always active set back to $wanted") }
            .onFailure { Log.w(TAG, "Cannot write $SETTING", it) }
    }
}
