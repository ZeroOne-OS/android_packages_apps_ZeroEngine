/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.games

import android.app.ActivityManager
import android.content.Context
import android.provider.Settings
import android.util.Log
import org.json.JSONObject

/**
 * Which phone a game sees, for the games that unlock their frame rate options by model.
 *
 * The ROM already does the spoofing: GamePropsSpoofService (framework) reads a JSON config from
 * Settings.Secure `spoof_gameprops_config`, served by AxSpoofManager, and overwrites the named
 * Build fields when the game's process starts:
 *
 *     { "enabled": true, "games": { "<pkg>": { "MODEL": "...", "SOC_MODEL": "...", ... } } }
 *
 * Other editors of that setting (the ROM's own settings) may own entries too, so every write
 * keeps the games and keys it does not touch. A process reads the config once, so the game is
 * stopped after a change and picks the new phone up when it is opened again.
 *
 * The CPU goes along with the phone (SOC_MANUFACTURER, SOC_MODEL). The GPU cannot: a game reads
 * its name (GL_RENDERER, Vulkan device name) from the graphics driver, not from Build.
 */
object GameSpoof {
    private const val TAG = "ZeroEngineSpoof"
    private const val CONFIG = "spoof_gameprops_config"

    class Device(val id: String, val name: String, val soc: String, val props: Map<String, String>)

    // Phones from the ROM's own built-in profile table (GamePropsSpoofService.BUILTIN_PROFILES),
    // the gaming phones and flagships games are known to unlock high frame rates for
    val DEVICES: List<Device> =
        listOf(
            device("rog9p", "ROG Phone 9 Pro", "asus", "asus", "ASUSAI2501", "ASUSAI2501", "ASUSAI2501", "SM8750"),
            device("rm10p", "REDMAGIC 10 Pro", "nubia", "ZTE", "NX789J", "NX789J", "NX789J", "SM8750"),
            device("s25u", "Galaxy S25 Ultra", "samsung", "samsung", "SM-S938B", "pa3q", "pa3qxxx", "SM8750"),
            device("op13", "OnePlus 13", "OnePlus", "OnePlus", "PJZ110", "OP5D0DL1", "PJZ110", "SM8750"),
            device("mi14p", "Xiaomi 14 Pro", "Xiaomi", "Xiaomi", "23116PN5BC", "shennong", "shennong", "SM8650"),
            device("bs4", "Black Shark 4", "Black Shark", "Xiaomi", "2SM-X706B", "2SM-X706B", "2SM-X706B", "SM8250"),
        )

    private fun device(
        id: String,
        name: String,
        brand: String,
        manufacturer: String,
        model: String,
        device: String,
        product: String,
        soc: String,
    ) =
        Device(
            id,
            name,
            soc,
            mapOf(
                "BRAND" to brand,
                "MANUFACTURER" to manufacturer,
                "MODEL" to model,
                "DEVICE" to device,
                "PRODUCT" to product,
                "SOC_MANUFACTURER" to "QTI",
                "SOC_MODEL" to soc,
            ),
        )

    private fun read(context: Context): JSONObject =
        runCatching {
                JSONObject(Settings.Secure.getString(context.contentResolver, CONFIG) ?: "{}")
            }
            .getOrElse { JSONObject() }

    /** The phone this game sees now, or null for none of ours (its own, or someone else's entry). */
    fun deviceFor(context: Context, pkg: String): Device? {
        val config = read(context)
        if (!config.optBoolean("enabled", false)) return null
        val props = config.optJSONObject("games")?.optJSONObject(pkg) ?: return null
        val model = props.optString("MODEL")
        return DEVICES.firstOrNull { it.props["MODEL"] == model }
    }

    /** Shows [device] to [pkg] (null shows it this phone again), then stops the game. */
    fun setDevice(context: Context, pkg: String, device: Device?) {
        val config = read(context)
        val games = config.optJSONObject("games") ?: JSONObject()
        if (device == null) {
            games.remove(pkg)
        } else {
            games.put(pkg, JSONObject(device.props))
            // A phone picked here has to apply; the master switch is only turned on, never off
            config.put("enabled", true)
        }
        config.put("games", games)
        val written =
            runCatching { Settings.Secure.putString(context.contentResolver, CONFIG, config.toString()) }
                .onFailure { Log.e(TAG, "Cannot write $CONFIG", it) }
                .getOrDefault(false)
        if (!written) return
        Log.i(TAG, "$pkg sees ${device?.name ?: "this phone"}")
        runCatching { context.getSystemService(ActivityManager::class.java).forceStopPackage(pkg) }
            .onFailure { Log.w(TAG, "Cannot stop $pkg", it) }
    }
}
