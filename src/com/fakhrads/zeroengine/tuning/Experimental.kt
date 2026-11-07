/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.tuning

import java.io.File

/**
 * The knobs that are experiments rather than settings: all of them are about the GPU's own power
 * management, which the driver normally keeps to itself.
 *
 * None of them changes a voltage. The corner a GPU frequency runs at is part of the power level
 * table in dtbo (sun-v2-gpu-pwrlevels.dtsi), so an undervolt is a build and a flash, not a switch,
 * and the screen says so instead of pretending. What is here holds the GPU's clock, bus or rail
 * open, or makes it nap later, which is the part of the same mechanism that can be reached at run
 * time.
 */
object Experimental {
    private const val KGSL = "/sys/class/kgsl/kgsl-3d0"

    private const val IDLE_TIMER = "idle_timer"
    private const val PWRSCALE = "pwrscale"
    private const val DEFAULT_LEVEL = "default_pwrlevel"
    private const val THERMAL_LEVEL = "thermal_pwrlevel"

    /** The holds, in the order the screen shows them. */
    enum class Hold(val node: String) {
        CLOCK("force_clk_on"),
        BUS("force_bus_on"),
        RAIL("force_rail_on"),
        NO_NAP("force_no_nap"),
    }

    private fun path(name: String) = "$KGSL/$name"

    /** A node that is not in this kernel cannot be offered, so the list is built from the device. */
    fun holds(): List<Hold> = Hold.values().filter { File(path(it.node)).exists() }

    fun isHeld(hold: Hold): Boolean = read(hold.node)?.trim() == "1"

    fun setHeld(hold: Hold, on: Boolean): Boolean = write(hold.node, if (on) "1" else "0")

    /** Milliseconds the GPU stays awake after it goes idle; null when this kernel has no node. */
    fun idleTimer(): Int? = read(IDLE_TIMER)?.trim()?.toIntOrNull()

    fun setIdleTimer(ms: Int): Boolean = write(IDLE_TIMER, ms.toString())

    /** The driver's own numbers, shown next to the switches so a hold can be seen taking effect. */
    fun state(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (name in listOf(PWRSCALE, DEFAULT_LEVEL, THERMAL_LEVEL)) {
            val value = read(name)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            out[name] = value
        }
        return out
    }

    /**
     * Back to what the driver had. A hold that outlives the screen is heat and drain for a
     * measurement nobody is watching any more.
     */
    fun releaseAll() {
        for (hold in holds()) write(hold.node, "0")
    }

    private fun read(name: String): String? = runCatching { File(path(name)).readText() }.getOrNull()

    private fun write(name: String, value: String): Boolean =
        runCatching {
            File(path(name)).writeText(value)
            true
        }.getOrDefault(false)
}
