/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.overlay

import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.engine.EngineService
import com.fakhrads.zeroengine.ui.MainActivity
import com.fakhrads.zeroengine.ui.Routes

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
        // Inactive rather than unavailable while the panel is off: an unavailable tile cannot be
        // tapped, and the tap is the way to the setting that turns the panel back on
        tile.state = if (enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.hud_tile_label)
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        if (prefs.overlayEnabled) {
            // The panel opens over the game, under the shade; the shade goes first so the panel
            // is not hidden behind it. The engine says so when no game is in front.
            runCatching { getSystemService(StatusBarManager::class.java)?.collapsePanels() }
            EngineService.openPanel(this)
        } else {
            val intent =
                Intent(this, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_ROUTE, Routes.PANEL)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            startActivityAndCollapse(
                PendingIntent.getActivity(
                    this,
                    0,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            )
        }
        onStartListening()
    }
}
