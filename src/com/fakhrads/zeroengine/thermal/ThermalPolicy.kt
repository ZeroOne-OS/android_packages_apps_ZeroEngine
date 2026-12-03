/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.thermal

import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.games.Profile
import com.fakhrads.zeroengine.kprofiles.KProfiles

/**
 * Which thermal scenario and CPU profile an app gets, in one place, so the engine that applies
 * them and the screens that describe them cannot disagree.
 *
 * The most specific setting wins, and the global ones are only defaults:
 *  1. Ultra Performance as the global mode: the loosest scenario for every app, game or not.
 *     It is the one setting that is meant to override everything (Full range depends on it),
 *     and it holds while the screen is on.
 *  2. The thermal profile set for the app under Per-app thermal profiles.
 *  3. The game profile of a game (Heavy, Performance, Balanced, Battery), with the scenario and
 *     CPU profile the game's advanced settings choose instead of the profile's.
 *  4. The global thermal profile, when it is not Automatic: the default for everything else.
 *  5. Automatic: the scenario the app's category calls for, and the global CPU profile.
 *
 * Before this order a global thermal profile other than Automatic beat the two below it, so a
 * game profile or a per-app profile did nothing while the global one was, say, Normal, and
 * nothing on those screens said so.
 */
object ThermalPolicy {

    enum class Source { OVERRIDE, APP, GAME, GLOBAL, AUTO }

    /**
     * What applies: the sconfig [scenario], the KProfiles mode [kprofiles], the thermal profile
     * [mode] that stands for the scenario on screen (a ThermalScenario.MODE_* value), and where
     * it came from.
     */
    data class Effective(val scenario: Int, val kprofiles: String, val mode: String, val source: Source)

    /**
     * [global] is the global thermal mode, [app] the one set for the app, [profile] the app's game
     * profile or null when it is not a game, [kprofiles] the global CPU profile and
     * [autoScenario] what Automatic picks for the app (its category, or Normal).
     */
    fun resolve(
        global: String,
        app: String,
        profile: Profile?,
        kprofiles: String,
        autoScenario: Int,
        interactive: Boolean,
        gameScenario: Int = EnginePrefs.FOLLOW,
        gameKprofiles: String? = null,
        heatLevel: Int = 0,
    ): Effective =
        when {
            isBypass(global) ->
                Effective(
                    ThermalScenario.modeToScenario(global, interactive),
                    // No limits is for a screen that is on: with it off the CPU profile goes back
                    // to the one the user set, as the scenario goes back to Normal
                    if (interactive) KProfiles.MODE_ULTRA_HIGH_PERFORMANCE else kprofiles,
                    global,
                    Source.OVERRIDE
                )
            app != ThermalScenario.MODE_AUTO ->
                Effective(
                    ThermalScenario.modeToScenario(app, interactive),
                    KProfiles.forThermalMode(app) ?: kprofiles,
                    app,
                    Source.APP
                )
            profile != null ->
                tighten(
                    withGameSettings(forProfile(profile), gameScenario, gameKprofiles),
                    profile,
                    heatLevel,
                    gameScenario,
                    gameKprofiles,
                )
            global != ThermalScenario.MODE_AUTO ->
                Effective(
                    ThermalScenario.modeToScenario(global, interactive),
                    kprofiles,
                    global,
                    Source.GLOBAL
                )
            else -> Effective(autoScenario, kprofiles, ThermalScenario.MODE_AUTO, Source.AUTO)
        }

    /** A game's own scenario and CPU profile, where its advanced settings choose them. */
    private fun withGameSettings(base: Effective, scenario: Int, kprofiles: String?): Effective {
        var out = base
        if (scenario != EnginePrefs.FOLLOW) {
            out = out.copy(
                scenario = scenario,
                mode = if (scenario == ThermalScenario.NORMAL) ThermalScenario.MODE_NORMAL
                else ThermalScenario.MODE_PERFORMANCE,
            )
        }
        if (kprofiles != null) out = out.copy(kprofiles = kprofiles)
        return out
    }

    /**
     * A Balanced or Battery game while the back of the phone is warm, see [GameHeatStep]: a
     * stricter scenario at each [heatLevel], and a lower CPU profile. A scenario or CPU profile
     * chosen in the game's advanced settings is kept.
     */
    private fun tighten(
        base: Effective,
        profile: Profile,
        heatLevel: Int,
        gameScenario: Int,
        gameKprofiles: String?,
    ): Effective {
        if (heatLevel <= 0) return base
        val scenario =
            when (profile) {
                Profile.BALANCED ->
                    if (heatLevel >= 2) ThermalScenario.VIDEO else ThermalScenario.NORMAL
                Profile.BATTERY -> ThermalScenario.VIDEO
                else -> return base
            }
        val kprofiles =
            if (heatLevel >= 2 || profile == Profile.BATTERY) KProfiles.MODE_COOL_BATTERY
            else KProfiles.MODE_BATTERY
        return base.copy(
            scenario = if (gameScenario == EnginePrefs.FOLLOW) scenario else base.scenario,
            kprofiles = gameKprofiles ?: kprofiles,
        )
    }

    private fun forProfile(profile: Profile): Effective =
        when (profile) {
            Profile.HEAVY ->
                Effective(
                    ThermalScenario.HEAVY_GAME,
                    KProfiles.MODE_HIGH_PERFORMANCE,
                    ThermalScenario.MODE_PERFORMANCE,
                    Source.GAME
                )
            Profile.PERFORMANCE ->
                Effective(
                    ThermalScenario.GAME,
                    KProfiles.MODE_HIGH_PERFORMANCE,
                    ThermalScenario.MODE_PERFORMANCE,
                    Source.GAME
                )
            Profile.BALANCED ->
                Effective(
                    ThermalScenario.STRICT_GAME,
                    KProfiles.MODE_BALANCED,
                    ThermalScenario.MODE_NORMAL,
                    Source.GAME
                )
            Profile.BATTERY ->
                Effective(
                    ThermalScenario.NORMAL,
                    KProfiles.MODE_BATTERY,
                    ThermalScenario.MODE_NORMAL,
                    Source.GAME
                )
        }

    private fun isBypass(mode: String) =
        mode == ThermalScenario.MODE_BYPASS || mode == ThermalScenario.MODE_NO_LIMITS
}
