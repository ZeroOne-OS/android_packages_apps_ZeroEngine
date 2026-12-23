/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.metrics

import android.content.Context
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.net.PingMonitor

/**
 * The per game metrics the overlay cannot get from one /proc read: the frame rate history, the
 * latency of the link and the thermal events that explain a drop.
 *
 * One instance lives for the whole process; [begin] and [end] follow the game.
 */
object GameMetrics {

    val fps = FpsStats()
    val ping = PingMonitor()

    /**
     * The frame rate the game in front can reach, set by the engine from GameTuning.frameTarget
     * when the game is entered or its profile changes; the overlay and the session report use it.
     */
    @Volatile var targetHz: Float = 120f

    private var throttle: ThrottleLog? = null

    fun begin(context: Context, pkg: String) {
        end()
        val app = context.applicationContext
        fps.reset()
        throttle = ThrottleLog(app).also { it.start() }
        // A host this app dials itself. The game's own socket is out of reach: reading the tables
        // that would name it is a neverallow for every app domain, system_app included.
        // Only for the connection notice, so nothing is dialled while it is switched off
        val prefs = prefs(context)
        if (prefs.networkNotice) ping.start(prefs.pingHost)
    }

    fun end() {
        ping.stop()
        throttle?.stop()
        throttle = null
        fps.reset()
    }

    fun onFps(value: Float) = fps.add(value)

    fun summary(targetHz: Float): FpsStats.Summary = fps.summary(targetHz)

    fun thermalCount(): Int = throttle?.count() ?: 0

    /** Reads how far the CPU is held down; every few seconds is enough. */
    fun noteCpuLimits() {
        throttle?.noteCpuLimits()
    }

    private val prefsByContext = java.util.WeakHashMap<Context, EnginePrefs>()

    private fun prefs(context: Context): EnginePrefs =
        prefsByContext.getOrPut(context.applicationContext) { EnginePrefs(context.applicationContext) }
}
