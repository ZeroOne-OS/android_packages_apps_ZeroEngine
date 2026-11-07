/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.metrics

/**
 * The frame rate the platform reports, once per second, kept in a ring buffer so the overlay can
 * report the low percentiles instead of an average that hides the dips.
 *
 * These are second scale samples, not per frame times: "1% low" here means the worst 1% of measured
 * seconds, which is what a player feels as a stutter, not a single bad frame inside a good second.
 */
class FpsStats(private val capacity: Int = 300) {

    private val values = FloatArray(capacity)
    private var cursor = 0
    private var size = 0

    fun add(fps: Float) {
        if (fps <= 0f) return
        values[cursor] = fps
        cursor = (cursor + 1) % capacity
        if (size < capacity) size++
    }

    fun reset() {
        cursor = 0
        size = 0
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
     * at is a visible stutter, so it is counted separately from the percentiles.
     */
    fun summary(targetHz: Float): Summary {
        if (size == 0) return Summary(0f, 0f, 0f, 0f, 0, 0)
        val copy = FloatArray(size)
        for (index in 0 until size) copy[index] = values[index]
        copy.sort()
        var total = 0.0
        for (value in copy) total += value
        val floor = if (targetHz > 1f) targetHz * 0.9f else 54f
        var drops = 0
        for (value in copy) if (value < floor) drops++
        return Summary(
            average = (total / copy.size).toFloat(),
            low5 = copy[percentileIndex(0.05f)],
            low1 = copy[percentileIndex(0.01f)],
            minimum = copy[0],
            drops = drops,
            samples = copy.size,
        )
    }

    private fun percentileIndex(fraction: Float): Int =
        (size * fraction).toInt().coerceIn(0, size - 1)
}
