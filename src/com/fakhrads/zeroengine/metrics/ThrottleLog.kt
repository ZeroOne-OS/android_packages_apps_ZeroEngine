/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.metrics

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock

/**
 * Records when the platform changes its thermal status and when a CPU cluster is held under the
 * ceiling it could reach, so a session report can say why the frame rate fell instead of when.
 */
class ThrottleLog(context: Context) {

    private val power = context.applicationContext.getSystemService(PowerManager::class.java)
    private val events = ArrayDeque<Event>()
    private var listener: PowerManager.OnThermalStatusChangedListener? = null
    private var lastCap = Long.MIN_VALUE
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
            if (events.lastOrNull()?.label == label) return
            events.addLast(Event(SystemClock.elapsedRealtime(), label))
            while (events.size > MAX_EVENTS) events.removeFirst()
        }
    }

    /** Called with the slowest cluster ceiling; logs once when it sits under the hardware limit. */
    fun noteClusterCap(maxKhz: Int?, hwMaxKhz: Int?) {
        if (maxKhz == null || hwMaxKhz == null || hwMaxKhz <= 0) return
        val capped = maxKhz < hwMaxKhz
        val value = if (capped) maxKhz.toLong() else -1L
        if (value == lastCap) return
        lastCap = value
        if (capped) note("CPU capped at ${maxKhz / 1000} MHz")
    }

    fun snapshot(): List<Event> = synchronized(events) { events.toList() }

    fun count(): Int = synchronized(events) { events.size }

    fun reset() {
        synchronized(events) { events.clear() }
        lastCap = Long.MIN_VALUE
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
