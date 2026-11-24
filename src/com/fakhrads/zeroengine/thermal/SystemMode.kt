/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.thermal

import com.fakhrads.zeroengine.kprofiles.KProfiles

/**
 * Curated everyday system modes for the Device tab.
 *
 * Each preset pairs a compatible [ThermalScenario] mode and [KProfiles] scheduler profile so
 * everyday users never hit silent overrides or contradictory thermal/CPU combinations, while
 * independent granular control (including Bypass and Disabled/Ultra KProfiles) lives in Expert mode.
 */
enum class SystemMode(
    val id: String,
    val thermalMode: String,
    val kprofilesMode: String,
) {
    ECO("eco", ThermalScenario.MODE_NORMAL, KProfiles.MODE_BATTERY),
    BALANCED("balanced", ThermalScenario.MODE_AUTO, KProfiles.MODE_BALANCED),
    SMOOTH("smooth", ThermalScenario.MODE_NORMAL_PLUS, KProfiles.MODE_BALANCED),
    PERFORMANCE("performance", ThermalScenario.MODE_PERFORMANCE, KProfiles.MODE_HIGH_PERFORMANCE);

    companion object {
        fun fromId(id: String?): SystemMode? = entries.firstOrNull { it.id == id }

        /** Infers the closest unified preset from legacy separate thermal + KProfiles preferences. */
        fun infer(thermalMode: String, kprofilesMode: String): SystemMode =
            when {
                thermalMode == ThermalScenario.MODE_PERFORMANCE ||
                    thermalMode == ThermalScenario.MODE_GAME ||
                    kprofilesMode == KProfiles.MODE_HIGH_PERFORMANCE ||
                    kprofilesMode == KProfiles.MODE_ULTRA_HIGH_PERFORMANCE -> PERFORMANCE
                thermalMode == ThermalScenario.MODE_NORMAL_PLUS -> SMOOTH
                thermalMode == ThermalScenario.MODE_ULTRA_COOL ||
                    kprofilesMode == KProfiles.MODE_COOL_BATTERY ||
                    kprofilesMode == KProfiles.MODE_BATTERY -> ECO
                else -> BALANCED
            }
    }
}
