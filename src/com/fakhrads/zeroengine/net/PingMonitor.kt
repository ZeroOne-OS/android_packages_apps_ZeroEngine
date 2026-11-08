/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.net

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Round trip time and jitter to a host this app dials itself.
 *
 * It used to find the server the game was already talking to by reading the socket tables in
 * /proc/net and filtering them by the game's uid. That cannot be done from an app at all:
 * private/app.te carries `neverallow { appdomain -shell } proc_net_tcp_udp:file *;`, with no
 * exception for system_app, and a neverallow is a build time assertion that no vendor sepolicy can
 * override. The tables were therefore always denied, the figures were never real, and the rule that
 * claimed to allow them broke the build instead.
 *
 * What is left is still worth showing: the round trip and its jitter to a host this app chooses.
 * That is the shape of the connection - a latency climb or a loss spike shows up here too - but it
 * is this app's dial, not the game's socket, so the panel must not present it as the game's ping.
 */
class PingMonitor {

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var running = false

    private val rtts = ArrayDeque<Long>()
    private val answered = ArrayDeque<Boolean>()
    private var lastHost: String? = null

    data class Result(
        val host: String,
        val rttMs: Int,
        val jitterMs: Int,
        val lossPercent: Int,
        val attempts: Int,
    )

    fun start(host: String, port: Int = DEFAULT_PORT) {
        stop()
        if (host.isBlank()) return
        target = Host(host, port)
        val worker = HandlerThread("ZeroEnginePing").apply { start() }
        thread = worker
        val looperHandler = Handler(worker.looper)
        handler = looperHandler
        running = true
        looperHandler.post(sampleTask)
    }

    fun stop() {
        running = false
        handler?.removeCallbacksAndMessages(null)
        handler = null
        thread?.quitSafely()
        thread = null
        synchronized(rtts) {
            rtts.clear()
            answered.clear()
            lastHost = null
        }
    }

    fun latest(): Result? =
        synchronized(rtts) {
            if (rtts.isEmpty()) return null
            var total = 0L
            for (value in rtts) total += value
            var jitter = 0.0
            if (rtts.size > 1) {
                var sum = 0L
                var previous = rtts.first()
                for (index in 1 until rtts.size) {
                    val current = rtts[index]
                    sum += abs(current - previous)
                    previous = current
                }
                jitter = sum.toDouble() / (rtts.size - 1)
            }
            val attempts = answered.size
            var lost = 0
            for (ok in answered) if (!ok) lost++
            Result(
                host = lastHost ?: "",
                rttMs = (total.toDouble() / rtts.size).roundToInt(),
                jitterMs = jitter.roundToInt(),
                lossPercent = if (attempts == 0) 0 else lost * 100 / attempts,
                attempts = attempts,
            )
        }

    private var target: Host? = null

    private val sampleTask =
        object : Runnable {
            override fun run() {
                if (!running) return
                target?.let { measure(it) }
                handler?.postDelayed(this, INTERVAL_MS)
            }
        }

    private fun measure(host: Host) {
        val started = SystemClock.elapsedRealtime()
        val connected =
            runCatching {
                    Socket().use { socket ->
                        socket.connect(InetSocketAddress(host.address, host.port), TIMEOUT_MS)
                    }
                    true
                }
                .getOrDefault(false)
        val elapsed = SystemClock.elapsedRealtime() - started
        // A refused port answers fast, only a silent timeout is treated as a lost packet
        val ok = connected || elapsed < TIMEOUT_MS
        synchronized(rtts) {
            lastHost = "${host.address}:${host.port}"
            if (ok) {
                rtts.addLast(elapsed)
                while (rtts.size > WINDOW) rtts.removeFirst()
            }
            answered.addLast(ok)
            while (answered.size > WINDOW) answered.removeFirst()
        }
    }

    private class Host(val address: String, val port: Int)

    private companion object {
        const val INTERVAL_MS = 3000L
        const val TIMEOUT_MS = 1200
        const val WINDOW = 12
        const val DEFAULT_PORT = 443
    }
}
