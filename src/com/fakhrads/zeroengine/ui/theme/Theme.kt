/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import org.zeroone.support.expressive.FieldTone
import org.zeroone.support.expressive.ZeroOneExpressiveTheme
import org.zeroone.support.expressive.rememberFieldColors
import org.zeroone.support.expressive.rememberGrounds

/** The grounds of the app's own drawings, taken from the look all ZeroOne apps share. */
@Immutable
data class SerenePalette(
    val isDark: Boolean,
    val canvas: Color,
    val card: Color,
    val well: Color,
    val wellElevated: Color,
    val tonalActive: Color,
)

object SereneTheme {
    val palette: SerenePalette
        @Composable get() {
            val scheme = MaterialTheme.colorScheme
            val dark = isSystemInDarkTheme()
            val grounds = rememberGrounds()
            val active = rememberFieldColors(FieldTone.PRIMARY).container
            return remember(scheme, dark, grounds, active) {
                SerenePalette(
                    isDark = dark,
                    canvas = grounds.page,
                    card = grounds.row,
                    well = grounds.well,
                    wellElevated = scheme.surfaceContainerHighest,
                    tonalActive = if (dark) lerp(active, grounds.row, 0.35f) else active,
                )
            }
        }
}

@Composable
fun ZeroTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = Color.Transparent.toArgb()
            window.navigationBarColor = Color.Transparent.toArgb()
            // The icons of the status bar follow the page below them (ZeroOnePage)
            WindowCompat.getInsetsController(window, view).isAppearanceLightNavigationBars = !darkTheme
        }
    }
    ZeroOneExpressiveTheme(darkTheme = darkTheme, content = content)
}
