/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.battery

import android.os.SystemClock

/**
 * Counts what the battery did since monitoring started, the way a battery app does it: how long the
 * screen was on and off, how much charge each of those cost, and how much of the screen off time the
 * phone was actually asleep.
 *
 * Deep sleep is the difference between the two clocks: [SystemClock.elapsedRealtime] keeps counting
 * while the CPU is suspended and [SystemClock.uptimeMillis] does not, so the gap between them is
 * exactly the time the phone spent asleep. That is the same trick the framework uses, and it needs
 * no kernel interface.
 *
 * Every interval is attributed to the state at its start. With a five second refresh a screen
 * transition can cost one interval of accuracy, which is why the numbers are shown as minutes and
 * not as seconds.
 */
class BatterySession {

    data class Totals(
        val durationMs: Long,
        val screenOnMs: Long,
        val screenOffMs: Long,
        val deepSleepMs: Long,
        val awakeMs: Long,
        /** Charge used while the screen was on, in milliamp hours. */
        val screenOnMah: Float?,
        /** Charge used while the screen was off, in milliamp hours. */
        val screenOffMah: Float?,
        /** Percent per hour while the screen was on. */
        val activePerHour: Float?,
        /** Percent per hour while the screen was off. */
        val idlePerHour: Float?,
        val onPercent: Float?,
        val offPercent: Float?,
        val sleepShare: Float?,
    )

    private var startedAt = 0L
    private var lastAt = 0L
    private var lastInteractive = true
    private var lastCounterMah = -1f
    private var lastElapsed = 0L
    private var lastUptime = 0L

    private var screenOnMs = 0L
    private var screenOffMs = 0L
    private var deepSleepMs = 0L
    private var awakeMs = 0L
    private var onMah = 0f
    private var offMah = 0f
    private var capacityMah = 0f

    /** True once at least one interval has been accounted for. */
    val hasData: Boolean get() = startedAt > 0L && lastAt > startedAt

    fun reset() {
        startedAt = 0L
        lastAt = 0L
        lastCounterMah = -1f
        lastElapsed = 0L
        lastUptime = 0L
        screenOnMs = 0L
        screenOffMs = 0L
        deepSleepMs = 0L
        awakeMs = 0L
        onMah = 0f
        offMah = 0f
    }

    /**
     * Folds one reading into the totals. [interactive] is the screen state now, and it applies to
     * the interval that just ended.
     */
    fun update(reading: BatteryMonitor.Reading, interactive: Boolean, capacityHint: Int?) {
        val elapsed = SystemClock.elapsedRealtime()
        val uptime = SystemClock.uptimeMillis()
        val counter = reading.chargeCounterMah?.toFloat() ?: -1f
        if (capacityHint != null && capacityHint > 0) capacityMah = capacityHint.toFloat()

        if (startedAt == 0L) {
            startedAt = elapsed
            lastAt = elapsed
            lastElapsed = elapsed
            lastUptime = uptime
            lastInteractive = interactive
            lastCounterMah = counter
            return
        }

        val delta = elapsed - lastAt
        if (delta <= 0L) return

        val slept = (elapsed - lastElapsed) - (uptime - lastUptime)
        val sleptClamped = slept.coerceIn(0L, delta)
        val used = if (counter >= 0f && lastCounterMah >= 0f) (lastCounterMah - counter) else 0f

        if (lastInteractive) {
            screenOnMs += delta
            if (used > 0f) onMah += used
        } else {
            screenOffMs += delta
            if (used > 0f) offMah += used
            // The phone can only be asleep with the screen off
            deepSleepMs += sleptClamped
            awakeMs += (delta - sleptClamped).coerceAtLeast(0L)
        }

        lastAt = elapsed
        lastElapsed = elapsed
        lastUptime = uptime
        lastInteractive = interactive
        lastCounterMah = counter
    }

    fun totals(): Totals {
        val duration = if (startedAt == 0L) 0L else lastAt - startedAt
        val hasCounter = onMah > 0f || offMah > 0f
        val capacity = capacityMah
        val onPercent = if (hasCounter && capacity > 0f) onMah * 100f / capacity else null
        val offPercent = if (hasCounter && capacity > 0f) offMah * 100f / capacity else null
        val onHours = screenOnMs / 3_600_000f
        val offHours = screenOffMs / 3_600_000f
        return Totals(
            durationMs = duration,
            screenOnMs = screenOnMs,
            screenOffMs = screenOffMs,
            deepSleepMs = deepSleepMs,
            awakeMs = awakeMs,
            screenOnMah = if (hasCounter) onMah else null,
            screenOffMah = if (hasCounter) offMah else null,
            activePerHour = if (onPercent != null && onHours > 0.01f) onPercent / onHours else null,
            idlePerHour = if (offPercent != null && offHours > 0.01f) offPercent / offHours else null,
            onPercent = onPercent,
            offPercent = offPercent,
            sleepShare = if (screenOffMs > 0L) deepSleepMs * 100f / screenOffMs else null,
        )
    }
}
