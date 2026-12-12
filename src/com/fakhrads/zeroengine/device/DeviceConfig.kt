/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.device

import android.util.Log
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * What ZeroEngine cannot find out about the device by itself, from the device tree's
 * `/product/etc/zeroengine/device.json` (PRODUCT_COPY_FILES; /product is system_file, which
 * system_app reads without a rule of its own). The schema is documented on the ZeroOne website,
 * Maintainers page, and in docs/device-config.md.
 *
 * Every block is optional. A feature whose block is missing is either worked out from sysfs (CPU
 * clusters, GPU levels, the block device) or switched off and hidden, never run with another
 * device's numbers: Xiaomi's thermal scenario numbers, a skin sensor's weights or a cluster's
 * frequency steps differ from one device to the next.
 *
 * Read once, on first use. A file that does not parse is logged and treated as missing.
 */
object DeviceConfig {

    private const val TAG = "ZeroEngineDeviceConfig"
    private const val VERSION = 1

    private val PATHS =
        listOf(
            "/product/etc/zeroengine/device.json",
            "/system_ext/etc/zeroengine/device.json",
        )

    /** Xiaomi mi_thermald scenarios, written to [node]. [values] maps a [ScenarioName] to its number. */
    class Thermal(val node: String, val values: Map<String, Int>)

    /** A skin temperature made of weighted thermal zones, see VirtualSkin. */
    class VirtualSkin(val weights: Map<String, Long>, val compensationMc: Long)

    /** One CPU cluster of the game skin loop, see GameSkinLoop. */
    class LoopCluster(
        val policy: Int,
        val floorKhz: Long,
        val ceilingKhz: Long,
        val exponent: Double,
        val emergencyKhz: Long,
    )

    class GameSkinLoop(
        val targetMc: Long,
        val emergencyMc: Long,
        val clusters: List<LoopCluster>,
        val gpuFloorMhz: Long?,
        val gpuCeilingMhz: Long?,
    )

    /**
     * The lowest CPU maximum and highest CPU minimum Expert mode offers for the cluster starting at
     * [firstCpu] (and every cluster above it up to the next entry).
     */
    class CpuLimit(val firstCpu: Int, val minFreqAtMostKhz: Long, val maxFreqAtLeastKhz: Long)

    class Touch(val sysfsDir: String?, val reportRateNode: String?)

    /** Where the file was read from, or null when there is none. */
    var source: String? = null
        private set

    var thermal: Thermal? = null
        private set
    /** The thermal zone shown as the body (skin) temperature. */
    var skinZone: String? = null
        private set
    var boardTempNode: String? = null
        private set

    /**
     * The board temperature node: the device's own, else the one Xiaomi's thermal_message driver
     * has on its phones. Elsewhere that node is missing and the board temperature shows unknown.
     */
    val boardTempPath: String
        get() = boardTempNode ?: "/sys/devices/virtual/thermal/thermal_message/board_sensor_temp"
    var virtualSkin: VirtualSkin? = null
        private set
    var gameSkinLoop: GameSkinLoop? = null
        private set
    var cpuLimits: List<CpuLimit> = emptyList()
        private set
    /** The lowest GPU maximum (and highest GPU minimum) Expert mode offers, in MHz. */
    var gpuFloorMhz: Long? = null
        private set
    /** The block device Expert mode tunes, such as "sda". */
    var block: String? = null
        private set
    var touch: Touch? = null
        private set
    /** Features explicitly disabled/hidden by the device tree's device.json. */
    var disabledFeatures: Set<String> = emptySet()
        private set

    /** True when the device tree explicitly disabled [feature] (see [FeatureName]). */
    fun isFeatureDisabled(feature: String): Boolean = feature in disabledFeatures

    init {
        load()
    }

    private fun load() {
        val file = PATHS.map(::File).firstOrNull { runCatching { it.canRead() }.getOrDefault(false) }
        if (file == null) {
            Log.i(TAG, "No device config, device features run on what sysfs tells")
            return
        }
        val root =
            runCatching { JSONObject(file.readText()) }
                .onFailure { Log.e(TAG, "Cannot parse ${file.path}, ignoring it", it) }
                .getOrNull() ?: return
        val version = root.optInt("version", VERSION)
        if (version > VERSION) Log.w(TAG, "${file.path} is version $version, this build reads $VERSION")

        // One bad block must not take the others with it
        section("thermal") { parseThermal(root.optJSONObject("thermal")) }
        section("game_skin_loop") { gameSkinLoop = parseLoop(root.optJSONObject("game_skin_loop")) }
        section("limits") { parseLimits(root.optJSONObject("limits")) }
        section("storage") { block = root.optJSONObject("storage")?.string("block") }
        section("touch") {
            touch = root.optJSONObject("touch")?.let { Touch(it.string("sysfs_dir"), it.string("report_rate_node")) }
        }
        section("disabled_features") { parseDisabledFeatures(root.optJSONArray("disabled_features")) }
        source = file.path
        Log.i(TAG, "Read ${file.path} (device ${root.optString("device", "?")})")
    }

    private inline fun section(name: String, parse: () -> Unit) {
        runCatching(parse).onFailure { Log.e(TAG, "Ignoring the $name block", it) }
    }

    private fun parseThermal(o: JSONObject?) {
        if (o == null) return
        skinZone = o.string("skin_zone")
        boardTempNode = o.string("board_temp_node")
        val node = o.string("scenario_node")
        val scenarios = o.optJSONObject("scenarios")
        if (node != null && scenarios != null) {
            val values = scenarios.keys().asSequence().associateWith { scenarios.getInt(it) }
            val unknown = values.keys - ScenarioName.ALL
            if (unknown.isNotEmpty()) Log.w(TAG, "Unknown scenario names: $unknown")
            if (ScenarioName.NORMAL !in values) {
                Log.e(TAG, "thermal.scenarios has no \"normal\", thermal scenarios stay off")
            } else {
                thermal = Thermal(node, values.filterKeys { it in ScenarioName.ALL })
            }
        }
        o.optJSONObject("virtual_skin")?.let { v ->
            val weights = v.getJSONObject("weights")
            val map = linkedMapOf<String, Long>()
            weights.keys().forEach { map[it] = weights.getLong(it) }
            if (map.isNotEmpty()) virtualSkin = VirtualSkin(map, v.optLong("compensation_mc", 0L))
        }
    }

    private fun parseLoop(o: JSONObject?): GameSkinLoop? {
        if (o == null) return null
        val clusters =
            o.getJSONArray("clusters").objects().map {
                LoopCluster(
                    policy = it.getInt("policy"),
                    floorKhz = it.getLong("floor_khz"),
                    ceilingKhz = it.getLong("ceiling_khz"),
                    exponent = it.optDouble("exponent", 1.0),
                    emergencyKhz = it.getLong("emergency_khz"),
                )
            }
        if (clusters.isEmpty()) return null
        val gpu = o.optJSONObject("gpu")
        return GameSkinLoop(
            targetMc = o.getLong("target_mc"),
            emergencyMc = o.getLong("emergency_mc"),
            clusters = clusters,
            gpuFloorMhz = gpu?.optLong("floor_mhz")?.takeIf { it > 0 },
            gpuCeilingMhz = gpu?.optLong("ceiling_mhz")?.takeIf { it > 0 },
        )
    }

    private fun parseLimits(o: JSONObject?) {
        if (o == null) return
        cpuLimits =
            o.optJSONArray("cpu")?.objects()?.map {
                CpuLimit(
                    firstCpu = it.getInt("first_cpu"),
                    minFreqAtMostKhz = it.getLong("min_freq_at_most_khz"),
                    maxFreqAtLeastKhz = it.getLong("max_freq_at_least_khz"),
                )
            }?.sortedBy { it.firstCpu } ?: emptyList()
        gpuFloorMhz = o.optLong("gpu_floor_mhz").takeIf { it > 0 }
    }

    private fun parseDisabledFeatures(a: JSONArray?) {
        if (a == null) return
        val names = linkedSetOf<String>()
        for (i in 0 until a.length()) {
            val raw = a.optString(i, "").trim().lowercase()
            if (raw.isNotEmpty()) names += raw
        }
        val unknown = names - FeatureName.ALL
        if (unknown.isNotEmpty()) Log.w(TAG, "Unknown disabled_features entries: $unknown")
        disabledFeatures = names.filterTo(linkedSetOf()) { it in FeatureName.ALL }
    }

    /** The limits of the cluster whose first CPU is [cpu], or null when the config has none. */
    fun cpuLimit(cpu: Int): CpuLimit? = cpuLimits.lastOrNull { it.firstCpu <= cpu }

    private fun JSONObject.string(key: String): String? =
        if (has(key) && !isNull(key)) getString(key).trim().takeIf { it.isNotEmpty() } else null

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
}

/** The scenario names device.json's thermal.scenarios uses. */
object ScenarioName {
    const val NORMAL = "normal"
    const val NORMAL_PLUS = "normal_plus"
    const val NO_LIMITS = "no_limits"
    const val NAVIGATION = "navigation"
    const val VIDEO = "video"
    const val VIDEOCHAT = "videochat"
    const val CAMERA = "camera"
    const val GAME = "game"
    const val STRICT_GAME = "strict_game"
    const val HEAVY_GAME = "heavy_game"

    val ALL =
        setOf(NORMAL, NORMAL_PLUS, NO_LIMITS, NAVIGATION, VIDEO, VIDEOCHAT, CAMERA, GAME, STRICT_GAME, HEAVY_GAME)
}

/** Feature keys device.json's disabled_features array accepts. */
object FeatureName {
    const val TCP = "tcp"
    const val KPROFILES = "kprofiles"
    const val THERMAL = "thermal"
    const val BYPASS_CHARGING = "bypass_charging"
    const val WET_TOUCH = "wet_touch"
    const val EXPERT = "expert"
    const val HEAT_GUARD = "heat_guard"
    const val MOBILE_DATA_ALWAYS_ON = "mobile_data_always_on"

    val ALL =
        setOf(
            TCP,
            KPROFILES,
            THERMAL,
            BYPASS_CHARGING,
            WET_TOUCH,
            EXPERT,
            HEAT_GUARD,
            MOBILE_DATA_ALWAYS_ON,
        )
}
