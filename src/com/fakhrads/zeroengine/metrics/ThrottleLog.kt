/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.metrics

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import java.io.File

/**
 * Records when the platform changes its thermal status and when a CPU cluster is held under the
 * ceiling it could reach, so a session report can say why the frame rate fell instead of when.
 */
class ThrottleLog(context: Context) {

    private val power = context.applicationContext.getSystemService(PowerManager::class.java)
    private val events = ArrayDeque<Event>()
    private var listener: PowerManager.OnThermalStatusChangedListener? = null
    private val limits = LimitSteps()
    private val policies by lazy {
        File("/sys/devices/system/cpu/cpufreq").listFiles { f -> f.name.startsWith("policy") }.orEmpty()
    }
    private var total = 0
    private var lastStatus = PowerManager.THERMAL_STATUS_NONE

    data class Event(val at: Long, val label: String)

    fun start() {
        if (listener != null) return
        lastStatus = PowerManager.THERMAL_STATUS_NONE
        // The listener is called once with the current status as soon as it is added. That call
        // and a status going back to normal were counted as throttles, so every session reported
        // at least one; only a change to a throttling status counts now.
        val registration =
            PowerManager.OnThermalStatusChangedListener { status ->
                val changed = status != lastStatus
                lastStatus = status
                if (changed && status >= PowerManager.THERMAL_STATUS_LIGHT) note(statusLabel(status))
            }
        listener = registration
        runCatching { power?.addThermalStatusListener(registration) }
    }

    fun stop() {
        listener?.let { registration -> runCatching { power?.removeThermalStatusListener(registration) } }
        listener = null
    }

    fun note(label: String) {
        synchronized(events) {
            total++
            events.addLast(Event(SystemClock.elapsedRealtime(), label))
            while (events.size > MAX_EVENTS) events.removeFirst()
        }
    }

    /**
     * Looks at every CPU cluster's limit, and counts one event each time the tightest of them
     * comes down by another tenth of what the hardware can do. Only the monitor's readings used
     * to be looked at, so nothing was counted while it was hidden, and then only the smallest
     * number of all clusters: the fast cores could be held low without it showing.
     */
    fun noteCpuLimits() {
        val tightest =
            policies.mapNotNull { dir ->
                val max = khz(dir, "scaling_max_freq") ?: return@mapNotNull null
                val top = khz(dir, "cpuinfo_max_freq")?.takeIf { it > 0 } ?: return@mapNotNull null
                max.toFloat() / top to max
            }.minByOrNull { it.first } ?: return
        if (limits.next(tightest.first)) note("CPU capped at ${tightest.second / 1000} MHz")
    }

    private fun khz(dir: File, name: String): Int? =
        runCatching { File(dir, name).readText().trim().toInt() }.getOrNull()

    fun snapshot(): List<Event> = synchronized(events) { events.toList() }

    fun count(): Int = synchronized(events) { total }

    fun reset() {
        synchronized(events) {
            events.clear()
            total = 0
        }
        limits.reset()
    }

    private fun statusLabel(status: Int): String =
        when (status) {
            PowerManager.THERMAL_STATUS_NONE -> "Thermal normal"
            PowerManager.THERMAL_STATUS_LIGHT -> "Thermal light"
            PowerManager.THERMAL_STATUS_MODERATE -> "Thermal moderate"
            PowerManager.THERMAL_STATUS_SEVERE -> "Thermal severe"
            PowerManager.THERMAL_STATUS_CRITICAL -> "Thermal critical"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "Thermal emergency"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "Thermal shutdown"
            else -> "Thermal status $status"
        }

    private companion object {
        const val MAX_EVENTS = 24
    }
}

/** Turns the share of the hardware's speed that is allowed into steps down worth counting. */
class LimitSteps {
    private var level = 1f

    /** True when [share] is a tenth or more below what it was; small moves count for nothing. */
    fun next(share: Float): Boolean {
        val down = share <= level - STEP
        if (down || share >= level + STEP || share >= 1f) level = share.coerceAtMost(1f)
        return down
    }

    fun reset() {
        level = 1f
    }

    private companion object {
        const val STEP = 0.0999f
    }
}
