/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.thermal

import java.io.File

/**
 * The skin temperature mi_thermald works from on onyx: VIRTUAL-SENSOR0 of the vendor thermal
 * configs, a weighted sum of seven thermal zones plus a fixed compensation.
 *
 * The weights come from the decrypted vendor profiles that Yasvara's MiThermalEngine publishes
 * (github.com/Yasvara/android_hardware_xiaomi_thermal, vendor-profiles/sconfig_0.txt, by
 * IRedDragonICY). Following the same sensor as mi_thermald keeps a target here comparable with
 * the vendor's own trip points: with quiet_therm at 46.8 °C during a game it read about 41 °C,
 * which is why mgame's next step at 42.5 °C never came.
 *
 * Zones are found once. A reading outside a plausible range is left out and the remaining weights
 * are scaled up; with fewer than [MIN_VALID] zones the battery zone stands in.
 */
object VirtualSkin {

    private const val THERMAL_DIR = "/sys/class/thermal"
    private const val COMPENSATION_MC = 1034L
    private const val MIN_VALID = 3
    private const val MIN_MC = -20_000L
    private const val MAX_MC = 125_000L

    private val WEIGHTS =
        linkedMapOf(
            "battery" to 242L,
            "pa_therm0" to 424L,
            "pa_therm1" to -165L,
            "quiet_therm" to 715L,
            "charger_therm" to -228L,
            "wifi_therm" to 222L,
            "cpu_therm" to -268L,
        )

    private val zones: Map<String, File> by lazy {
        val found = mutableMapOf<String, File>()
        File(THERMAL_DIR).listFiles { f -> f.name.startsWith("thermal_zone") }?.forEach { zone ->
            val type = runCatching { File(zone, "type").readText().trim() }.getOrNull()
            if (type != null && type in WEIGHTS && type !in found) found[type] = File(zone, "temp")
        }
        found
    }

    /** VIRTUAL-SENSOR0 in millidegrees, or null when not even the battery zone can be read. */
    fun readMilliC(): Long? {
        var sum = 0L
        var weights = 0L
        var valid = 0
        for ((name, weight) in WEIGHTS) {
            val mc = read(name) ?: continue
            sum += mc * weight
            weights += weight
            valid++
        }
        if (valid >= MIN_VALID && weights > 0) return sum / weights + COMPENSATION_MC
        return read("battery")
    }

    private fun read(name: String): Long? =
        zones[name]
            ?.let { runCatching { it.readText().trim().toLong() }.getOrNull() }
            ?.takeIf { it in MIN_MC..MAX_MC }
}
