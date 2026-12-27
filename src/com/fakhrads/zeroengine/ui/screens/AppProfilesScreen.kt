/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.screens

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.engine.EngineService
import com.fakhrads.zeroengine.games.GameRegistry
import com.fakhrads.zeroengine.thermal.ThermalScenario
import com.fakhrads.zeroengine.ui.AppEntry
import com.fakhrads.zeroengine.ui.AppIcon
import com.fakhrads.zeroengine.ui.THERMAL_MODES
import com.fakhrads.zeroengine.ui.components.Choice
import com.fakhrads.zeroengine.ui.components.ChoiceList
import com.fakhrads.zeroengine.ui.components.ConfirmDialog
import com.fakhrads.zeroengine.ui.components.NavRow
import com.fakhrads.zeroengine.ui.components.SereneOrbButton
import com.fakhrads.zeroengine.ui.components.SubScaffold
import com.fakhrads.zeroengine.ui.isThermalBypass
import com.fakhrads.zeroengine.ui.launchableApps
import com.fakhrads.zeroengine.ui.profileName
import com.fakhrads.zeroengine.ui.systemModeLabel
import com.fakhrads.zeroengine.ui.thermalChoice
import com.fakhrads.zeroengine.ui.thermalLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A thermal profile per app, over the global one. */
@Composable
fun AppProfilesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { EnginePrefs(context) }
    val registry = remember { GameRegistry(context) }
    var query by remember { mutableStateOf("") }
    // The profile of each app as shown, kept here so a change shows at once
    val profiles = remember { mutableStateMapOf<String, String>() }
    var picking by remember { mutableStateOf<AppEntry?>(null) }
    var confirmBypassFor by remember { mutableStateOf<AppEntry?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    val apps by produceState<List<AppEntry>?>(null) {
        val (list, saved) = withContext(Dispatchers.IO) {
            val list = launchableApps(context)
            list to list.associate { it.packageName to prefs.appThermalProfile(it.packageName) }
        }
        profiles.putAll(saved)
        value = list
    }
    val managedGames = remember(apps) { registry.games() }
    val globalLabel = if (prefs.globalExpertMode) {
        stringResource(thermalLabel(prefs.thermalMode))
    } else {
        stringResource(systemModeLabel(prefs.systemMode))
    }
    val followGlobal = stringResource(R.string.app_profile_follow_global, globalLabel)
    val gamesCategory = stringResource(R.string.games_category_title)
    val q = query.trim().lowercase()
    val shown = remember(apps, q) {
        val list = apps ?: emptyList()
        if (q.isEmpty()) list else list.filter {
            it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
        }
    }

    fun apply(app: AppEntry, mode: String) {
        prefs.setAppThermalProfile(app.packageName, mode)
        profiles[app.packageName] = mode
        EngineService.start(context)
    }

    SubScaffold(
        title = stringResource(R.string.app_profiles_title),
        onBack = onBack,
        actions = {
            SereneOrbButton(
                icon = Icons.Default.ClearAll,
                contentDescription = stringResource(R.string.app_profiles_reset_all),
                onClick = { confirmReset = true }
            )
        }
    ) {
        item(key = "find") { SearchField(query) { query = it } }
        if (apps == null) {
            item { Loading() }
        } else {
            items(shown, key = { it.packageName }) { app ->
                val mode = profiles[app.packageName] ?: ThermalScenario.MODE_AUTO
                val gameProfile = managedGames[app.packageName]
                val summary = when {
                    mode != ThermalScenario.MODE_AUTO -> stringResource(thermalLabel(mode))
                    gameProfile != null -> "$gamesCategory · ${stringResource(profileName(gameProfile))}"
                    else -> followGlobal
                }
                NavRow(
                    title = app.label,
                    summary = summary,
                    leading = { AppIcon(app.packageName) },
                    onClick = { picking = app }
                )
            }
        }
    }

    picking?.let { app ->
        val currentMode = thermalChoice(profiles[app.packageName] ?: ThermalScenario.MODE_AUTO)
        val allowedModes = if (prefs.globalExpertMode || isThermalBypass(currentMode)) {
            THERMAL_MODES
        } else {
            THERMAL_MODES.filterNot(::isThermalBypass)
        }
        AlertDialog(
            onDismissRequest = { picking = null },
            icon = { Icon(Icons.Default.Thermostat, contentDescription = null) },
            title = { Text(app.label, fontWeight = FontWeight.Bold) },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                    item {
                        ChoiceList(
                            choices = allowedModes.map {
                                Choice(
                                    value = it,
                                    title = if (it == ThermalScenario.MODE_AUTO) followGlobal
                                    else stringResource(thermalLabel(it))
                                )
                            },
                            selected = currentMode,
                            onSelect = {
                                if (isThermalBypass(it)) {
                                    confirmBypassFor = app
                                } else {
                                    apply(app, it)
                                }
                                picking = null
                            }
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { picking = null }) { Text(stringResource(android.R.string.cancel)) }
            },
            shape = MaterialTheme.shapes.extraLarge
        )
    }

    confirmBypassFor?.let { app ->
        ConfirmDialog(
            title = stringResource(R.string.thermal_nolimits_title),
            message = stringResource(R.string.thermal_nolimits_message),
            icon = Icons.Default.Warning,
            confirmLabel = stringResource(R.string.thermal_nolimits_confirm),
            onConfirm = {
                apply(app, ThermalScenario.MODE_BYPASS)
                confirmBypassFor = null
            },
            onDismiss = { confirmBypassFor = null }
        )
    }

    if (confirmReset) {
        ConfirmDialog(
            title = stringResource(R.string.app_profiles_reset_all),
            message = stringResource(R.string.app_profiles_reset_confirm),
            icon = Icons.Default.ClearAll,
            confirmLabel = stringResource(android.R.string.ok),
            onConfirm = {
                profiles.keys.toList().forEach { pkg ->
                    if (profiles[pkg] != ThermalScenario.MODE_AUTO) {
                        prefs.setAppThermalProfile(pkg, ThermalScenario.MODE_AUTO)
                        profiles[pkg] = ThermalScenario.MODE_AUTO
                    }
                }
                EngineService.start(context)
                confirmReset = false
            },
            onDismiss = { confirmReset = false }
        )
    }
}
