/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.touch

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.fakhrads.zeroengine.engine.EnginePrefs

/** The touch driver's game mode and its tuning, through the HAL or the sysfs nodes. */
object Touch {

    private const val TAG = "ZeroEngineTouch"
    private const val KEY_BACKEND = "touch_backend"

    // touchfeature mode ids
    const val GAME_MODE = 0
    const val UP_THRESHOLD = 2
    const val TOLERANCE = 3
    const val AIM_SENSITIVITY = 4
    const val TAP_STABILITY = 5
    const val EXPERT_MODE = 6
    const val EDGE_FILTER = 7
    const val PANEL_ORIENTATION = 8
    const val SUPER_REPORT = 202
    const val THP_REPORT_RATE = 1011

    const val RATE_DEFAULT = 120
    const val RATE_SUPER = 240

    data class Range(val min: Int, val max: Int, val def: Int)

    /** The manual tuning values, in the order they are shown. */
    val TUNING =
        linkedMapOf(
            UP_THRESHOLD to Range(0, 4, 3),
            TOLERANCE to Range(0, 4, 2),
            AIM_SENSITIVITY to Range(0, 4, 2),
            TAP_STABILITY to Range(0, 4, 2),
            EDGE_FILTER to Range(0, 3, 2),
        )

    /** Expert mode replaces the manual values with one of the driver's presets. */
    val EXPERT_RANGE = Range(1, 3, 1)

    private val backends = listOf<TouchBackend>(HalBackend, SysfsBackend)

    /** Called on a binder thread when the touch HAL died; the engine sets its state again. */
    @Volatile var onHalDied: (() -> Unit)? = null

    @Volatile private var prefs: SharedPreferences? = null
    @Volatile private var current: TouchBackend = HalBackend

    @Synchronized
    fun attach(context: Context) {
        if (prefs != null) return
        val stored = EnginePrefs.store(context)
        prefs = stored
        stored.getString(KEY_BACKEND, null)
            ?.let { name -> runCatching { Backend.valueOf(name) }.getOrNull() }
            ?.let { current = backendFor(it) }
    }

    var backend: Backend
        get() = current.id
        set(value) {
            if (current.id == value) return
            current = backendFor(value)
            prefs?.edit()?.putString(KEY_BACKEND, value.name)?.apply()
            Log.i(TAG, "Using the $value backend")
        }

    fun isAvailable() = current.isAvailable()

    fun isAvailable(backend: Backend) = backendFor(backend).isAvailable()

    /**
     * Whether the device has a touch backend at all: the HAL declared, or the driver's nodes.
     * False on a phone without Xiaomi's touch driver, where the touch settings have nothing to
     * talk to and a failed backend is not an error to report.
     */
    fun deviceSupported() = HalBackend.isDeclared() || SysfsBackend.isAvailable()

    fun alternativesTo(backend: Backend) = backends.map { it.id }.filter { it != backend }

    /** Game mode also turns on the high report rate, through setSuperReport. */
    fun setGameMode(enabled: Boolean) {
        Log.i(TAG, "Game mode $enabled")
        current.setModeValue(GAME_MODE, if (enabled) 1 else 0)
        setSuperReport(enabled)
    }

    /**
     * Raises the touch report rate on SM8750/SM8735 Novatek THP via THP_REPORT_RATE (1011), and
     * sends legacy SUPER_REPORT (202) for fallback. The driver passes the value to the panel
     * firmware as is, so it is not a rate in Hz: a touch sampling test measured about 590 Hz
     * with 240 written. Measure with the touch test, do not quote a number.
     */
    fun setSuperReport(enabled: Boolean) {
        val rate = if (enabled) RATE_SUPER else RATE_DEFAULT
        current.setModeValue(THP_REPORT_RATE, rate)
        current.setModeValue(SUPER_REPORT, if (enabled) 1 else 0)
    }

    fun setPanelOrientation(rotation: Int) = current.setModeValue(PANEL_ORIENTATION, rotation)

    fun setTuning(mode: Int, value: Int) = current.setModeValue(mode, value)

    fun queryMode(mode: Int): ModeQuery = current.queryMode(mode)

    private fun backendFor(backend: Backend) = backends.first { it.id == backend }
}
