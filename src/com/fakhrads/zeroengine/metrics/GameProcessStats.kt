/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.metrics

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import java.io.File

/**
 * What the game process itself costs, read from /proc.
 *
 * The system monitor shows the whole device, which is useless when a game is pinned on one thread
 * while the GPU idles: this is the number that says whether the frame budget is going to the game.
 */
class GameProcessStats(context: Context) {

    private val activityManager = context.applicationContext.getSystemService(ActivityManager::class.java)

    private var lastPid = -1
    private var lastAt = 0L
    private var lastTicks = 0L
    private var lastCpu = Float.NaN

    data class Sample(
        val pid: Int,
        val cpuPercent: Float,
        val threads: Int,
        val rssMb: Int,
    )

    fun sample(pkg: String): Sample? {
        val pid = pidOf(pkg) ?: return null
        val stat = readStat(pid) ?: return null
        val now = SystemClock.elapsedRealtime()
        val ticks = stat.utime + stat.stime
        var cpu = lastCpu
        if (pid == lastPid && lastAt > 0L && now > lastAt) {
            // Ticks are 10 ms; percent of one core, so 200% means two cores busy
            cpu = ((ticks - lastTicks) * 100_000.0 / (now - lastAt) / CLOCK_TICKS).toFloat()
        }
        lastPid = pid
        lastAt = now
        lastTicks = ticks
        lastCpu = cpu
        return Sample(
            pid = pid,
            cpuPercent = if (cpu.isNaN()) 0f else cpu.coerceAtLeast(0f),
            threads = stat.threads,
            rssMb = (stat.rssPages * PAGE_SIZE_KB / 1024).toInt(),
        )
    }

    fun forget() {
        lastPid = -1
        lastAt = 0L
        lastTicks = 0L
        lastCpu = Float.NaN
    }

    private fun pidOf(pkg: String): Int? =
        runCatching {
                activityManager
                    ?.runningAppProcesses
                    ?.firstOrNull { it.processName == pkg || it.pkgList?.contains(pkg) == true }
                    ?.pid
            }
            .getOrNull()
            ?.takeIf { it > 0 }

    private class Stat(val utime: Long, val stime: Long, val threads: Int, val rssPages: Long)

    private fun readStat(pid: Int): Stat? =
        runCatching {
                val raw = File("/proc/$pid/stat").readText()
                // The process name sits in parentheses and may hold spaces, so fields start after it
                val end = raw.lastIndexOf(')')
                if (end < 0) return@runCatching null
                val fields = raw.substring(end + 2).trim().split(' ')
                if (fields.size < 22) return@runCatching null
                Stat(
                    utime = fields[11].toLong(),
                    stime = fields[12].toLong(),
                    threads = fields[17].toIntOrNull() ?: 0,
                    rssPages = fields[21].toLongOrNull() ?: 0L,
                )
            }
            .getOrNull()

    private companion object {
        const val CLOCK_TICKS = 100.0
        const val PAGE_SIZE_KB = 4L
    }
}
