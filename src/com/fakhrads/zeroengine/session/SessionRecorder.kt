/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.session

import android.content.Context
import android.os.Handler
import android.os.HandlerThread

/**
 * Turns the live samples into one row per session.
 *
 * Everything is written on its own thread: the overlay asks for a sample once a second and must not
 * wait on a disk write. Aggregation happens in memory, only one sample in [SAMPLE_EVERY] is stored.
 */
class SessionRecorder(context: Context) {

    private val store = SessionStore(context)
    private val thread = HandlerThread("ZeroEngineSession").apply { start() }
    private val handler = Handler(thread.looper)

    private var sessionId = -1L
    private var packageName: String? = null
    private var startedAt = 0L
    private var notes = 0
    private var fpsTotal = 0.0
    private var fpsCount = 0
    private var fpsMinimum = Float.MAX_VALUE
    private var maxCpuTemp = Float.NaN
    private var maxBoardTemp = Float.NaN
    private var maxSkinTemp = Float.NaN
    private var profile: String? = null
    private var batteryLast = -1
    /** Percent lost and reports seen while the phone ran on its battery. */
    private var drained = 0
    private var unpluggedNotes = 0

    data class Summary(val low5: Float, val low1: Float, val drops: Int, val throttles: Int)

    fun start(pkg: String, profileName: String? = null) {
        if (packageName != null) return
        packageName = pkg
        profile = profileName
        startedAt = System.currentTimeMillis()
        notes = 0
        fpsTotal = 0.0
        fpsCount = 0
        fpsMinimum = Float.MAX_VALUE
        maxCpuTemp = Float.NaN
        maxBoardTemp = Float.NaN
        maxSkinTemp = Float.NaN
        batteryLast = -1
        drained = 0
        unpluggedNotes = 0
        val at = startedAt
        handler.post {
            sessionId = store.insertSession(pkg, at)
        }
    }

    fun note(
        fps: Float,
        cpuLoad: Float?,
        gpuLoad: Float?,
        cpuMhz: Int?,
        gpuMhz: Long?,
        cpuTemp: Float?,
        boardTemp: Float?,
        battery: Int,
        skinTemp: Float? = null,
        charging: Boolean = false,
    ) {
        if (packageName == null) return
        notes++
        if (skinTemp != null && (maxSkinTemp.isNaN() || skinTemp > maxSkinTemp)) maxSkinTemp = skinTemp
        if (fps > 0f) {
            fpsTotal += fps
            fpsCount++
            if (fps < fpsMinimum) fpsMinimum = fps
        }
        if (cpuTemp != null && (maxCpuTemp.isNaN() || cpuTemp > maxCpuTemp)) maxCpuTemp = cpuTemp
        if (boardTemp != null && (maxBoardTemp.isNaN() || boardTemp > maxBoardTemp)) {
            maxBoardTemp = boardTemp
        }
        if (battery > 0) {
            // Time on the charger says nothing about how fast the game drains the battery
            if (!charging) {
                unpluggedNotes++
                if (batteryLast > battery) drained += batteryLast - battery
            }
            batteryLast = battery
        }
        if (notes % SAMPLE_EVERY != 0) return
        val at = System.currentTimeMillis()
        handler.post {
            if (sessionId < 0) return@post
            store.insertSample(
                sessionId,
                at,
                fps,
                cpuLoad,
                gpuLoad,
                cpuMhz,
                gpuMhz,
                cpuTemp,
                boardTemp,
                battery,
            )
        }
    }

    fun stop(summary: Summary?) {
        if (packageName == null) return
        packageName = null
        val endedAt = System.currentTimeMillis()
        val seconds = ((endedAt - startedAt) / 1000).toInt()
        val average = if (fpsCount > 0) (fpsTotal / fpsCount).toFloat() else 0f
        val minimum = if (fpsMinimum == Float.MAX_VALUE) 0f else fpsMinimum
        val drain =
            (if (notes > 0) seconds.toFloat() * unpluggedNotes / notes else 0f).let { unplugged ->
                if (unplugged > 60f) drained * 3600f / unplugged else null
            }
        val cpuTemp = if (maxCpuTemp.isNaN()) null else maxCpuTemp
        val boardTemp = if (maxBoardTemp.isNaN()) null else maxBoardTemp
        val skinTemp = if (maxSkinTemp.isNaN()) null else maxSkinTemp
        val profileName = profile
        handler.post {
            if (sessionId < 0) return@post
            store.finishSession(
                sessionId,
                endedAt,
                seconds,
                average,
                minimum,
                summary?.low5 ?: 0f,
                summary?.low1 ?: 0f,
                summary?.drops ?: 0,
                summary?.throttles ?: 0,
                cpuTemp,
                boardTemp,
                drain,
                skinTemp,
                profileName,
            )
            sessionId = -1
        }
    }

    fun recent(limit: Int): List<SessionStore.Summary> = store.recent(limit)

    fun curve(sessionId: Long): FloatArray = store.curve(sessionId)

    fun shutdown() {
        thread.quitSafely()
    }

    private companion object {
        // One stored sample per five seconds keeps a two hour session under 1500 rows
        const val SAMPLE_EVERY = 5
    }
}
