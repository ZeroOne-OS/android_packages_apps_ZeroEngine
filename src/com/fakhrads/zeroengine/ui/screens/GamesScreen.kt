/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.floating.FloatingWindows
import com.fakhrads.zeroengine.games.GameRegistry
import com.fakhrads.zeroengine.games.Profile
import com.fakhrads.zeroengine.ui.AppEntry
import com.fakhrads.zeroengine.ui.AppIcon
import com.fakhrads.zeroengine.ui.Routes
import com.fakhrads.zeroengine.ui.TabNav
import com.fakhrads.zeroengine.ui.appInfo
import com.fakhrads.zeroengine.ui.appLabel
import com.fakhrads.zeroengine.ui.components.FooterText
import com.fakhrads.zeroengine.ui.components.HeroCard
import com.fakhrads.zeroengine.ui.components.NavRow
import com.fakhrads.zeroengine.ui.components.SereneOrbButton
import com.fakhrads.zeroengine.ui.components.SettingSwitch
import com.fakhrads.zeroengine.ui.components.SettingsCard
import com.fakhrads.zeroengine.ui.components.SubScaffold
import com.fakhrads.zeroengine.ui.components.TabScaffold
import com.fakhrads.zeroengine.ui.launchableApps
import com.fakhrads.zeroengine.ui.profileName
import com.fakhrads.zeroengine.ui.rememberGamesVersion
import com.fakhrads.zeroengine.ui.rememberPrefsVersion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.zeroone.support.expressive.ZeroOneRow

private data class GameRow(val pkg: String, val label: String, val profile: Profile)

@Composable
fun GamesScreen(tabs: TabNav, open: (String) -> Unit) {
    val context = LocalContext.current
    val registry = remember { GameRegistry(context) }
    val version = rememberGamesVersion(registry)
    var autoDetect by remember { mutableStateOf(registry.autoDetect) }
    val games by produceState<List<GameRow>?>(null, version) {
        value = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            registry.games()
                .filter { (pkg, _) -> appInfo(pm, pkg) != null }
                .map { (pkg, profile) -> GameRow(pkg, appLabel(pm, pkg), profile) }
                .sortedBy { it.label.lowercase() }
        }
    }

    val prefs = remember { EnginePrefs(context) }
    rememberPrefsVersion()
    val list = games
    val hasGames = !list.isNullOrEmpty()

    TabScaffold(
        navItems = tabs.items,
        currentRoute = tabs.current,
        onNavigate = tabs.navigate,
        hero = {
            HeroCard(
                title = context.resources.getQuantityString(
                    R.plurals.home_games_count, list?.size ?: 0, list?.size ?: 0
                ),
                subtitle = stringResource(R.string.games_hero_subtitle),
            )
        },
        actions = {
            SereneOrbButton(
                icon = Icons.Default.Add,
                contentDescription = stringResource(R.string.add_game_title),
                onClick = { open(Routes.ADD_GAME) }
            )
        }
    ) {

        if (!hasGames) {
            item {
                GamesManageCard(
                    autoDetect = autoDetect,
                    onAutoDetectChange = {
                        registry.autoDetect = it
                        autoDetect = it
                    },
                    onAddGame = { open(Routes.ADD_GAME) }
                )
            }
        }

        when {
            list == null -> item { Loading() }
            list.isEmpty() -> item { FooterText(stringResource(R.string.no_games_summary)) }
            else -> item(key = "games") {
                SettingsCard(title = stringResource(R.string.games_list_title)) {
                    list.forEach { game ->
                        key(game.pkg) {
                            NavRow(
                                title = game.label,
                                summary = gameLine(prefs, game.pkg),
                                value = stringResource(profileName(game.profile)),
                                leading = { AppIcon(game.pkg) },
                                onClick = { open(Routes.game(game.pkg)) }
                            )
                        }
                    }
                }
            }
        }

        if (hasGames) {
            item {
                GamesManageCard(
                    autoDetect = autoDetect,
                    onAutoDetectChange = {
                        registry.autoDetect = it
                        autoDetect = it
                    },
                    onAddGame = { open(Routes.ADD_GAME) }
                )
            }
        }
    }
}

/** What is set for a game, in a few words: its refresh rate and whether touch is tuned. */
@Composable
private fun gameLine(prefs: EnginePrefs, pkg: String): String {
    val hz = prefs.refreshRate(pkg).toInt()
    val rate = if (hz == 0) stringResource(R.string.game_refresh_auto_short) else "$hz Hz"
    val touch = stringResource(if (prefs.touchGameMode(pkg)) R.string.game_touch_chip_on else R.string.game_touch_chip_off)
    return stringResource(R.string.game_refresh_title) + ": " + rate + " · " + touch
}

@Composable
private fun GamesManageCard(
    autoDetect: Boolean,
    onAutoDetectChange: (Boolean) -> Unit,
    onAddGame: () -> Unit,
) {
    SettingsCard(title = stringResource(R.string.games_manage), icon = Icons.Default.AutoAwesome) {
        SettingSwitch(
            title = stringResource(R.string.auto_detect_title),
            subtitle = stringResource(R.string.auto_detect_summary),
            checked = autoDetect,
            onCheckedChange = onAutoDetectChange,
        )
        NavRow(
            title = stringResource(R.string.add_game_title),
            summary = stringResource(R.string.add_game_summary),
            icon = Icons.Default.Add,
            onClick = onAddGame,
        )
    }
}

/** Picks an app to add as a game. */
@Composable
fun AddGameScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val registry = remember { GameRegistry(context) }
    var query by remember { mutableStateOf("") }
    val apps by produceState<List<AppEntry>?>(null) {
        value = withContext(Dispatchers.IO) {
            val games = registry.games().keys
            launchableApps(context).filter { it.packageName !in games }
        }
    }
    SubScaffold(
        title = stringResource(R.string.add_game_dialog_title),
        onBack = onBack,
    ) {
        item(key = "find") { SearchField(query) { query = it } }
        val list = apps
        if (list == null) {
            item { Loading() }
        } else {
            items(filter(list, query), key = { it.packageName }) { app ->
                NavRow(
                    title = app.label,
                    summary = app.packageName,
                    leading = { AppIcon(app.packageName) },
                    onClick = {
                        registry.put(app.packageName, Profile.DEFAULT)
                        onBack()
                    }
                )
            }
        }
    }
}

/** Picks the apps pinned to the game panel's floating apps row. */
@Composable
fun FloatingAppsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { EnginePrefs(context) }
    var pinned by remember { mutableStateOf(prefs.floatingApps.orEmpty()) }
    var query by remember { mutableStateOf("") }
    val apps by produceState<List<AppEntry>?>(null) {
        value = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            FloatingWindows(context).launchableApps().mapNotNull { (pkg, label) ->
                appInfo(pm, pkg)?.let { AppEntry(pkg, label, it) }
            }
        }
    }
    SubScaffold(
        title = stringResource(R.string.floating_apps_title),
        onBack = onBack,
    ) {
        item(key = "find") { SearchField(query) { query = it } }
        item { FooterText(stringResource(R.string.floating_apps_summary)) }
        val list = apps
        if (list == null) {
            item { Loading() }
        } else {
            items(filter(list, query), key = { it.packageName }) { app ->
                val checked = app.packageName in pinned
                val toggle = {
                    // Keeps the order they were pinned in, which is the order on the panel
                    pinned = if (checked) pinned - app.packageName else pinned + app.packageName
                    prefs.floatingApps = pinned
                }
                ZeroOneRow(
                    title = app.label,
                    leading = { AppIcon(app.packageName) },
                    trailing = { Checkbox(checked = checked, onCheckedChange = null) },
                    modifier = Modifier.semantics { toggleableState = ToggleableState(checked) },
                    onClick = toggle,
                )
            }
        }
    }
}

private fun filter(apps: List<AppEntry>, query: String): List<AppEntry> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return apps
    return apps.filter { it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q) }
}

@Composable
fun SearchField(query: String, onQueryChange: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        placeholder = { Text(stringResource(R.string.app_profiles_search_hint)) },
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
fun Loading() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(32.dp),
        horizontalArrangement = Arrangement.Center
    ) {
        CircularProgressIndicator(modifier = Modifier.size(32.dp))
    }
}
