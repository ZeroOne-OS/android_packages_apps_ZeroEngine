/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.advisor

import java.util.Locale

enum class TuneProfile { BALANCED, HEAVY, OTHER }

enum class Kind { GAME, CHARGING }

/**
 * What the advisor knows about one session. Every field may be missing: a rule or a sentence
 * that needs a missing field is skipped, never guessed.
 */
data class SessionFacts(
    val kind: Kind = Kind.GAME,
    /** Already cleaned with [AppLabel.clean]; null when the label cannot be trusted. */
    val app: String? = null,
    val minutes: Int? = null,
    val profile: TuneProfile? = null,
    /** Back of the phone, the quiet_therm skin sensor. */
    val skinC: Float? = null,
    val fps: Int? = null,
    val chargeWatts: Int? = null,
    val batteryC: Float? = null,
) {
    /** Every number a sentence about these facts may contain, with a dot as the decimal mark. */
    fun numbers(): Set<String> = buildSet {
        minutes?.let { add(it.toString()) }
        skinC?.let { add(one(it)) }
        fps?.let { add(it.toString()) }
        chargeWatts?.let { add(it.toString()) }
        batteryC?.let { add(one(it)) }
    }

    companion object {
        fun one(value: Float): String = String.format(Locale.ROOT, "%.1f", value)
    }
}
