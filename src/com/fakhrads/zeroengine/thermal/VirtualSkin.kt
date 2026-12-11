/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.thermal

import com.fakhrads.zeroengine.device.DeviceConfig
import java.io.File

/**
 * The skin temperature mi_thermald works from: on the POCO F7, VIRTUAL-SENSOR0 of the vendor
 * thermal configs, a weighted sum of seven thermal zones plus a fixed compensation. The weights
 * and compensation come from device.json (thermal.virtual_skin, see [DeviceConfig]).
 *
 * The POCO F7 weights come from the decrypted vendor profiles that Yasvara's MiThermalEngine
 * publishes (github.com/Yasvara/android_hardware_xiaomi_thermal, vendor-profiles/sconfig_0.txt,
 * by IRedDragonICY). Following the same sensor as mi_thermald keeps a target here comparable with
 * the vendor's own trip points: with quiet_therm at 46.8 °C during a game it read about 41 °C,
 * which is why mgame's next step at 42.5 °C never came.
 *
 * Zones are found once. A reading outside a plausible range is left out and the remaining weights
 * are scaled up; with fewer than [MIN_VALID] zones, or no weights in the config, the device's skin
 * zone (thermal.skin_zone) stands in, and the battery zone after it.
 */
object VirtualSkin {

    private const val THERMAL_DIR = "/sys/class/thermal"
    private const val MIN_VALID = 3
    private const val MIN_MC = -20_000L
    private const val MAX_MC = 125_000L
    private const val BATTERY = "battery"

    private val config get() = DeviceConfig.virtualSkin
    private val weights: Map<String, Long> get() = config?.weights.orEmpty()

    private val zones: Map<String, File> by lazy {
        val wanted = weights.keys + listOfNotNull(DeviceConfig.skinZone, BATTERY)
        val found = mutableMapOf<String, File>()
        File(THERMAL_DIR).listFiles { f -> f.name.startsWith("thermal_zone") }?.forEach { zone ->
            val type = runCatching { File(zone, "type").readText().trim() }.getOrNull()
            if (type != null && type in wanted && type !in found) found[type] = File(zone, "temp")
        }
        found
    }

    /** The skin temperature in millidegrees, or null when not even the battery zone can be read. */
    fun readMilliC(): Long? {
        var sum = 0L
        var total = 0L
        var valid = 0
        for ((name, weight) in weights) {
            val mc = read(name) ?: continue
            sum += mc * weight
            total += weight
            valid++
        }
        if (valid >= MIN_VALID && total > 0) return sum / total + (config?.compensationMc ?: 0L)
        return DeviceConfig.skinZone?.let(::read) ?: read(BATTERY)
    }

    private fun read(name: String): Long? =
        zones[name]
            ?.let { runCatching { it.readText().trim().toLong() }.getOrNull() }
            ?.takeIf { it in MIN_MC..MAX_MC }
}
