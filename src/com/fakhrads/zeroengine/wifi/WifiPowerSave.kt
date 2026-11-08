/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.wifi

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import com.fakhrads.zeroengine.engine.EnginePrefs

/**
 * The low latency Wi-Fi lock, held only while a game is in front.
 *
 * The lock turns off Wi-Fi power save, which is the right trade for a match and the wrong one for
 * the other twenty three hours of the day: held from boot it keeps the radio awake through every
 * screen-off period. So it is taken on entry and dropped on exit, and the saved setting only says
 * whether to take it at all.
 */
object WifiPowerSave {
    private const val TAG = "WifiPowerSave"
    private var wifiLock: WifiManager.WifiLock? = null

    /** Whether the saved setting asks for the lock; the lock itself is per game. */
    fun wanted(context: Context): Boolean = EnginePrefs(context).wifiLowLatency

    fun apply(context: Context, lowLatency: Boolean) {
        val appContext = context.applicationContext
        try {
            val wm = appContext.getSystemService(WifiManager::class.java)
            if (wm != null) {
                if (lowLatency) {
                    if (wifiLock == null) {
                        wifiLock = wm.createWifiLock(
                            WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
                            "ZeroEngine:WifiLowLatency"
                        ).apply {
                            setReferenceCounted(false)
                        }
                    }
                    if (wifiLock?.isHeld != true) {
                        wifiLock?.acquire()
                        Log.i(TAG, "Acquired WIFI_MODE_FULL_LOW_LATENCY lock")
                    }
                } else {
                    if (wifiLock?.isHeld == true) {
                        wifiLock?.release()
                        Log.i(TAG, "Released WIFI_MODE_FULL_LOW_LATENCY lock")
                    }
                    wifiLock = null
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to toggle WifiLock", e)
        }
    }
}
