/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.games

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import com.fakhrads.zeroengine.platform.RomPlatform

/**
 * Which phone a game sees, for the games that unlock their frame rate options by model.
 *
 * The ROM does the spoofing and RomPlatform keeps its settings (Axion's game props spoof on
 * Evolution X, the per-app device spoof on DerpFest). A process reads them once, so the game is
 * stopped after a change and picks the new phone up when it is opened again.
 *
 * Where the ROM can, the CPU goes along with the phone (SOC_MANUFACTURER, SOC_MODEL). The GPU
 * cannot: a game reads its name (GL_RENDERER, Vulkan device name) from the graphics driver, not
 * from Build.
 */
object GameSpoof {
    private const val TAG = "ZeroEngineSpoof"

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

    /** The phone this game sees now, or null for none of ours (its own, or someone else's entry). */
    fun deviceFor(context: Context, pkg: String): Device? = RomPlatform.spoofedDevice(context, pkg, DEVICES)

    /** Shows [device] to [pkg] (null shows it this phone again), then stops the game. */
    fun setDevice(context: Context, pkg: String, device: Device?) {
        if (!RomPlatform.spoofDevice(context, pkg, device)) return
        Log.i(TAG, "$pkg sees ${device?.name ?: "this phone"}")
        runCatching { context.getSystemService(ActivityManager::class.java).forceStopPackage(pkg) }
            .onFailure { Log.w(TAG, "Cannot stop $pkg", it) }
    }
}
