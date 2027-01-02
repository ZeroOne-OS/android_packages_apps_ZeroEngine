/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.thermal

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import com.fakhrads.zeroengine.device.DeviceConfig
import com.fakhrads.zeroengine.engine.NativeEngine
import com.fakhrads.zeroengine.tuning.KernelTweaks
import java.io.File
import kotlin.math.pow

/**
 * Holds a Balanced or Battery game at a skin temperature, the way Yasvara's MiThermalEngine does
 * for its balanced gaming profile, with mi_thermald still running underneath as the safety net.
 *
 * Recorded on onyx over an hour of Delta Force on Balanced (mgame): mi_thermald lowered the CPU
 * limits once and then held them while the back climbed from 42 to 47 °C. Here a [SkinController]
 * follows [VirtualSkin] (the sensor mi_thermald itself uses) every [POLL_MS] and places each CPU
 * cluster and the GPU between a floor and a ceiling:
 *  - the ceilings sit at the efficiency knee Yasvara measured on onyx, above which a cluster pays
 *    two to three times the watts per extra MHz, so even a cool phone does not spend its headroom
 *    on clocks that give little;
 *  - a cluster follows output^exponent, so the prime cluster comes down first and the little
 *    cluster last;
 *  - from the emergency temperature every cluster goes to its emergency floor at once.
 * Target, policies, floors, ceilings, exponents and the GPU range come from device.json
 * (game_skin_loop, see [DeviceConfig]); a device without that block has no loop, and its games
 * run on the scenario and KProfiles alone. The POCO F7 values are the SKIN_BALANCED_GAMING ones of
 * github.com/Yasvara/android_hardware_xiaomi_thermal (src/ss.rs, by IRedDragonICY), with the GPU
 * floor at the 644 MHz the power HAL holds while SurfaceFlinger blurs, which KernelTweaks also
 * keeps as the lowest safe GPU maximum, instead of Yasvara's 515 MHz.
 *
 * The caps are added limits: scaling_max_freq and kgsl max_clock_mhz are requests of their own,
 * and the kernel takes the tightest of them, mi_thermald's included. Reading either node gives that
 * tightest limit, so what it reads is never put back: the end of a game writes the hardware's
 * highest step instead, and then Expert mode's own limits again. A node holds one request for both,
 * so a cap never goes above the maximum chosen in Expert mode. The nodes held are kept on disk,
 * so [repair] lets go of them after a ZeroEngine that died in a game. Engine thread only.
 *
 * With zeroengined running ([NativeEngine]) the daemon holds the game instead, with the same
 * controller ported line for line: a crash in ZeroEngine then puts the caps back at once instead
 * of at its next start. This loop runs only when the daemon is missing or turns the game down, and
 * takes over for the rest of a game whose daemon died.
 */
class GameSkinLoop(private val context: Context, private val handler: Handler) {

    private val store =
        context.createDeviceProtectedStorageContext()
            .getSharedPreferences(STORE, Context.MODE_PRIVATE)

    private val config = DeviceConfig.gameSkinLoop
    private val clusters: List<Cluster> by lazy(::findClusters)
    private val gpu: Gpu? by lazy(::findGpu)

    private var pkg: String? = null
    /** zeroengined holds [pkg], not this loop. */
    private var byDaemon = false
    private var controller = SkinController()
    private var lastTick = 0L
    private var loggedOutput = -1.0

    private val poll =
        object : Runnable {
            override fun run() {
                tick()
                handler.postDelayed(this, POLL_MS)
            }
        }

    /** Follows [game], the Balanced or Battery game being played, or null when there is none. */
    fun track(game: String?) {
        if (config == null || game == pkg) return
        handler.removeCallbacks(poll)
        pkg = game
        if (game == null) {
            if (byDaemon) NativeEngine.stopSkinLoop()
            byDaemon = false
            restore()
            // The limits of Expert mode share these nodes, and letting go lifted them too
            KernelTweaks.reapplyLimits(context)
            return
        }
        // The daemon keeps to the maximums written through it; one that restarted knows of none
        KernelTweaks.reapplyLimits(context)
        if (NativeEngine.startSkinLoop(game)) {
            // What this loop held for an earlier game goes back before the daemon takes the nodes
            restore()
            byDaemon = true
            Log.i(TAG, "zeroengined holds $game")
            return
        }
        if (byDaemon) NativeEngine.stopSkinLoop()
        byDaemon = false
        startLocal()
    }

    /** zeroengined died: this loop holds the game for the rest of it. Engine thread only. */
    fun daemonDied() {
        if (!byDaemon) return
        byDaemon = false
        if (pkg == null) return
        Log.w(TAG, "zeroengined died in a game, holding it here")
        startLocal()
    }

    private fun startLocal() {
        controller = SkinController()
        lastTick = 0L
        loggedOutput = -1.0
        handler.post(poll)
    }

    /** Puts back the limits a ZeroEngine that died in a game left applied. */
    fun repair() {
        if (store.all.isNotEmpty()) {
            Log.i(TAG, "Putting back the limits of an earlier run")
            restore()
        }
    }

    private fun tick() {
        val cfg = config ?: return
        if (pkg == null) return
        val skin = VirtualSkin.readMilliC() ?: return
        val now = SystemClock.elapsedRealtime()
        val dt = if (lastTick == 0L) POLL_MS / 1000.0 else ((now - lastTick) / 1000.0).coerceIn(0.1, 10.0)
        lastTick = now
        val out = controller.update(skin, cfg.targetMc, dt)
        val emergency = skin >= cfg.emergencyMc
        val chosen = KernelTweaks.maxLimits(context)

        clusters.forEach { cluster ->
            val position = if (out >= 1.0) 1.0 else if (out <= 0.0) 0.0 else out.pow(cluster.exponent)
            val cap = if (emergency) cluster.emergency else cluster.cap(position)
            write(cluster.node, minOf(cap, chosen[cluster.node] ?: cap), cluster.top)
        }
        gpu?.let {
            val cap = it.cap(if (emergency) 0.0 else out)
            write(it.node, minOf(cap, chosen[it.node] ?: cap), it.top)
        }

        if (kotlin.math.abs(out - loggedOutput) >= 0.1 || (out == 1.0) != (loggedOutput == 1.0)) {
            loggedOutput = out
            Log.i(TAG, "Skin %.1f °C (target %.1f) -> output %.2f%s".format(
                skin / 1000.0, cfg.targetMc / 1000.0, out, if (emergency) ", emergency floors" else ""))
        }
    }

    /**
     * Asks for [cap] on [node]; [top] is what lets go of it again. What the node reads is never
     * kept for that: it is the tightest of every request, so a thermal limit of the moment would
     * come back as ours and hold until the next reboot.
     */
    private fun write(node: String, cap: Long, top: Long) {
        val current = read(node) ?: return
        val value = cap.toString()
        store.edit().putString(KEY_ORIGINAL + node, top.toString()).apply()
        // Also when the node already reads the value: that can be someone else's limit
        val asked = store.getString(KEY_MINE + node, null) == value && current == value
        if (!asked && !put(node, value)) return
        store.edit().putString(KEY_MINE + node, value).apply()
    }

    private fun restore() {
        val held =
            store.all.filterKeys { it.startsWith(KEY_ORIGINAL) }
                .mapKeys { it.key.removePrefix(KEY_ORIGINAL) }
        for ((node, saved) in held) {
            // A state saved by an older version holds what the node read, which may be a limit
            val top = clusters.firstOrNull { it.node == node }?.top ?: gpu?.takeIf { it.node == node }?.top
            put(node, top?.toString() ?: saved as? String ?: continue)
        }
        if (held.isNotEmpty()) Log.i(TAG, "Released, limits lifted")
        store.edit().clear().apply()
    }

    private fun read(node: String): String? = runCatching { File(node).readText().trim() }.getOrNull()

    private fun put(node: String, value: String): Boolean =
        runCatching { File(node).writeText(value) }
            .onFailure { Log.w(TAG, "Cannot write $value to $node: ${it.message}") }
            .isSuccess

    private class Cluster(
        val node: String,
        val steps: List<Long>,
        val floor: Long,
        val ceiling: Long,
        val exponent: Double,
        val emergency: Long,
        /** The highest step: no limit. */
        val top: Long,
    ) {
        /** The highest step at or below [position] of the way from the floor to the ceiling. */
        fun cap(position: Double): Long {
            if (ceiling <= floor) return ceiling
            val target = floor + ((ceiling - floor) * position).toLong()
            return steps.lastOrNull { it <= target }?.coerceAtLeast(floor) ?: floor
        }
    }

    private class Gpu(
        val node: String,
        val levels: List<Long>,
        val floor: Long,
        val ceiling: Long,
        /** The highest level: no limit. */
        val top: Long,
    ) {
        fun cap(position: Double): Long {
            val target = floor + ((ceiling - floor) * position.coerceIn(0.0, 1.0)).toLong()
            return levels.lastOrNull { it <= target }?.coerceAtLeast(floor) ?: floor
        }
    }

    private fun findClusters(): List<Cluster> =
        config?.clusters.orEmpty().mapNotNull { c ->
            val dir = "$CPUFREQ/policy${c.policy}"
            val steps =
                (words("$dir/scaling_available_frequencies") + words("$dir/scaling_boost_frequencies"))
                    .mapNotNull { it.toLongOrNull() }
                    .distinct()
                    .sorted()
            if (steps.isEmpty() || read("$dir/scaling_max_freq") == null) return@mapNotNull null
            val top = steps.last()
            fun step(khz: Long) = steps.lastOrNull { it <= khz } ?: steps.first()
            Cluster(
                node = "$dir/scaling_max_freq",
                steps = steps,
                floor = step(c.floorKhz),
                ceiling = step(minOf(c.ceilingKhz, top)),
                exponent = c.exponent,
                emergency = step(c.emergencyKhz),
                top = top,
            )
        }

    private fun findGpu(): Gpu? {
        val cfg = config ?: return null
        val floorMhz = cfg.gpuFloorMhz ?: return null
        val ceilingMhz = cfg.gpuCeilingMhz ?: return null

        // 1. Qualcomm Adreno (kgsl MHz node)
        val kgslLevels =
            words("$GPU_DIR/gpu_available_frequencies")
                .mapNotNull { it.toLongOrNull()?.div(1_000_000) }
                .distinct()
                .sorted()
        if (kgslLevels.isNotEmpty() && read("$GPU_DIR/max_clock_mhz") != null) {
            return buildGpu("$GPU_DIR/max_clock_mhz", kgslLevels, floorMhz, ceilingMhz)
        }

        // 2. Generic Mali / MediaTek GPU devfreq (Hz or kHz max_freq node)
        val entries = File(DEVFREQ_DIR).listFiles()?.sortedBy { it.name }.orEmpty()
        for (dir in entries) {
            val lower = dir.name.lowercase()
            if (GPU_DEVFREQ_HINTS.none { lower.contains(it) } || lower.contains("bus") || lower.contains("llcc")) {
                continue
            }
            val levels =
                words("${dir.path}/available_frequencies")
                    .mapNotNull { it.toLongOrNull() }
                    .filter { it > 0L }
                    .distinct()
                    .sorted()
            if (levels.isEmpty() || read("${dir.path}/max_freq") == null) continue
            val scale = if (levels.last() >= 10_000_000L) 1_000_000L else 1_000L
            return buildGpu("${dir.path}/max_freq", levels, floorMhz * scale, ceilingMhz * scale)
        }
        return null
    }

    private fun buildGpu(node: String, levels: List<Long>, floorTarget: Long, ceilingTarget: Long): Gpu {
        fun level(v: Long) = levels.lastOrNull { it <= v } ?: levels.first()
        // The floor is the lowest level at or above the requested floor
        val floor = levels.firstOrNull { it >= floorTarget } ?: levels.last()
        return Gpu(node, levels, floor, maxOf(floor, level(ceilingTarget)), levels.last())
    }

    private fun words(path: String): List<String> =
        read(path)?.split(Regex("\\s+"))?.filter { it.isNotEmpty() } ?: emptyList()

    private companion object {
        const val TAG = "GameSkinLoop"
        const val STORE = "game_skin_loop"
        const val KEY_ORIGINAL = "orig:"
        const val KEY_MINE = "mine:"
        const val POLL_MS = 2_000L

        const val CPUFREQ = "/sys/devices/system/cpu/cpufreq"
        const val GPU_DIR = "/sys/class/kgsl/kgsl-3d0"
        const val DEVFREQ_DIR = "/sys/class/devfreq"
        val GPU_DEVFREQ_HINTS = listOf("mali", "gpufreq", "gpu", "rgx", "pvr")
    }
}
