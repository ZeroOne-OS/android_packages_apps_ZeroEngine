/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.wifi

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.engine.EnginePrefs

class WifiLowLatencyTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        val prefs = EnginePrefs(this)
        val newState = !prefs.wifiLowLatency
        prefs.wifiLowLatency = newState
        WifiPowerSave.apply(this, newState)
        updateTile()
    }

    private fun updateTile() {
        val tile = qsTile ?: return
        val isEnabled = EnginePrefs(this).wifiLowLatency
        tile.state = if (isEnabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.wifi_low_latency_title)
        tile.subtitle = getString(
            if (isEnabled) R.string.wifi_low_latency_tile_on
            else R.string.wifi_low_latency_tile_off
        )
        tile.updateTile()
    }
}
