/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.thermal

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
 *  3. The game profile of a game (Performance, Balanced, Battery).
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
        interactive: Boolean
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
            profile != null -> forProfile(profile)
            global != ThermalScenario.MODE_AUTO ->
                Effective(
                    ThermalScenario.modeToScenario(global, interactive),
                    KProfiles.forThermalMode(global) ?: kprofiles,
                    global,
                    Source.GLOBAL
                )
            else -> Effective(autoScenario, kprofiles, ThermalScenario.MODE_AUTO, Source.AUTO)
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
                    ThermalScenario.NORMAL,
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
