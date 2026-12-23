/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.platform

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import com.fakhrads.zeroengine.games.GameSpoof
import lineageos.providers.LineageSettings
import org.json.JSONObject

/**
 * What ZeroEngine takes from the ROM, on Evolution X: Lineage settings, Axion's edge swipe lock
 * and Axion's game props spoof. platform/zeroone and platform/aosp have the same object for the
 * other ROMs; Android.bp picks one.
 */
object RomPlatform {
    private const val TAG = "ZeroEngineRom"

    /** Lineage's high touch polling rate switch, which its touch HAL applies everywhere. */
    val highTouchPollingRateUri: Uri? =
        LineageSettings.System.getUriFor(LineageSettings.System.HIGH_TOUCH_POLLING_RATE_ENABLE)

    fun highTouchPollingRate(resolver: ContentResolver): Boolean =
        LineageSettings.System.getInt(
            resolver,
            LineageSettings.System.HIGH_TOUCH_POLLING_RATE_ENABLE,
            0,
        ) == 1

    /**
     * Evolution X ignores swipes from every screen edge while this secure setting is 1, so the
     * system bars cannot slide in over a game; null where the ROM has no such setting.
     */
    val gestureLockSetting: String? = "ax_gaming_gesture_lock"

    fun gestureLock(resolver: ContentResolver): Int =
        Settings.Secure.getIntForUser(resolver, "ax_gaming_gesture_lock", 0, UserHandle.USER_CURRENT)

    fun setGestureLock(resolver: ContentResolver, value: Int) {
        Settings.Secure.putIntForUser(resolver, "ax_gaming_gesture_lock", value, UserHandle.USER_CURRENT)
    }

    /** Axion's own GameSpaceService sets ax_gaming_mode_active for its game list. */
    fun setGameScene(resolver: ContentResolver, active: Boolean) {}

    /** Frame generation needs changes to the framework that only ZeroOne OS has. */
    const val frameGeneration: Boolean = false

    /** Whether the ROM can show a game another phone ([spoofedDevice], [spoofDevice]). */
    const val gamePropsSpoof: Boolean = true

    /** Whether that spoof shows the phone's CPU too (SOC_MANUFACTURER, SOC_MODEL). */
    const val spoofsSoc: Boolean = true

    private const val SPOOF_CONFIG = "spoof_gameprops_config"

    /*
     * GamePropsSpoofService (framework) reads a JSON config from Settings.Secure
     * spoof_gameprops_config, served by AxSpoofManager, and overwrites the named Build fields when
     * the game's process starts:
     *
     *     { "enabled": true, "games": { "<pkg>": { "MODEL": "...", "SOC_MODEL": "...", ... } } }
     *
     * Other editors of that setting (the ROM's own settings) may own entries too, so every write
     * keeps the games and keys it does not touch.
     */
    private fun spoofConfig(context: Context): JSONObject =
        runCatching {
                JSONObject(Settings.Secure.getString(context.contentResolver, SPOOF_CONFIG) ?: "{}")
            }
            .getOrElse { JSONObject() }

    /** The phone [pkg] sees now, or null for none of [devices] (its own, or someone else's entry). */
    fun spoofedDevice(context: Context, pkg: String, devices: List<GameSpoof.Device>): GameSpoof.Device? {
        val config = spoofConfig(context)
        if (!config.optBoolean("enabled", false)) return null
        val props = config.optJSONObject("games")?.optJSONObject(pkg) ?: return null
        val model = props.optString("MODEL")
        return devices.firstOrNull { it.props["MODEL"] == model }
    }

    /** Shows [device] to [pkg] (null shows it this phone again); false when it cannot be written. */
    fun spoofDevice(context: Context, pkg: String, device: GameSpoof.Device?): Boolean {
        val config = spoofConfig(context)
        val games = config.optJSONObject("games") ?: JSONObject()
        if (device == null) {
            games.remove(pkg)
        } else {
            games.put(pkg, JSONObject(device.props))
            // A phone picked here has to apply; the master switch is only turned on, never off
            config.put("enabled", true)
        }
        config.put("games", games)
        return runCatching { Settings.Secure.putString(context.contentResolver, SPOOF_CONFIG, config.toString()) }
            .onFailure { Log.e(TAG, "Cannot write $SPOOF_CONFIG", it) }
            .getOrDefault(false)
    }
}
