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
 * A way into the panel from outside a game, nothing more.
 *
 * The panel has one switch and it lives in the app, under Game panel. A second switch here would be
 * a second answer to the same question, and the two would disagree the moment one of them was used.
 * So the tile only opens the panel; whether the handle comes up over a game at all is the app's
 * setting, and the tile's state shows it rather than changing it.
 */
class HudTileService : TileService() {

    private val prefs by lazy { EnginePrefs(this) }

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        val enabled = prefs.overlayEnabled
        tile.state = if (enabled) Tile.STATE_ACTIVE else Tile.STATE_UNAVAILABLE
        tile.label = getString(R.string.hud_tile_label)
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        if (prefs.overlayEnabled) EngineService.openPanel(this)
        onStartListening()
    }
}
