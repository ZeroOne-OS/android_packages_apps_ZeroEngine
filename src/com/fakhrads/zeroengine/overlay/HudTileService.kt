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
 * Raises the in-game panel from the shade.
 *
 * The HUD can rest as nothing at all ([EnginePrefs.HUD_OFF]), which is the point of that style but
 * also leaves the panel with no on-screen door, since the beacon is what normally opens it. This
 * tile is that door.
 *
 * A tap opens the panel over the game in front. Turning the HUD back on happens there, in the HUD
 * section, which is why Off stays reversible even though it hides its own picker.
 */
class HudTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        EngineService.openPanel(this)
        // The engine answers asynchronously; let the shade close on its own terms.
        updateTile()
    }

    private fun updateTile() {
        val tile = qsTile ?: return
        val style = EnginePrefs(this).hudStyle
        tile.state = if (style == EnginePrefs.HUD_OFF) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
        tile.label = getString(R.string.hud_tile_label)
        tile.subtitle =
            getString(
                when (style) {
                    EnginePrefs.HUD_OFF -> R.string.hud_tile_off
                    EnginePrefs.HUD_STRIP -> R.string.hud_tile_strip
                    else -> R.string.hud_tile_beacon
                }
            )
        tile.updateTile()
    }
}
