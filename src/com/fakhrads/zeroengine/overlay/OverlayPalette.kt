/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.overlay

import android.content.Context
import android.content.res.Resources
import com.fakhrads.zeroengine.engine.EnginePrefs
import kotlin.math.roundToInt

/**
 * The colours of the overlay: the dark roles of the system's dynamic colour, or one of the
 * built-in gaming accent palettes (Cyber Cyan, Crimson Pulse, Emerald Matrix, Royal Violet,
 * Solar Gold).
 *
 * The panel can read as part of the ROM (Dynamic / Wallpaper) or wear a dedicated gaming theme
 * picked right inside the overlay or from the Panel tab.
 */
class OverlayPalette private constructor(
    val themeId: String,
    val primary: Int,
    val onPrimary: Int,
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
    fun shaded(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    /** Blends [from] toward [to] by [fraction] (0..1). */
    fun blendWith(from: Int, to: Int, fraction: Float): Int = blend(from, to, fraction)

    /**
     * Frame health, 1 is the refresh target. The cool end is the theme's own primary, so a healthy
     * session wears the chosen accent, and only a drop to warm or hot leaves the palette.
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
        private const val HOT = 0xFFFF7A7A.toInt()

        /** Tones the framework ships, ascending, and the shade suffix each one is stored under. */
        private val TONE = intArrayOf(0, 5, 10, 20, 30, 40, 50, 60, 70, 80, 90, 95, 100)
        private val TONE_SUFFIX = intArrayOf(1000, 900, 800, 700, 600, 500, 400, 300, 200, 100, 50, 10, 0)

        // Tones the M3 dark roles ask for that the framework does not ship, as tone pairs to blend
        private const val SURFACE_TONE = 6f
        private const val CONTAINER_TONE = 12f
        private const val CONTAINER_HIGH_TONE = 17f
        private const val CONTAINER_HIGHEST_TONE = 22f

        /**
         * The palette for this device and the user's selected [theme]. Falls back to the Cyber Cyan
         * scheme when the ROM has no dynamic palette at all, so the overlay is never colourless.
         */
        fun of(context: Context, theme: String = EnginePrefs(context).overlayTheme): OverlayPalette {
            return when (theme) {
                EnginePrefs.THEME_CYBER -> cyber()
                EnginePrefs.THEME_CRIMSON -> crimson()
                EnginePrefs.THEME_EMERALD -> emerald()
                EnginePrefs.THEME_VIOLET -> violet()
                EnginePrefs.THEME_GOLD -> gold()
                else -> dynamic(context) ?: cyber()
            }
        }

        /** Representative accent swatch for a theme picker dot. */
        fun swatchColor(context: Context, theme: String): Int =
            when (theme) {
                EnginePrefs.THEME_CYBER -> 0xFF38E4FF.toInt()
                EnginePrefs.THEME_CRIMSON -> 0xFFFF5C77.toInt()
                EnginePrefs.THEME_EMERALD -> 0xFF36F2A3.toInt()
                EnginePrefs.THEME_VIOLET -> 0xFFB983FF.toInt()
                EnginePrefs.THEME_GOLD -> 0xFFFFC847.toInt()
                else -> (dynamic(context) ?: cyber()).primary
            }

        private fun dynamic(context: Context): OverlayPalette? {
            val resources = context.resources
            val accent1 = tones(resources, "system_accent1")
            val accent2 = tones(resources, "system_accent2")
            val neutral1 = tones(resources, "system_neutral1")
            val neutral2 = tones(resources, "system_neutral2")
            val accent3 = tones(resources, "system_accent3")
            if (accent1 == null || accent2 == null || neutral1 == null || neutral2 == null) return null
            return OverlayPalette(
                themeId = EnginePrefs.THEME_DYNAMIC,
                primary = accent1.tone(80f),
                onPrimary = accent1.tone(20f),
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

        /** Cyber Cyan: electric cyan over deep obsidian slate. */
        private fun cyber() =
            OverlayPalette(
                themeId = EnginePrefs.THEME_CYBER,
                primary = 0xFF4BE4FF.toInt(),
                onPrimary = 0xFF003640.toInt(),
                onPrimaryContainer = 0xFFC4F6FF.toInt(),
                primaryContainer = 0xFF004F5E.toInt(),
                secondaryContainer = 0xFF1A3E4A.toInt(),
                onSecondaryContainer = 0xFFBBEBF9.toInt(),
                tertiaryContainer = 0xFF283558.toInt(),
                onTertiaryContainer = 0xFFD9E2FF.toInt(),
                surface = 0xFF0B1014.toInt(),
                surfaceContainerLow = 0xFF12191F.toInt(),
                surfaceContainer = 0xFF161F26.toInt(),
                surfaceContainerHigh = 0xFF1F2A33.toInt(),
                surfaceContainerHighest = 0xFF283540.toInt(),
                onSurface = 0xFFE3F2F8.toInt(),
                onSurfaceVariant = 0xFF9EB5C0.toInt(),
                outlineVariant = 0xFF334752.toInt(),
            )

        /** Crimson Pulse: ROG-inspired red-rose over warm carbon dark. */
        private fun crimson() =
            OverlayPalette(
                themeId = EnginePrefs.THEME_CRIMSON,
                primary = 0xFFFF6B81.toInt(),
                onPrimary = 0xFF5C0016.toInt(),
                onPrimaryContainer = 0xFFFFD9DD.toInt(),
                primaryContainer = 0xFF7D1128.toInt(),
                secondaryContainer = 0xFF4F222B.toInt(),
                onSecondaryContainer = 0xFFFFD9DE.toInt(),
                tertiaryContainer = 0xFF573018.toInt(),
                onTertiaryContainer = 0xFFFFDBC8.toInt(),
                surface = 0xFF140C0E.toInt(),
                surfaceContainerLow = 0xFF1D1316.toInt(),
                surfaceContainer = 0xFF23171A.toInt(),
                surfaceContainerHigh = 0xFF2E1F23.toInt(),
                surfaceContainerHighest = 0xFF3A282D.toInt(),
                onSurface = 0xFFF7E4E7.toInt(),
                onSurfaceVariant = 0xFFCBB0B5.toInt(),
                outlineVariant = 0xFF563C41.toInt(),
            )

        /** Emerald Matrix: neon mint-emerald over deep forest carbon. */
        private fun emerald() =
            OverlayPalette(
                themeId = EnginePrefs.THEME_EMERALD,
                primary = 0xFF47F0A6.toInt(),
                onPrimary = 0xFF00381F.toInt(),
                onPrimaryContainer = 0xFFC4FFE0.toInt(),
                primaryContainer = 0xFF005230.toInt(),
                secondaryContainer = 0xFF1A4231.toInt(),
                onSecondaryContainer = 0xFFBDF5D8.toInt(),
                tertiaryContainer = 0xFF15424A.toInt(),
                onTertiaryContainer = 0xFFB8EFFA.toInt(),
                surface = 0xFF0A120E.toInt(),
                surfaceContainerLow = 0xFF111C17.toInt(),
                surfaceContainer = 0xFF15221C.toInt(),
                surfaceContainerHigh = 0xFF1D2E26.toInt(),
                surfaceContainerHighest = 0xFF263B31.toInt(),
                onSurface = 0xFFE1F5EB.toInt(),
                onSurfaceVariant = 0xFF9FBDB0.toInt(),
                outlineVariant = 0xFF334E42.toInt(),
            )

        /** Royal Violet: electric amethyst over midnight indigo. */
        private fun violet() =
            OverlayPalette(
                themeId = EnginePrefs.THEME_VIOLET,
                primary = 0xFFC49BFF.toInt(),
                onPrimary = 0xFF330072.toInt(),
                onPrimaryContainer = 0xFFECDCFF.toInt(),
                primaryContainer = 0xFF4F248E.toInt(),
                secondaryContainer = 0xFF382952.toInt(),
                onSecondaryContainer = 0xFFE6DEFF.toInt(),
                tertiaryContainer = 0xFF562349.toInt(),
                onTertiaryContainer = 0xFFFFD7F1.toInt(),
                surface = 0xFF0F0C16.toInt(),
                surfaceContainerLow = 0xFF171321.toInt(),
                surfaceContainer = 0xFF1C1828.toInt(),
                surfaceContainerHigh = 0xFF262136.toInt(),
                surfaceContainerHighest = 0xFF322B45.toInt(),
                onSurface = 0xFFECE4F8.toInt(),
                onSurfaceVariant = 0xFFB8ADC9.toInt(),
                outlineVariant = 0xFF493F5C.toInt(),
            )

        /** Solar Gold: tactical amber-gold over warm gunmetal. */
        private fun gold() =
            OverlayPalette(
                themeId = EnginePrefs.THEME_GOLD,
                primary = 0xFFFFC94A.toInt(),
                onPrimary = 0xFF422C00.toInt(),
                onPrimaryContainer = 0xFFFFE4AE.toInt(),
                primaryContainer = 0xFF604100.toInt(),
                secondaryContainer = 0xFF48381A.toInt(),
                onSecondaryContainer = 0xFFFFE1B0.toInt(),
                tertiaryContainer = 0xFF384222.toInt(),
                onTertiaryContainer = 0xFFD9E9B6.toInt(),
                surface = 0xFF13100A.toInt(),
                surfaceContainerLow = 0xFF1C1810.toInt(),
                surfaceContainer = 0xFF221D14.toInt(),
                surfaceContainerHigh = 0xFF2D271C.toInt(),
                surfaceContainerHighest = 0xFF393124.toInt(),
                onSurface = 0xFFF5ECE0.toInt(),
                onSurfaceVariant = 0xFFC7B9A5.toInt(),
                outlineVariant = 0xFF534735.toInt(),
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
