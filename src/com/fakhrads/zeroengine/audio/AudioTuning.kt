/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.audio

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.util.Log

/**
 * Bass and equalizer over the global output, so the game's own sound is shaped without a headset app.
 *
 * Effects on session 0 need MODIFY_AUDIO_ROUTING. A game that owns the output may reset the session,
 * so this reattaches rather than assuming it is still in place.
 */
class AudioTuning(context: Context) {

    private val app = context.applicationContext
    private var equalizer: Equalizer? = null
    private var bass: BassBoost? = null
    private var attached = false

    /** The band count the device's equalizer has, or 0 when it cannot be used. */
    fun bandCount(): Int = runCatching { Equalizer(0, SESSION).numberOfBands.toInt() }.getOrDefault(0)

    /** The range of the band in millibels, as [min] to [max]. */
    fun bandRange(band: Short): Pair<Int, Int>? =
        runCatching {
                val probe = Equalizer(0, SESSION)
                try {
                    val range = probe.getBandLevelRange()
                    range[0].toInt() to range[1].toInt()
                } finally {
                    probe.release()
                }
            }
            .getOrNull()

    /**
     * Applies one of the named presets. The bands are equalized by index, not by frequency, because
     * the device decides how many bands it has: this shapes the low end and the presence range
     * without claiming to be a calibrated curve.
     */
    fun attachPreset(preset: String): Boolean =
        when (preset) {
            PRESET_BASS -> attach(listOf(900, 700, 400, 100, 0, 0), 800)
            PRESET_VOCAL -> attach(listOf(-300, -100, 300, 600, 500, 200), 0)
            PRESET_FLAT -> attach(List(6) { 0 }, 0)
            else -> {
                detach()
                false
            }
        }

    fun attach(bandLevels: List<Short>, bassStrength: Short): Boolean {
        detach()
        val eq =
            runCatching { Equalizer(0, SESSION) }.onFailure { Log.w(TAG, "No equalizer", it) }.getOrNull()
                ?: return false
        runCatching {
            val range = eq.bandLevelRange
            val count = eq.numberOfBands.toInt()
            for (band in 0 until count) {
                val wanted = bandLevels.getOrNull(band)?.toInt() ?: 0
                eq.setBandLevel(band.toShort(), wanted.coerceIn(range[0].toInt(), range[1].toInt()).toShort())
            }
            eq.enabled = true
        }
            .onFailure { Log.w(TAG, "Cannot apply the equalizer", it) }
        equalizer = eq
        bass =
            runCatching { BassBoost(0, SESSION) }
                .onSuccess { boost ->
                    runCatching {
                        if (boost.strengthSupported) boost.setStrength(bassStrength)
                        boost.enabled = true
                    }
                }
                .getOrNull()
        attached = true
        return true
    }

    fun isAttached(): Boolean = attached

    fun detach() {
        runCatching { equalizer?.enabled = false }
        runCatching { equalizer?.release() }
        runCatching { bass?.enabled = false }
        runCatching { bass?.release() }
        equalizer = null
        bass = null
        attached = false
    }

    fun audioManager(): AudioManager? = app.getSystemService(AudioManager::class.java)

    companion object {
        private const val TAG = "ZeroEngineAudio"
        private const val SESSION = 0

        const val PRESET_BASS = "bass"
        const val PRESET_VOCAL = "vocal"
        const val PRESET_FLAT = "flat"
    }
}
