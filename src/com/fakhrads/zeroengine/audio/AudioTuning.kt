/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.audio

import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.util.Log

/**
 * Bass and equalizer over the global output, so the game's own sound is shaped without a headset app.
 *
 * Effects on session 0 need MODIFY_AUDIO_ROUTING. A game that owns the output may reset the session,
 * so this reattaches rather than assuming it is still in place.
 */
class AudioTuning {

    private var equalizer: Equalizer? = null
    private var bass: BassBoost? = null

    /**
     * Applies one of the named presets. Relative band curves keep net peak boost modest so they
     * never digitally clip on session 0 alongside LunarisDolby (hardware DAP + SoundLab), and
     * Flat detaches cleanly instead of holding idle zero-gain effects on the global output.
     */
    fun attachPreset(preset: String): Boolean =
        when (preset) {
            PRESET_BASS -> attach(listOf(350, 250, 0, -200, -250, -250), 300)
            PRESET_VOCAL -> attach(listOf(-350, -200, 100, 300, 250, 50), 0)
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
        if (bassStrength > 0) {
            bass =
                runCatching { BassBoost(0, SESSION) }
                    .onSuccess { boost ->
                        runCatching {
                            if (boost.strengthSupported) boost.setStrength(bassStrength)
                            boost.enabled = true
                        }
                    }
                    .getOrNull()
        }
        return true
    }

    fun detach() {
        runCatching { equalizer?.enabled = false }
        runCatching { equalizer?.release() }
        runCatching { bass?.enabled = false }
        runCatching { bass?.release() }
        equalizer = null
        bass = null
    }

    companion object {
        private const val TAG = "ZeroEngineAudio"
        private const val SESSION = 0

        const val PRESET_BASS = "bass"
        const val PRESET_VOCAL = "vocal"
        const val PRESET_FLAT = "flat"
    }
}
