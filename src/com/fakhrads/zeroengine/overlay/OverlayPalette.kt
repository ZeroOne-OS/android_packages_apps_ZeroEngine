/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.overlay

import android.content.Context
import android.content.res.Resources
import kotlin.math.roundToInt

/**
 * The colours of the overlay: the dark roles of the system's dynamic colour.
 *
 * The panel should read as part of the ROM, so it takes its palette from the same place Compose's
 * dynamicDarkColorScheme does, the wallpaper derived tonal palettes the framework ships. They are
 * resolved by name, since the platform keeps those ids out of the public SDK, so this compiles
 * against any android.jar and still picks up the user's wallpaper on a ROM that has them.
 *
 * The framework names each shade by a suffix that is not the tone: system_accent1_100 is the 80%
 * perceptual luminance shade and system_accent1_1000 is black. [TONE_SUFFIX] holds that table. The
 * tones the surface container roles need are not all in it, so the ones between are blended from
 * the pair around them, which keeps the result on the same hue ramp.
 */
class OverlayPalette private constructor(
    val primary: Int,
    val onPrimaryContainer: Int,
    val primaryContainer: Int,
    val secondaryContainer: Int,
    val onSecondaryContainer: Int,
    val tertiaryContainer: Int,
    val onTertiaryContainer: Int,
    val surface: Int,
    val surfaceContainerLow: Int,
    val surfaceContainer: Int,
    val surfaceContainerHigh: Int,
    val surfaceContainerHighest: Int,
    val onSurface: Int,
    val onSurfaceVariant: Int,
    val outlineVariant: Int,
) {
    /** The same colour at another alpha; Kotlin has no hex literal above Int.MAX_VALUE. */
    fun shaded(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha shl 24)

    /**
     * Frame health, 1 is the refresh target. The cool end is the theme's own primary, so a healthy
     * session wears the system accent, and only a drop to warm or hot leaves the palette.
     */
    fun frameColor(health: Float): Int = ramp((1f - health.coerceIn(0f, 1f)) * FRAME_RAMP)

    fun loadColor(load: Float?): Int = if (load == null) onSurface else ramp(load / 100f * LOAD_RAMP)

    fun temperatureColor(celsius: Float?, cool: Float, hot: Float): Int =
        if (celsius == null || hot <= cool) onSurface else ramp((celsius - cool) / (hot - cool))

    /** Primary to warm to hot, the one accent ramp the overlay uses for telemetry. */
    fun ramp(fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        return if (f < 0.5f) blend(primary, WARM, f * 2f) else blend(WARM, HOT, (f - 0.5f) * 2f)
    }

    companion object {
        private const val FRAME_RAMP = 2.2f
        private const val LOAD_RAMP = 1.3f

        private const val WARM = 0xFFFFB26B.toInt()
        private const val HOT = 0xFFFF8A7A.toInt()

        /** Tones the framework ships, ascending, and the shade suffix each one is stored under. */
        private val TONE = intArrayOf(0, 5, 10, 20, 30, 40, 50, 60, 70, 80, 90, 95, 100)
        private val TONE_SUFFIX = intArrayOf(1000, 900, 800, 700, 600, 500, 400, 300, 200, 100, 50, 10, 0)

        // Tones the M3 dark roles ask for that the framework does not ship, as tone pairs to blend
        private const val SURFACE_TONE = 6f
        private const val CONTAINER_TONE = 12f
        private const val CONTAINER_HIGH_TONE = 17f
        private const val CONTAINER_HIGHEST_TONE = 22f

        /**
         * The palette for this device. Falls back to the teal scheme when the ROM has no dynamic
         * palette at all, so the overlay is never colourless.
         */
        fun of(context: Context): OverlayPalette {
            val resources = context.resources
            val accent1 = tones(resources, "system_accent1")
            val accent2 = tones(resources, "system_accent2")
            val neutral1 = tones(resources, "system_neutral1")
            val neutral2 = tones(resources, "system_neutral2")
            // The third accent only colours the Battery profile in the quick rail; a ROM without
            // it gets the second one there
            val accent3 = tones(resources, "system_accent3")
            if (accent1 == null || accent2 == null || neutral1 == null || neutral2 == null) return fallback()
            return OverlayPalette(
                primary = accent1.tone(80f),
                onPrimaryContainer = accent1.tone(90f),
                primaryContainer = accent1.tone(30f),
                secondaryContainer = accent2.tone(30f),
                onSecondaryContainer = accent2.tone(90f),
                tertiaryContainer = (accent3 ?: accent2).tone(30f),
                onTertiaryContainer = (accent3 ?: accent2).tone(90f),
                surface = neutral1.tone(SURFACE_TONE),
                surfaceContainerLow = neutral1.tone(10f),
                surfaceContainer = neutral1.tone(CONTAINER_TONE),
                surfaceContainerHigh = neutral1.tone(CONTAINER_HIGH_TONE),
                surfaceContainerHighest = neutral1.tone(CONTAINER_HIGHEST_TONE),
                onSurface = neutral1.tone(90f),
                onSurfaceVariant = neutral2.tone(80f),
                outlineVariant = neutral2.tone(30f),
            )
        }

        private fun tones(resources: Resources, palette: String): TonalPalette? {
            val colors = IntArray(TONE.size)
            for (index in TONE.indices) {
                val name = palette + "_" + TONE_SUFFIX[index]
                val id =
                    runCatching { resources.getIdentifier(name, "color", "android") }.getOrNull() ?: 0
                if (id == 0) return null
                colors[index] =
                    runCatching { resources.getColor(id, null) }.getOrNull() ?: return null
            }
            return TonalPalette(colors)
        }

        /** The teal scheme, for a ROM without dynamic colour. */
        private fun fallback() =
            OverlayPalette(
                primary = 0xFF89D0ED.toInt(),
                onPrimaryContainer = 0xFFBAEAFF.toInt(),
                primaryContainer = 0xFF004D62.toInt(),
                secondaryContainer = 0xFF354A53.toInt(),
                onSecondaryContainer = 0xFFCFE6F2.toInt(),
                tertiaryContainer = 0xFF484264.toInt(),
                onTertiaryContainer = 0xFFE5DEFF.toInt(),
                surface = 0xFF0F1417.toInt(),
                surfaceContainerLow = 0xFF171C1F.toInt(),
                surfaceContainer = 0xFF1B2023.toInt(),
                surfaceContainerHigh = 0xFF252B2D.toInt(),
                surfaceContainerHighest = 0xFF303638.toInt(),
                onSurface = 0xFFDEE3E6.toInt(),
                onSurfaceVariant = 0xFFC0C8CC.toInt(),
                outlineVariant = 0xFF40484C.toInt(),
            )

        private class TonalPalette(private val colors: IntArray) {

            /** The shade at [tone], blended when the framework has no resource for that tone. */
            fun tone(tone: Float): Int {
                val value = tone.coerceIn(0f, 100f)
                for (index in 1 until TONE.size) {
                    val high = TONE[index]
                    if (value <= high) {
                        val low = TONE[index - 1]
                        if (value <= low) return colors[index - 1]
                        val fraction = (value - low) / (high - low)
                        return blend(colors[index - 1], colors[index], fraction)
                    }
                }
                return colors[colors.size - 1]
            }
        }

        private fun blend(from: Int, to: Int, fraction: Float): Int {
            val f = fraction.coerceIn(0f, 1f)
            fun channel(shift: Int): Int {
                val a = (from shr shift) and 0xFF
                val b = (to shr shift) and 0xFF
                return (a + (b - a) * f).roundToInt().coerceIn(0, 255)
            }
            return (channel(24) shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
        }
    }
}
