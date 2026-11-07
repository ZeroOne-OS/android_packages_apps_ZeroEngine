/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.net

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Round trip time to the server the game already talks to.
 *
 * The endpoint comes from the socket table filtered by the game's uid, so nothing has to be
 * configured and nothing is guessed: connecting to that address again costs one handshake every few
 * seconds, and a refused connection still proves the round trip.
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

    fun start(uid: Int) {
        stop()
        if (uid < 0) return
        val worker = HandlerThread("ZeroEnginePing").apply { start() }
        thread = worker
        val looperHandler = Handler(worker.looper)
        handler = looperHandler
        running = true
        this.uid = uid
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

    private var uid = -1

    private val sampleTask =
        object : Runnable {
            override fun run() {
                if (!running) return
                val endpoint = endpoint(uid)
                if (endpoint != null) measure(endpoint)
                handler?.postDelayed(this, INTERVAL_MS)
            }
        }

    private fun measure(endpoint: Endpoint) {
        val started = SystemClock.elapsedRealtime()
        val connected =
            runCatching {
                    Socket().use { socket ->
                        socket.connect(InetSocketAddress(endpoint.address, endpoint.port), TIMEOUT_MS)
                    }
                    true
                }
                .getOrDefault(false)
        val elapsed = SystemClock.elapsedRealtime() - started
        // A refused port answers fast, only a silent timeout is treated as a lost packet
        val ok = connected || elapsed < TIMEOUT_MS
        synchronized(rtts) {
            lastHost = "${endpoint.address}:${endpoint.port}"
            if (ok) {
                rtts.addLast(elapsed)
                while (rtts.size > WINDOW) rtts.removeFirst()
            }
            answered.addLast(ok)
            while (answered.size > WINDOW) answered.removeFirst()
        }
    }

    private class Endpoint(val address: String, val port: Int)

    private fun endpoint(uid: Int): Endpoint? {
        for (table in TABLES) {
            val found = endpointIn(table, uid) ?: continue
            return found
        }
        return null
    }

    private fun endpointIn(table: String, uid: Int): Endpoint? {
        val lines = runCatching { File(table).readLines() }.getOrDefault(emptyList())
        for (line in lines.drop(1)) {
            val parts = line.trim().split(WHITESPACE)
            if (parts.size < 8) continue
            if (parts[7].toIntOrNull() != uid) continue
            if (parts[3] == "0A") continue
            val remote = parts[2]
            val colon = remote.lastIndexOf(':')
            if (colon <= 0) continue
            val port = remote.substring(colon + 1).toIntOrNull(16) ?: continue
            if (port == 0) continue
            val address = ipv4(remote.substring(0, colon)) ?: continue
            if (address.startsWith("127.") || address == "0.0.0.0") continue
            return Endpoint(address, port)
        }
        return null
    }

    private fun ipv4(hex: String): String? {
        if (hex.length != 8) return null
        val value = hex.toLongOrNull(16) ?: return null
        return listOf(0, 8, 16, 24).joinToString(".") { shift ->
            ((value shr shift) and 0xFF).toString()
        }
    }

    private companion object {
        const val INTERVAL_MS = 3000L
        const val TIMEOUT_MS = 1200
        const val WINDOW = 12
        val WHITESPACE = Regex("\\s+")
        val TABLES = listOf("/proc/net/tcp", "/proc/net/udp", "/proc/net/tcp6", "/proc/net/udp6")
    }
}
