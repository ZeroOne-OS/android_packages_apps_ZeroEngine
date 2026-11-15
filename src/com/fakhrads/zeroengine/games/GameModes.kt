/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.games

import android.app.GameManager
import android.app.GameModeConfiguration
import android.content.Context
import android.provider.DeviceConfig
import android.util.Log
import com.fakhrads.zeroengine.engine.EnginePrefs
import java.util.Locale

/**
 * Passes a game's profile to GameManager. Games that use the Game Mode API adjust themselves to
 * it, and the Battery profile caps the frame rate through the game mode configuration that
 * GameManagerService reads from DeviceConfig.
 *
 * The render scale of a game goes the same way: GameManagerService gives the game's own
 * processes a smaller surface and the system scales it up, so the rest of the screen is left
 * alone. The framework reads the scale when the game's process starts, so a new scale needs the
 * game to be closed and opened again.
 */
class GameModes(context: Context) {

    private val manager = context.getSystemService(GameManager::class.java)
    private val prefs = EnginePrefs(context)
    // The scale last handed to the custom mode of each game, so it is not sent on every update
    private val customScale = HashMap<String, Float>()

    fun apply(pkg: String, profile: Profile) {
        configure(pkg)
        val scale = scaleOf(pkg)
        // The framework applies no intervention in the standard mode. A Balanced game with a
        // render scale runs in the custom mode instead, which is the standard mode plus the
        // scale: a game reads both as "no particular mode".
        val mode =
            if (profile.gameMode == GameManager.GAME_MODE_STANDARD && scale != null) {
                GameManager.GAME_MODE_CUSTOM
            } else {
                profile.gameMode
            }
        try {
            if (mode == GameManager.GAME_MODE_CUSTOM && scale != null && customScale[pkg] != scale) {
                manager.updateCustomGameModeConfiguration(
                    pkg,
                    GameModeConfiguration.Builder().setScalingFactor(scale).build(),
                )
                customScale[pkg] = scale
            }
            if (manager.getGameMode(pkg) != mode) {
                manager.setGameMode(pkg, mode)
            }
        } catch (e: RuntimeException) {
            Log.e(TAG, "Cannot set the game mode of $pkg", e)
        }
    }

    /**
     * Makes the Performance and Battery modes available for [pkg], with its render scale in both;
     * no-op when already set.
     */
    fun configure(pkg: String) {
        val config = configFor(pkg)
        try {
            if (DeviceConfig.getProperty(NAMESPACE, pkg) != config) {
                DeviceConfig.setProperty(NAMESPACE, pkg, config, false)
            }
        } catch (e: RuntimeException) {
            Log.e(TAG, "Cannot write the game mode configuration of $pkg", e)
        }
    }

    /** The render scale of [pkg] as GameManager takes it, or null when it runs at full size. */
    private fun scaleOf(pkg: String): Float? =
        prefs.resolutionScale(pkg).takeIf { it < FULL_SCALE }?.coerceIn(MIN_SCALE, FULL_SCALE)

    // GameManagerService format: one "key=value,..." entry per mode, separated by ':'
    private fun configFor(pkg: String): String {
        val scale = scaleOf(pkg)?.let { ",$SCALING_KEY=" + String.format(Locale.US, "%.2f", it) } ?: ""
        return "mode=${GameManager.GAME_MODE_PERFORMANCE}$scale:" +
            "mode=${GameManager.GAME_MODE_BATTERY},fps=$BATTERY_FPS$scale"
    }

    companion object {
        private const val TAG = "ZeroEngineGameModes"
        private const val NAMESPACE = DeviceConfig.NAMESPACE_GAME_OVERLAY
        // GameManagerService's key for the render scale of a mode
        private const val SCALING_KEY = "downscaleFactor"
        // A scale this close to 1 is full size; the slider stops at 50%
        private const val FULL_SCALE = 0.99f
        private const val MIN_SCALE = 0.3f
        const val BATTERY_FPS = 60
    }
}
