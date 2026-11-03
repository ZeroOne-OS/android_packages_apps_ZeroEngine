/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.fakhrads.zeroengine.ui.screens.WetTouchScreen
import com.fakhrads.zeroengine.ui.theme.ZeroTheme

/**
 * Screen providing touch and wet touch (water rejection) configuration.
 * Injected into Settings > Display via com.android.settings.action.IA_SETTINGS.
 */
class TouchSettingsActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ZeroTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    WetTouchScreen(onBack = ::finish)
                }
            }
        }
    }
}
