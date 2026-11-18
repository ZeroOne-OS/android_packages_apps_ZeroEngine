/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.advisor

import android.content.Context
import com.fakhrads.zeroengine.R

/** [Fragments] read from the app's string resources, so the advisor follows the system language. */
class AdvisorWords(private val context: Context) : Fragments {
    private fun s(id: Int, vararg args: Any) = context.getString(id, *args)

    override fun appMinutes(app: String, minutes: Int) = s(R.string.advisor_app_minutes, app, minutes)
    override fun appOnly(app: String) = s(R.string.advisor_app_only, app)
    override fun minutesOnly(minutes: Int) = s(R.string.advisor_minutes_only, minutes)
    override fun sessionOnly() = s(R.string.advisor_session_only)

    override fun profile(profile: TuneProfile) =
        s(
            when (profile) {
                TuneProfile.HEAVY -> R.string.advisor_profile_heavy
                TuneProfile.BALANCED -> R.string.advisor_profile_balanced
                TuneProfile.OTHER -> R.string.advisor_profile_other
            }
        )

    override fun skin(celsius: String) = s(R.string.advisor_skin, celsius)
    override fun skinUnknown() = s(R.string.advisor_skin_unknown)
    override fun fps(fps: Int) = s(R.string.advisor_fps, fps)
    override fun chargeWatts(watts: Int) = s(R.string.advisor_charge_watts, watts)
    override fun chargeOnly() = s(R.string.advisor_charge_only)
    override fun battery(celsius: String) = s(R.string.advisor_battery, celsius)

    override fun advice(advice: Advice) =
        s(
            when (advice) {
                Advice.COOL_DOWN -> R.string.advisor_advice_cool_down
                Advice.SWITCH_TO_BALANCED -> R.string.advisor_advice_switch_balanced
                Advice.REST_FPS_DROP -> R.string.advisor_advice_rest_fps
                Advice.CHARGE_HEAT -> R.string.advisor_advice_charge_heat
            }
        )

    override fun withAdvice(advice: String) = s(R.string.advisor_with_advice, advice)
    override fun noChange() = s(R.string.advisor_no_change)

    override val bannedWords: List<String>
        get() = s(R.string.advisor_banned_words).split(',').map { it.trim() }.filter { it.isNotEmpty() }
}
