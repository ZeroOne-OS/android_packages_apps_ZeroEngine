/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.metrics

/**
 * The frame rate the platform reports, once per second, kept as a histogram of the whole session
 * so the report can give the low percentiles instead of an average that hides the dips.
 *
 * These are second scale samples, not per frame times: "1% low" here means the worst 1% of measured
 * seconds, which is what a player feels as a stutter, not a single bad frame inside a good second.
 *
 * A ring of the last 300 seconds used to hold them, so the lows and drops of a long session only
 * described its last five minutes. The histogram covers every second at a fixed cost, in steps of
 * half a frame per second.
 */
class FpsStats {

    private val buckets = IntArray(BUCKETS)
    private var count = 0
    private var total = 0.0
    private var minimum = Float.MAX_VALUE

    @Synchronized
    fun add(fps: Float) {
        if (fps <= 0f) return
        buckets[(fps * STEPS_PER_FPS).toInt().coerceIn(0, BUCKETS - 1)]++
        count++
        total += fps
        if (fps < minimum) minimum = fps
    }

    @Synchronized
    fun reset() {
        buckets.fill(0)
        count = 0
        total = 0.0
        minimum = Float.MAX_VALUE
    }

    data class Summary(
        val average: Float,
        val low5: Float,
        val low1: Float,
        val minimum: Float,
        val drops: Int,
        val samples: Int,
    )

    /**
     * [targetHz] decides what counts as a drop: a second under 90% of the refresh rate the game runs
     * at is a visible stutter, so it is counted separately from the percentiles. A game set to a
     * lower frame rate than the panel is measured against its own: at 90 fps on a 120 Hz panel
     * every single second used to count.
     */
    @Synchronized
    fun summary(targetHz: Float): Summary {
        if (count == 0) return Summary(0f, 0f, 0f, 0f, 0, 0)
        val best = percentile(0.9f)
        val own = RATES.firstOrNull { it >= best * 0.97f } ?: Float.MAX_VALUE
        val floor = if (targetHz > 1f) minOf(targetHz, own) * 0.9f else 54f
        var drops = 0
        for (bucket in 0 until BUCKETS) {
            if (bucketValue(bucket) >= floor) break
            drops += buckets[bucket]
        }
        return Summary(
            average = (total / count).toFloat(),
            low5 = percentile(0.05f),
            low1 = percentile(0.01f),
            minimum = minimum,
            drops = drops,
            samples = count,
        )
    }

    /** The value of the sample at [fraction] of the sorted session, to the half frame. */
    private fun percentile(fraction: Float): Float {
        val index = (count * fraction).toInt().coerceIn(0, count - 1)
        var seen = 0
        for (bucket in 0 until BUCKETS) {
            seen += buckets[bucket]
            if (seen > index) return bucketValue(bucket)
        }
        return bucketValue(BUCKETS - 1)
    }

    private fun bucketValue(bucket: Int): Float = bucket / STEPS_PER_FPS.toFloat()

    private companion object {
        /** The frame rates games are set to. */
        val RATES = floatArrayOf(30f, 40f, 45f, 60f, 90f, 120f, 144f, 165f)
        const val STEPS_PER_FPS = 2
        // Up to 240 fps, past anything a panel here runs at; faster seconds land in the last step
        const val BUCKETS = 240 * STEPS_PER_FPS + 1
    }
}
