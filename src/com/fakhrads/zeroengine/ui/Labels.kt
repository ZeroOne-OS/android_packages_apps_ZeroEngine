/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui

import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.games.GameModes
import com.fakhrads.zeroengine.games.Profile
import com.fakhrads.zeroengine.kprofiles.KProfiles
import com.fakhrads.zeroengine.thermal.SystemMode
import com.fakhrads.zeroengine.thermal.ThermalScenario

/** The KProfiles modes in the order they are offered. */
val KPROFILES_MODES =
    listOf(
        KProfiles.MODE_DISABLED,
        KProfiles.MODE_COOL_BATTERY,
        KProfiles.MODE_BATTERY,
        KProfiles.MODE_BALANCED,
        KProfiles.MODE_HIGH_PERFORMANCE,
        KProfiles.MODE_ULTRA_HIGH_PERFORMANCE,
    )

/** The thermal modes in the order they are offered; GAME and NO_LIMITS are old names. */
val THERMAL_MODES =
    listOf(
        ThermalScenario.MODE_AUTO,
        ThermalScenario.MODE_ULTRA_COOL,
        ThermalScenario.MODE_NORMAL,
        ThermalScenario.MODE_NORMAL_PLUS,
        ThermalScenario.MODE_PERFORMANCE,
        ThermalScenario.MODE_BYPASS,
    )

fun kprofilesLabel(mode: String) =
    when (mode) {
        KProfiles.MODE_COOL_BATTERY -> R.string.hero_kprofiles_cool_battery
        KProfiles.MODE_BATTERY -> R.string.hero_kprofiles_battery
        KProfiles.MODE_BALANCED -> R.string.hero_kprofiles_balanced
        KProfiles.MODE_HIGH_PERFORMANCE -> R.string.hero_kprofiles_high_performance
        KProfiles.MODE_ULTRA_HIGH_PERFORMANCE -> R.string.hero_kprofiles_ultra_performance
        else -> R.string.hero_kprofiles_disabled
    }

fun kprofilesSummary(mode: String) =
    when (mode) {
        KProfiles.MODE_COOL_BATTERY -> R.string.kprofiles_summary_cool_battery
        KProfiles.MODE_BATTERY -> R.string.kprofiles_summary_battery
        KProfiles.MODE_BALANCED -> R.string.kprofiles_summary_balanced
        KProfiles.MODE_HIGH_PERFORMANCE -> R.string.kprofiles_summary_high_performance
        KProfiles.MODE_ULTRA_HIGH_PERFORMANCE -> R.string.kprofiles_summary_ultra_performance
        else -> R.string.kprofiles_summary_disabled
    }

/** Normalizes the old mode names to the ones offered now. */
fun thermalChoice(mode: String) =
    when (mode) {
        ThermalScenario.MODE_GAME -> ThermalScenario.MODE_PERFORMANCE
        ThermalScenario.MODE_NO_LIMITS -> ThermalScenario.MODE_BYPASS
        in THERMAL_MODES -> mode
        else -> ThermalScenario.MODE_AUTO
    }

fun thermalLabel(mode: String) =
    when (thermalChoice(mode)) {
        ThermalScenario.MODE_ULTRA_COOL -> R.string.hero_thermal_ultra_cool
        ThermalScenario.MODE_NORMAL -> R.string.hero_thermal_normal
        ThermalScenario.MODE_NORMAL_PLUS -> R.string.hero_thermal_normal_plus
        ThermalScenario.MODE_PERFORMANCE -> R.string.hero_thermal_performance
        ThermalScenario.MODE_BYPASS -> R.string.hero_thermal_bypass
        else -> R.string.hero_thermal_auto
    }

fun thermalSummary(mode: String) =
    when (thermalChoice(mode)) {
        ThermalScenario.MODE_ULTRA_COOL -> R.string.thermal_summary_ultra_cool
        ThermalScenario.MODE_NORMAL -> R.string.thermal_summary_normal
        ThermalScenario.MODE_NORMAL_PLUS -> R.string.thermal_summary_normal_plus
        ThermalScenario.MODE_PERFORMANCE -> R.string.thermal_summary_performance
        ThermalScenario.MODE_BYPASS -> R.string.thermal_summary_bypass
        else -> R.string.thermal_summary_auto
    }

fun isThermalBypass(mode: String) =
    mode == ThermalScenario.MODE_BYPASS || mode == ThermalScenario.MODE_NO_LIMITS

fun profileName(profile: Profile) =
    when (profile) {
        Profile.HEAVY -> R.string.profile_heavy
        Profile.PERFORMANCE -> R.string.profile_performance
        Profile.BALANCED -> R.string.profile_balanced
        Profile.BATTERY -> R.string.profile_battery
    }

/** The summary of [profile]; the battery one takes [GameModes.BATTERY_FPS]. */
fun profileSummary(profile: Profile) =
    when (profile) {
        Profile.HEAVY -> R.string.profile_heavy_summary
        Profile.PERFORMANCE -> R.string.profile_performance_summary
        Profile.BALANCED -> R.string.profile_balanced_summary
        Profile.BATTERY -> R.string.profile_battery_summary
    }

fun systemModeLabel(mode: SystemMode) =
    when (mode) {
        SystemMode.ECO -> R.string.system_mode_eco
        SystemMode.BALANCED -> R.string.system_mode_balanced
        SystemMode.SMOOTH -> R.string.system_mode_smooth
        SystemMode.PERFORMANCE -> R.string.system_mode_performance
    }

fun systemModeSummary(mode: SystemMode) =
    when (mode) {
        SystemMode.ECO -> R.string.system_mode_eco_summary
        SystemMode.BALANCED -> R.string.system_mode_balanced_summary
        SystemMode.SMOOTH -> R.string.system_mode_smooth_summary
        SystemMode.PERFORMANCE -> R.string.system_mode_performance_summary
    }
