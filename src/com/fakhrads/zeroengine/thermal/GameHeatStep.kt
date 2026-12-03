/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.thermal

import android.os.Handler
import android.util.Log

/**
 * Tightens a Balanced or Battery game's thermal scenario while the back of the phone is warm.
 *
 * Recorded on onyx over an hour of Delta Force on Balanced (mgame, sconfig 19): mi_thermald
 * lowered the CPU limits once, when the back reached about 42 °C, and never again, and it left
 * the GPU at cooling level 3 throughout. The back kept climbing to 46.8 °C. Neither profile is
 * meant to run that hot, so from [L1_C] on the back (quiet_therm, see [Temperatures.skin]) the
 * game moves to a stricter scenario of Xiaomi's own:
 *  - level 1 ([L1_C]): Balanced takes Normal (sconfig 0, the GPU held at cooling level 4 in
 *    the same recording), Battery takes Video (sconfig 11, the strictest, and the thermal break
 *    daemon gives it no touch boost); the CPU profile goes down a step.
 *  - level 2 ([L2_C]): both take Video and Cool Battery.
 *
 * A level is entered after [UP_READS] readings at or above its threshold and left after
 * [DOWN_READS] readings [HYSTERESIS_C] below it, so a game does not flip between scenarios.
 * The engine thread polls, only while [track] says a Balanced or Battery game is being played.
 */
class GameHeatStep(private val handler: Handler, private val onChange: () -> Unit) {

    private var pkg: String? = null
    private var upReads = 0
    private var downReads = 0

    private val poll =
        object : Runnable {
            override fun run() {
                check()
                handler.postDelayed(this, POLL_MS)
            }
        }

    /**
     * Follows [game], the Balanced or Battery game being played, or null when there is none.
     * A new game starts at level 0; on the engine thread.
     */
    fun track(game: String?) {
        if (game == pkg) return
        handler.removeCallbacks(poll)
        val wasTight = level > 0
        pkg = game
        upReads = 0
        downReads = 0
        current = State(game, 0)
        if (game != null) handler.postDelayed(poll, POLL_MS)
        if (wasTight) Log.i(TAG, "Released, no Balanced or Battery game in front")
    }

    private val level: Int
        get() = current.level

    private fun check() {
        val game = pkg ?: return
        val celsius = Temperatures.skin() ?: return
        val up =
            when {
                celsius >= L2_C -> 2
                celsius >= L1_C -> 1
                else -> 0
            }
        val down =
            when {
                celsius > L2_C - HYSTERESIS_C -> 2
                celsius > L1_C - HYSTERESIS_C -> 1
                else -> 0
            }
        when {
            up > level -> {
                downReads = 0
                if (++upReads >= UP_READS) set(game, up, celsius)
            }
            down < level -> {
                upReads = 0
                if (++downReads >= DOWN_READS) set(game, down, celsius)
            }
            else -> {
                upReads = 0
                downReads = 0
            }
        }
    }

    private fun set(game: String, level: Int, celsius: Float) {
        upReads = 0
        downReads = 0
        current = State(game, level)
        Log.i(TAG, "Level $level for $game, back at $celsius C")
        onChange()
    }

    private data class State(val pkg: String?, val level: Int)

    companion object {
        private const val TAG = "GameHeatStep"
        const val L1_C = 39f
        const val L2_C = 41f
        const val HYSTERESIS_C = 1.5f
        private const val POLL_MS = 10_000L
        private const val UP_READS = 2
        private const val DOWN_READS = 3

        // Written on the engine thread, read by the overlay and the game screen
        @Volatile private var current = State(null, 0)

        /** The level that applies to [pkg]: 0 unless it is the game being tightened. */
        fun levelFor(pkg: String?): Int = current.takeIf { it.pkg == pkg && pkg != null }?.level ?: 0
    }
}
