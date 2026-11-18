/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.advisor

/** What the advisor can tell the user to do. The wording lives in [Fragments]. */
enum class Advice { COOL_DOWN, SWITCH_TO_BALANCED, REST_FPS_DROP, CHARGE_HEAT }

/**
 * "If this, do that", in order: the first rule that matches wins. Plain code on purpose: a small
 * model compares numbers badly (it read 45.9 as 46 or more), so it never picks the advice.
 */
object Rulebook {
    /** HeatGuard stops everything here (HeatGuard.TRIGGER_C). Keep the two in step. */
    const val HEAT_STOP_C = 46f

    /** HeatGuard lets go below this (HeatGuard.RELEASE_C): a phone above it is warm. */
    const val WARM_C = 43f

    /** A game that holds less than this while warm is being held back by the heat. */
    const val FPS_FLOOR = 60

    /** A battery this hot while charging needs a break from the charger or the case. */
    const val BATTERY_HOT_C = 40f

    fun pick(f: SessionFacts): Advice? {
        val skin = f.skinC
        val warm = skin != null && skin >= WARM_C
        return when {
            skin != null && skin >= HEAT_STOP_C -> Advice.COOL_DOWN
            // Heavy keeps the CPU floors up: on a long Mobile Legends match it ran hotter than Balanced
            warm && f.profile == TuneProfile.HEAVY -> Advice.SWITCH_TO_BALANCED
            warm && f.fps != null && f.fps < FPS_FLOOR -> Advice.REST_FPS_DROP
            f.batteryC != null && f.batteryC >= BATTERY_HOT_C -> Advice.CHARGE_HEAT
            else -> null
        }
    }
}
