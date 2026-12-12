/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.thermal

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.MediaStore
import android.util.Log
import com.fakhrads.zeroengine.device.DeviceConfig
import com.fakhrads.zeroengine.device.FeatureName
import com.fakhrads.zeroengine.device.ScenarioName
import java.io.File

/**
 * Picks the mi_thermald scenario for the foreground app by writing thermal_message/sconfig.
 *
 * The constants below are ZeroEngine's own keys for the scenarios, kept as the stock HyperOS
 * numbers of the POCO F7 (PowerKeeper CollectionData scenario map) because a game's own scenario
 * is saved under them. What is written is the device's number for that scenario, from
 * device.json (thermal.scenarios, see [DeviceConfig]): Xiaomi numbers them per device in its
 * thermal-engine configs. Without that block, or without its node, thermal scenarios are off and
 * their settings hidden. The limits behind a scenario are Xiaomi's own thermal configs, and
 * mi_thermald keeps enforcing them; on the POCO F7 the thermal break daemon also reads the
 * scenario and lifts the limits of normal and game while the screen is touched.
 */
object ThermalScenario {
    private const val TAG = "ZeroEngineThermal"

    const val NORMAL = 0
    // per-normal: Xiaomi's normal scenario with its Performance mode on (thermal-per-normal.conf,
    // SMART_CHG_SCENE_PER_NORMAL in the charging driver). Normal but not Normal wrote 2 before,
    // which maps to thermal-abnormal.conf, a config Xiaomi does not ship.
    const val NORMAL_PLUS = 50
    // "evaluation" in the stock map: Xiaomi's benchmark scenario, the loosest one
    const val NO_LIMITS = 6
    const val NAVIGATION = 10
    const val VIDEO = 11
    // videochat: Xiaomi's scenario for a video call (SMART_CHG_SCENE_VIDEOCHAT in the charging
    // driver), see VideoCallWatcher
    const val VIDEOCHAT = 14
    const val CAMERA = 15
    // tgame: Xiaomi's game scenario that lets the CPU run free up to a 43.5 °C body. mgame (19),
    // used before, caps gold and prime from 36 °C, which a game reaches in minutes; both keep
    // the GPU at cooling level 3.
    const val GAME = 18
    // yuanshen: the scenario Xiaomi keeps for the heaviest games, CPU and GPU free up to 48 °C
    const val HEAVY_GAME = 20
    // mgame: the game scenario Performance used before, CPU capped from a 36 °C body
    const val STRICT_GAME = 19

    /** Values of [com.fakhrads.zeroengine.engine.EnginePrefs.thermalMode]. */
    const val MODE_AUTO = "auto"
    const val MODE_ULTRA_COOL = "ultra_cool"
    const val MODE_NORMAL = "normal"
    const val MODE_NORMAL_PLUS = "normal_plus"
    const val MODE_PERFORMANCE = "performance"
    /** Backward compatibility alias for "game" */
    const val MODE_GAME = "game"
    /** Bypass everything (No limits) */
    const val MODE_BYPASS = "bypass"
    /** Backward compatibility alias for "nolimits" */
    const val MODE_NO_LIMITS = "nolimits"

    @Volatile private var cameraPackages: Set<String>? = null
    private var written: Int? = null

    private val NAMES =
        mapOf(
            NORMAL to ScenarioName.NORMAL,
            NORMAL_PLUS to ScenarioName.NORMAL_PLUS,
            NO_LIMITS to ScenarioName.NO_LIMITS,
            NAVIGATION to ScenarioName.NAVIGATION,
            VIDEO to ScenarioName.VIDEO,
            VIDEOCHAT to ScenarioName.VIDEOCHAT,
            CAMERA to ScenarioName.CAMERA,
            GAME to ScenarioName.GAME,
            STRICT_GAME to ScenarioName.STRICT_GAME,
            HEAVY_GAME to ScenarioName.HEAVY_GAME,
        )

    private val config get() = DeviceConfig.thermal

    /** The device has thermal scenarios and ZeroEngine may write them. */
    fun isAvailable(): Boolean {
        if (DeviceConfig.isFeatureDisabled(FeatureName.THERMAL)) return false
        val node = config?.node ?: return false
        return runCatching { File(node).canWrite() }.getOrDefault(false)
    }

    /** The device has [scenario] (one of the constants above). */
    fun supports(scenario: Int): Boolean = deviceValue(scenario) != null

    /**
     * The device's number for [scenario]. A scenario the device does not list falls back to its
     * normal one: a game asking for a heavy scenario on a device without it plays on normal limits.
     */
    private fun deviceValue(scenario: Int): Int? = NAMES[scenario]?.let { config?.values?.get(it) }

    private fun resolve(scenario: Int): Int? = deviceValue(scenario) ?: deviceValue(NORMAL)

    /** Maps a named [mode] string to the corresponding sconfig integer value. */
    fun modeToScenario(mode: String, interactive: Boolean = true): Int =
        when (mode) {
            MODE_ULTRA_COOL -> VIDEO
            MODE_NORMAL -> NORMAL
            MODE_NORMAL_PLUS -> NORMAL_PLUS
            MODE_PERFORMANCE,
            MODE_GAME -> GAME
            MODE_BYPASS,
            MODE_NO_LIMITS -> if (interactive) NO_LIMITS else NORMAL
            else -> NORMAL
        }

    /**
     * The scenario Automatic picks for [pkg] by its kind: the camera gets its own, everything else
     * is Normal. A game's profile and the per-app profile come before this, in [ThermalPolicy].
     *
     * Video and maps apps used to get the video and navigation scenarios, but those were applied
     * for as long as the app was in front, not only while a video played or a route was followed.
     * They are the strictest scenarios and the thermal break daemon gives them no touch boost, so
     * scrolling a video feed, panning a map or pulling the shade down over either ran on the
     * coolest limits. Playback is decoded in hardware and stays light without touches, and Normal
     * still drops the boost on a long touch. Ultra Cool, chosen by hand, keeps the video scenario.
     */
    fun forApp(context: Context, pkg: String?): Int {
        if (pkg == null) return NORMAL
        if (pkg in cameraPackages(context)) return CAMERA
        return NORMAL
    }

    /**
     * The camera apps are looked up once; an app installed or removed since changes the answer,
     * so the engine drops the list then and the next lookup builds it again.
     */
    fun invalidatePackages() {
        cameraPackages = null
    }

    /**
     * Writes [scenario] unless the node already holds it. The node is read back rather than
     * trusting the last value this object wrote: mi_thermald and the thermal break daemon also
     * write it, and a scenario someone else changed was never put back while the cache said it
     * was already set. The cache only decides when the node cannot be read.
     */
    fun apply(scenario: Int) {
        val node = config?.node ?: return
        val value = resolve(scenario) ?: return
        val current = runCatching { File(node).readText().trim().toInt() }.getOrNull()
        if (current == value || (current == null && value == written)) {
            written = value
            return
        }
        try {
            File(node).writeText(value.toString())
            written = value
            Log.i(TAG, "sconfig $value" + if (value != deviceValue(scenario)) " (for $scenario)" else "")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to write sconfig $value", e)
        }
    }

    private fun cameraPackages(context: Context): Set<String> {
        cameraPackages?.let {
            return it
        }
        val pm = context.packageManager
        val packages =
            listOf(
                    MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA,
                    MediaStore.INTENT_ACTION_VIDEO_CAMERA,
                    MediaStore.ACTION_IMAGE_CAPTURE,
                )
                .flatMap { action ->
                    pm.queryIntentActivities(Intent(action), PackageManager.MATCH_DEFAULT_ONLY)
                }
                .map { it.activityInfo.packageName }
                .toSet()
        cameraPackages = packages
        return packages
    }
}
