/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.games

import android.app.GameManager
import android.content.Context
import android.provider.DeviceConfig
import android.util.Log

/**
 * Passes a game's profile to GameManager. Games that use the Game Mode API adjust themselves to
 * it, and the Battery profile caps the frame rate through the game mode configuration that
 * GameManagerService reads from DeviceConfig.
 */
class GameModes(context: Context) {

    private val manager = context.getSystemService(GameManager::class.java)

    fun apply(pkg: String, profile: Profile) {
        configure(pkg)
        try {
            if (manager.getGameMode(pkg) != profile.gameMode) {
                manager.setGameMode(pkg, profile.gameMode)
            }
        } catch (e: RuntimeException) {
            Log.e(TAG, "Cannot set the game mode of $pkg", e)
        }
    }

    /** Makes the Performance and Battery modes available for [pkg]; no-op when already set. */
    fun configure(pkg: String) {
        try {
            if (DeviceConfig.getProperty(NAMESPACE, pkg) != CONFIG) {
                DeviceConfig.setProperty(NAMESPACE, pkg, CONFIG, false)
            }
        } catch (e: RuntimeException) {
            Log.e(TAG, "Cannot write the game mode configuration of $pkg", e)
        }
    }

    companion object {
        private const val TAG = "ZeroEngineGameModes"
        private const val NAMESPACE = DeviceConfig.NAMESPACE_GAME_OVERLAY
        // GameManagerService format: one "key=value,..." entry per mode, separated by ':'.
        // No downscaling in either mode.
        private val CONFIG =
            "mode=${GameManager.GAME_MODE_PERFORMANCE}:" +
                "mode=${GameManager.GAME_MODE_BATTERY},fps=$BATTERY_FPS"
        const val BATTERY_FPS = 60
    }
}
