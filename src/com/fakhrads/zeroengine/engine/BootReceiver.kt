/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.engine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.fakhrads.zeroengine.battery.BatteryWatchService
import com.fakhrads.zeroengine.net.TcpCongestion
import com.fakhrads.zeroengine.thermal.ThermalScenario
import com.fakhrads.zeroengine.tuning.KernelTweaks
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
        if (prefs.batteryWatch) {
            BatteryWatchService.start(context)
        }
        // The low latency Wi-Fi lock is per game now, so boot does not take it. One left over by
        // an engine that died in a match is dropped instead.
        WifiPowerSave.apply(context, false)
        TcpCongestion.restore(prefs)
        // restore() waits out its boot guard, so off the main thread
        Thread { KernelTweaks.restore(context) }.start()
        // The engine puts back what a game left applied (refresh rate and the like) as its first
        // step, on its own thread, so nothing here can race it.
        EngineService.start(context)
    }
}
