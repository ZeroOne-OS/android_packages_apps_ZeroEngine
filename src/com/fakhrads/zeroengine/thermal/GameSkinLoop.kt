/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.thermal

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import android.util.Log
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
 *  - from [EMERGENCY_MC] every cluster goes to its emergency floor at once.
 * Target, floors, ceilings and exponents are the SKIN_BALANCED_GAMING values of
 * github.com/Yasvara/android_hardware_xiaomi_thermal (src/ss.rs, by IRedDragonICY). The GPU floor
 * is the 644 MHz the power HAL holds while SurfaceFlinger blurs, which KernelTweaks also keeps as
 * the lowest safe GPU maximum, instead of Yasvara's 515 MHz.
 *
 * The caps are added limits: scaling_max_freq and kgsl max_clock_mhz are requests of their own,
 * and the kernel takes the tightest of them, mi_thermald's included. What a node held before is
 * kept, also on disk so that a ZeroEngine that dies in a game has it put back by [repair], and is
 * written back when the game ends; a value someone else writes meanwhile becomes the one to put
 * back. Engine thread only.
 */
class GameSkinLoop(context: Context, private val handler: Handler) {

    private val store =
        context.createDeviceProtectedStorageContext()
            .getSharedPreferences(STORE, Context.MODE_PRIVATE)

    private val clusters: List<Cluster> by lazy(::findClusters)
    private val gpu: Gpu? by lazy(::findGpu)

    private var pkg: String? = null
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
        if (game == pkg) return
        handler.removeCallbacks(poll)
        pkg = game
        if (game == null) {
            restore()
            return
        }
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
        if (pkg == null) return
        val skin = VirtualSkin.readMilliC() ?: return
        val now = SystemClock.elapsedRealtime()
        val dt = if (lastTick == 0L) POLL_MS / 1000.0 else ((now - lastTick) / 1000.0).coerceIn(0.1, 10.0)
        lastTick = now
        val out = controller.update(skin, TARGET_MC, dt)
        val emergency = skin >= EMERGENCY_MC

        clusters.forEach { cluster ->
            val position = if (out >= 1.0) 1.0 else if (out <= 0.0) 0.0 else out.pow(cluster.exponent)
            val cap = if (emergency) cluster.emergency else cluster.cap(position)
            write(cluster.node, cap.toString())
        }
        gpu?.let { write(it.node, it.capMhz(if (emergency) 0.0 else out).toString()) }

        if (kotlin.math.abs(out - loggedOutput) >= 0.1 || (out == 1.0) != (loggedOutput == 1.0)) {
            loggedOutput = out
            Log.i(TAG, "Skin %.1f °C (target %.1f) -> output %.2f%s".format(
                skin / 1000.0, TARGET_MC / 1000.0, out, if (emergency) ", emergency floors" else ""))
        }
    }

    /** Writes [value] to [node], keeping what the node held before the first write. */
    private fun write(node: String, value: String) {
        val current = read(node) ?: return
        val mine = store.getString(KEY_MINE + node, null)
        if (mine == null || current != mine) {
            // First write, or someone else wrote since ours: that is the value to put back
            store.edit().putString(KEY_ORIGINAL + node, current).apply()
        }
        if (current != value && !put(node, value)) return
        store.edit().putString(KEY_MINE + node, value).apply()
    }

    private fun restore() {
        val originals =
            store.all.filterKeys { it.startsWith(KEY_ORIGINAL) }
                .mapKeys { it.key.removePrefix(KEY_ORIGINAL) }
        for ((node, value) in originals) {
            val mine = store.getString(KEY_MINE + node, null)
            // Only a node that still holds our value is put back; another writer's value stays
            if (value is String && (mine == null || read(node) == mine)) put(node, value)
        }
        if (originals.isNotEmpty()) Log.i(TAG, "Released, limits put back")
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
    ) {
        /** The highest step at or below [position] of the way from the floor to the ceiling. */
        fun cap(position: Double): Long {
            if (ceiling <= floor) return ceiling
            val target = floor + ((ceiling - floor) * position).toLong()
            return steps.lastOrNull { it <= target }?.coerceAtLeast(floor) ?: floor
        }
    }

    private class Gpu(val node: String, val levelsMhz: List<Long>, val floor: Long, val ceiling: Long) {
        fun capMhz(position: Double): Long {
            val target = floor + ((ceiling - floor) * position.coerceIn(0.0, 1.0)).toLong()
            return levelsMhz.lastOrNull { it <= target }?.coerceAtLeast(floor) ?: floor
        }
    }

    private fun findClusters(): List<Cluster> =
        POLICIES.mapIndexedNotNull { i, policy ->
            val dir = "$CPUFREQ/policy$policy"
            val steps =
                (words("$dir/scaling_available_frequencies") + words("$dir/scaling_boost_frequencies"))
                    .mapNotNull { it.toLongOrNull() }
                    .distinct()
                    .sorted()
            if (steps.isEmpty() || read("$dir/scaling_max_freq") == null) return@mapIndexedNotNull null
            val top = steps.last()
            fun step(khz: Long) = steps.lastOrNull { it <= khz } ?: steps.first()
            Cluster(
                node = "$dir/scaling_max_freq",
                steps = steps,
                floor = step(FLOORS_KHZ[i]),
                ceiling = step(minOf(CEILINGS_KHZ[i], top)),
                exponent = EXPONENTS[i],
                emergency = step(EMERGENCY_KHZ[i]),
            )
        }

    private fun findGpu(): Gpu? {
        val levels =
            words("$GPU_DIR/gpu_available_frequencies")
                .mapNotNull { it.toLongOrNull()?.div(1_000_000) }
                .distinct()
                .sorted()
        if (levels.isEmpty() || read("$GPU_DIR/max_clock_mhz") == null) return null
        fun level(mhz: Long) = levels.lastOrNull { it <= mhz } ?: levels.first()
        // The floor is the lowest level at or above the blur floor
        val floor = levels.firstOrNull { it >= GPU_FLOOR_MHZ } ?: levels.last()
        return Gpu("$GPU_DIR/max_clock_mhz", levels, floor, maxOf(floor, level(GPU_CEILING_MHZ)))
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

        // VIRTUAL-SENSOR0, see VirtualSkin
        const val TARGET_MC = 39_000L
        const val EMERGENCY_MC = 50_000L

        // Little, mid (cpu2-4), mid (cpu5-6), prime
        val POLICIES = listOf(0, 2, 5, 7)
        val FLOORS_KHZ = listOf(1_075_200L, 1_190_400L, 1_190_400L, 1_094_400L)
        val CEILINGS_KHZ = listOf(1_900_800L, 2_323_200L, 2_323_200L, 2_169_600L)
        val EXPONENTS = listOf(0.45, 0.80, 0.95, 1.50)
        val EMERGENCY_KHZ = listOf(1_075_200L, 940_800L, 940_800L, 787_200L)

        const val GPU_FLOOR_MHZ = 644L
        const val GPU_CEILING_MHZ = 965L
    }
}
