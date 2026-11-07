/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.overlay

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.engine.EngineService

/**
 * The HUD's switch, and the way into it from outside a game.
 *
 * On means the panel comes up by itself over a game; tapping the tile while it is on also raises the
 * panel right now. Off means nothing comes up, and the tile stays the way back in, so the switch is
 * never a one way door.
 */
class HudTileService : TileService() {

    private val prefs by lazy { EnginePrefs(this) }

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        val shown = prefs.hudShown
        tile.state = if (shown) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.hud_tile_label)
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        val shown = !prefs.hudShown
        prefs.hudShown = shown
        if (shown) EngineService.openPanel(this)
        onStartListening()
    }
}
