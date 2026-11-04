/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.engine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.fakhrads.zeroengine.thermal.ThermalScenario
import com.fakhrads.zeroengine.touch.Waterproof
import com.fakhrads.zeroengine.wifi.WifiPowerSave

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        // Bypass (no limits) never survives a reboot
        val prefs = EnginePrefs(context)
        if (prefs.thermalMode == ThermalScenario.MODE_BYPASS ||
            prefs.thermalMode == ThermalScenario.MODE_NO_LIMITS) {
            prefs.thermalMode = ThermalScenario.MODE_AUTO
        }
        if (prefs.wifiLowLatency) {
            WifiPowerSave.apply(context, true)
        }
        // The HAL call blocks until touchfeature is up, so off the main thread
        Thread { Waterproof.restore() }.start()
        EngineService.start(context)
    }
}
