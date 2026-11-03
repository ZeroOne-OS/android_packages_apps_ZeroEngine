/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.ui.TabNav
import com.fakhrads.zeroengine.ui.charging.ChargingErrorDialog
import com.fakhrads.zeroengine.ui.charging.ProviderChargingControl
import com.fakhrads.zeroengine.ui.charging.chargingItems
import com.fakhrads.zeroengine.ui.charging.rememberChargingUi
import com.fakhrads.zeroengine.ui.components.TabScaffold

/** BypassCharging's settings, shown here; the app itself does the work. */
@Composable
fun ChargingScreen(tabs: TabNav) {
    val context = LocalContext.current
    val control = remember { ProviderChargingControl(context) }
    val ui = rememberChargingUi(control)
    val notInstalled = stringResource(R.string.bypass_charging_not_installed) to
        stringResource(R.string.charging_not_installed_summary)
    TabScaffold(
        title = stringResource(R.string.nav_charging),
        navItems = tabs.items,
        currentRoute = tabs.current,
        onNavigate = tabs.navigate
    ) {
        chargingItems(ui, notInstalled)
    }
    ChargingErrorDialog(ui)
}
