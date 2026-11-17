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

/**
 * What ZeroEngine takes from the ROM, on DerpFest: Lineage settings, the gesture lock GameSpace
 * uses and the per-app device spoof. The same object as platform/evo and platform/aosp;
 * Android.bp picks one.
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
     * DerpFest's window manager (InsetsPolicy) keeps the system bars from sliding in on an edge
     * swipe while this system setting is 1 and shows a "gestures locked" toast instead; its
     * GameSpace locks with it too.
     */
    val gestureLockSetting: String? = Settings.System.LOCK_GESTURE_STATUS

    fun gestureLock(resolver: ContentResolver): Int =
        Settings.System.getIntForUser(resolver, Settings.System.LOCK_GESTURE_STATUS, 0, UserHandle.USER_CURRENT)

    fun setGestureLock(resolver: ContentResolver, value: Int) {
        Settings.System.putIntForUser(resolver, Settings.System.LOCK_GESTURE_STATUS, value, UserHandle.USER_CURRENT)
    }

    /** Whether the ROM can show a game another phone ([spoofedDevice], [spoofDevice]). */
    const val gamePropsSpoof: Boolean = true

    /** DerpFest's per-app spoof sets the phone (brand, model, ...) but not the CPU. */
    const val spoofsSoc: Boolean = false

    /*
     * PerAppsPropsUtils (framework) reads Settings.Secure per_apps_device_spoof when an app's
     * process starts, "pkg:PROFILE,pkg:PROFILE", and sets the Build fields of its built-in profile.
     * DerpFest's own spoof settings keep every entry in per_apps_device_spoof_cache as well and
     * empty the live list while per_apps_device_spoof_enabled is 0 (on when unset). Writes here
     * follow the same rules and keep the entries they do not touch.
     */
    private const val SPOOFED_APPS = "per_apps_device_spoof"
    private const val SPOOFED_APPS_CACHE = "per_apps_device_spoof_cache"
    private const val SPOOFED_APPS_ENABLED = "per_apps_device_spoof_enabled"

    // Our phones by DerpFest's built-in profile of the same phone
    private val PROFILES =
        mapOf(
            "rog9p" to "ROG9P",
            "rm10p" to "RM10P",
            "s25u" to "S25U",
            "op13" to "OP13",
            "mi14p" to "MI14P",
            "bs4" to "BS4C",
        )

    private fun readMap(resolver: ContentResolver, key: String): LinkedHashMap<String, String> {
        val map = linkedMapOf<String, String>()
        val stored = runCatching { Settings.Secure.getString(resolver, key) }.getOrNull() ?: return map
        stored.split(",").forEach { entry ->
            val parts = entry.split(":")
            if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) map[parts[0]] = parts[1]
        }
        return map
    }

    private fun writeMap(resolver: ContentResolver, key: String, map: Map<String, String>): Boolean =
        Settings.Secure.putString(resolver, key, map.entries.joinToString(",") { "${it.key}:${it.value}" })

    private fun spoofEnabled(resolver: ContentResolver): Boolean =
        Settings.Secure.getInt(resolver, SPOOFED_APPS_ENABLED, 1) == 1

    /** The phone [pkg] sees now, or null for none of [devices] (its own, or another profile). */
    fun spoofedDevice(context: Context, pkg: String, devices: List<GameSpoof.Device>): GameSpoof.Device? {
        val resolver = context.contentResolver
        if (!spoofEnabled(resolver)) return null
        val profile = readMap(resolver, SPOOFED_APPS)[pkg] ?: return null
        val id = PROFILES.entries.firstOrNull { it.value == profile }?.key ?: return null
        return devices.firstOrNull { it.id == id }
    }

    /** Shows [device] to [pkg] (null shows it this phone again); false when it cannot be written. */
    fun spoofDevice(context: Context, pkg: String, device: GameSpoof.Device?): Boolean {
        val resolver = context.contentResolver
        val profile = device?.let { PROFILES[it.id] ?: return false }
        return runCatching {
                val cache = readMap(resolver, SPOOFED_APPS_CACHE)
                // Entries only in the live list (written before the cache existed) are kept too
                readMap(resolver, SPOOFED_APPS).forEach { (key, value) -> cache.putIfAbsent(key, value) }
                if (profile == null) cache.remove(pkg) else cache[pkg] = profile
                // A phone picked here has to apply; the master switch is only turned on, never off
                if (profile != null && !spoofEnabled(resolver)) {
                    Settings.Secure.putInt(resolver, SPOOFED_APPS_ENABLED, 1)
                }
                val live = if (spoofEnabled(resolver)) cache else emptyMap()
                writeMap(resolver, SPOOFED_APPS_CACHE, cache) && writeMap(resolver, SPOOFED_APPS, live)
            }
            .onFailure { Log.e(TAG, "Cannot write $SPOOFED_APPS", it) }
            .getOrDefault(false)
    }
}
