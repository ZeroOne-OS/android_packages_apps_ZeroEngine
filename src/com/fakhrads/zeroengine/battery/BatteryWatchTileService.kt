/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.battery

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.engine.EnginePrefs

/** Turns the battery notification on and off from the shade, without opening the app. */
class BatteryWatchTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        update()
    }

    override fun onClick() {
        super.onClick()
        val prefs = EnginePrefs(this)
        val on = !prefs.batteryWatch
        prefs.batteryWatch = on
        if (on) BatteryWatchService.start(this) else BatteryWatchService.stop(this)
        update()
    }

    private fun update() {
        val tile = qsTile ?: return
        val on = EnginePrefs(this).batteryWatch
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.battery_watch_title)
        tile.subtitle = getString(
            if (on) R.string.battery_watch_subtitle_on else R.string.battery_watch_subtitle_off
        )
        tile.updateTile()
    }
}
