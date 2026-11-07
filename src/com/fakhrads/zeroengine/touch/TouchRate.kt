/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.touch

/**
 * What the touch driver actually holds for its report rate.
 *
 * This reads the value back from the driver instead of remembering what was written, because the
 * panel firmware clamps it and the number is not a rate in Hz: the touch test measured about 590 Hz
 * with 240 written. The HUD therefore shows the driver's mode value, not a promise of a frequency.
 */
object TouchRate {

    const val MODE_UNKNOWN = "—"

    /** The value the driver reports for the high report rate mode, or null when unsupported. */
    fun reported(): Int? = runCatching { Touch.queryMode(Touch.THP_REPORT_RATE).cur }.getOrNull()

    /** The label the overlay shows: the driver value when known, a dash when it is not. */
    fun label(): String {
        val value = reported() ?: return MODE_UNKNOWN
        return if (value >= Touch.RATE_SUPER) "${value}*" else value.toString()
    }
}
