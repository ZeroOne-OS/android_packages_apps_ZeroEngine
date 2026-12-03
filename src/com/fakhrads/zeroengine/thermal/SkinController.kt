/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.thermal

import kotlin.math.max
import kotlin.math.min

/**
 * Holds the skin temperature at a target instead of stepping the clocks down a ladder.
 *
 * A ladder caps by temperature alone: mgame's held still for an hour while the back went from
 * 42 to 47 °C, because its next step sat above what the skin sensor read. This is a PI loop with
 * damping on a rising temperature, after the skin controller of Yasvara's MiThermalEngine (by
 * IRedDragonICY), whose gains are used here. Its output is one number from 0 (the floor caps) to
 * 1 (the ceiling caps): below the target it rises slowly back to 1, above it it comes down as far
 * as the heat requires, and it falls at once when the temperature climbs fast.
 */
class SkinController {

    private var integral = 1.0
    private var smoothedC: Double? = null
    private var rateCPerS = 0.0

    /** The last output, 0..1. */
    var output = 1.0
        private set

    /** Advances the loop by [dtS] seconds with the skin at [tempMilliC] and returns the output. */
    fun update(tempMilliC: Long, targetMilliC: Long, dtS: Double): Double {
        val tempC = tempMilliC / 1000.0
        val previous = smoothedC
        val smoothed = previous?.let { it + (tempC - it) * dtS / (SMOOTH_S + dtS) } ?: tempC
        val rate = if (previous != null && dtS > 0.01) (smoothed - previous) / dtS else 0.0
        smoothedC = smoothed
        // A slow estimate of the rate, so sensor jitter does not move the caps
        rateCPerS += (rate - rateCPerS) * dtS / (RATE_TAU_S + dtS)

        val targetC = targetMilliC / 1000.0
        val error = targetC - smoothed
        // Damping fades in over the last D_BAND_C below the target and only brakes warming
        val approach = ((smoothed - (targetC - D_BAND_C)) / D_BAND_C).coerceIn(0.0, 1.0)
        val damping = -KD * approach * max(rateCPerS, 0.0)

        val law = KP * error + integral + damping
        // No integration against a rail: it would hold the caps wrong long after
        val saturated = (law >= 1.0 && error > 0) || (law <= 0.0 && error < 0)
        if (!saturated) integral = (integral + KI * error * dtS).coerceIn(INTEGRAL_MIN, 1.0)

        val wanted = (KP * error + integral + damping).coerceIn(0.0, 1.0)
        output = min(wanted, output + MAX_RISE_PER_S * dtS)
        return output
    }

    private companion object {
        // Output per °C of error, per °C·s, and per °C/s of rise near the target
        const val KP = 0.35
        const val KI = 0.006
        const val KD = 7.5
        const val D_BAND_C = 3.0
        // The output climbs back at most this much per second; it falls as fast as asked
        const val MAX_RISE_PER_S = 0.02
        const val SMOOTH_S = 4.0
        const val RATE_TAU_S = 6.0
        const val INTEGRAL_MIN = -0.5
    }
}
