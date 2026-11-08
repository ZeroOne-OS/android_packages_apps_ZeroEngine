/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.metrics

import android.content.Context
import android.os.SystemClock
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.net.PingMonitor

/**
 * The per game metrics the overlay cannot get from one /proc read: the frame rate history, what the
 * game process costs, the latency of the link and the thermal events that explain a drop.
 *
 * One instance lives for the whole process; [begin] and [end] follow the game.
 */
object GameMetrics {

    val fps = FpsStats()
    val ping = PingMonitor()

    /** The refresh rate the game runs at, set by the overlay so a session report can use it. */
    @Volatile var targetHz: Float = 120f

    private var process: GameProcessStats? = null
    private var throttle: ThrottleLog? = null
    private var packageName: String? = null
    private var lastProcess: GameProcessStats.Sample? = null
    private var lastProcessAt = 0L
    private var batteryStart = -1
    private var batteryNow = -1
    private var beganAt = 0L

    fun begin(context: Context, pkg: String) {
        end()
        beganAt = android.os.SystemClock.elapsedRealtime()
        val app = context.applicationContext
        packageName = pkg
        fps.reset()
        process = GameProcessStats(app)
        throttle = ThrottleLog(app).also { it.start() }
        // A host this app dials itself. The game's own socket is out of reach: reading the tables
        // that would name it is a neverallow for every app domain, system_app included.
        ping.start(prefs(context).pingHost)
    }

    fun end() {
        ping.stop()
        throttle?.stop()
        throttle = null
        process = null
        packageName = null
        lastProcess = null
        lastProcessAt = 0L
        batteryStart = -1
        batteryNow = -1
        beganAt = 0L
        fps.reset()
    }

    fun onFps(value: Float) = fps.add(value)

    /**
     * Percent per hour while the game runs, from the battery level at the start and now. It is a
     * coarse number on purpose: a phone does not report charge finely enough for anything better
     * over a session, and the report says as much.
     */
    fun recordBattery(level: Int) {
        if (level <= 0) return
        if (batteryStart < 0) batteryStart = level
        batteryNow = level
    }

    fun drainPerHour(): Float? {
        val start = batteryStart
        val now = batteryNow
        val began = beganAt
        if (start <= 0 || now < 0 || began <= 0L) return null
        val millis = android.os.SystemClock.elapsedRealtime() - began
        // Under ten minutes the integer percent step is noise, not a measurement
        if (millis < 600_000L || now > start) return null
        return (start - now) * 3_600_000f / millis
    }

    fun summary(targetHz: Float): FpsStats.Summary = fps.summary(targetHz)

    /** Sampled at most every [PROCESS_INTERVAL_MS]; reading /proc on every tick would cost a wakeup. */
    fun processSample(): GameProcessStats.Sample? {
        val stats = process ?: return null
        val pkg = packageName ?: return null
        val now = SystemClock.elapsedRealtime()
        if (now - lastProcessAt < PROCESS_INTERVAL_MS) return lastProcess
        lastProcessAt = now
        lastProcess = stats.sample(pkg)
        return lastProcess
    }

    fun thermalEvents(): List<ThrottleLog.Event> = throttle?.snapshot() ?: emptyList()

    fun thermalCount(): Int = throttle?.count() ?: 0

    fun noteClusterCap(maxKhz: Int?, hwMaxKhz: Int?) {
        throttle?.noteClusterCap(maxKhz, hwMaxKhz)
    }

    private const val PROCESS_INTERVAL_MS = 2000L

    private val prefsByContext = java.util.WeakHashMap<Context, EnginePrefs>()

    private fun prefs(context: Context): EnginePrefs =
        prefsByContext.getOrPut(context.applicationContext) { EnginePrefs(context.applicationContext) }
}
