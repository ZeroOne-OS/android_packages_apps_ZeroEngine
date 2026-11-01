/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.wifi

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log

object WifiPowerSave {
    private const val TAG = "WifiPowerSave"
    private var wifiLock: WifiManager.WifiLock? = null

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

        // Direct iw invocation to guarantee hardware power_save mode transition
        Thread {
            try {
                val state = if (lowLatency) "off" else "on"
                val commands = listOf(
                    arrayOf("iw", "dev", "wlan0", "set", "power_save", state),
                    arrayOf("su", "-c", "iw dev wlan0 set power_save $state")
                )
                for (cmd in commands) {
                    try {
                        val proc = Runtime.getRuntime().exec(cmd)
                        val exitCode = proc.waitFor()
                        if (exitCode == 0) {
                            Log.i(TAG, "Successfully executed: ${cmd.joinToString(" ")}")
                            break
                        }
                    } catch (_: Exception) {
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error executing driver power_save command: ${e.message}")
            }
        }.start()
    }
}
