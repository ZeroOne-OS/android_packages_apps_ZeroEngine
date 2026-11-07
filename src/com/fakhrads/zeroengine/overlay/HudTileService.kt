/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.overlay

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.engine.EngineService

/**
 * Raises the in-game panel from the shade.
 *
 * Nothing rests over the game any more, so the panel needs a door that is not on the game's own
 * screen. This tile is that door.
 */
class HudTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        tile.state = Tile.STATE_INACTIVE
        tile.label = getString(R.string.hud_tile_label)
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        EngineService.openPanel(this)
    }
}
