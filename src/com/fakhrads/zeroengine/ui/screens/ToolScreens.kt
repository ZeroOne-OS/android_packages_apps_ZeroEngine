/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.touch.ModeQuery
import com.fakhrads.zeroengine.touch.Touch
import com.fakhrads.zeroengine.touch.Waterproof
import com.fakhrads.zeroengine.ui.Routes
import com.fakhrads.zeroengine.ui.components.FooterText
import com.fakhrads.zeroengine.ui.components.HeroCard
import com.fakhrads.zeroengine.ui.components.NavRow
import com.fakhrads.zeroengine.ui.components.SereneOrbButton
import com.fakhrads.zeroengine.ui.components.SettingsCard
import com.fakhrads.zeroengine.ui.components.SubScaffold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.zeroone.support.expressive.ZeroOneRow

private const val SOURCE_URL = "https://github.com/fakhrads/android_packages_apps_ZeroEngine"

/** Wet touch rejection; also opened on its own from Settings > Display. */
@Composable
fun WetTouchScreen(onBack: () -> Unit) {
    var enabled by remember { mutableStateOf(Waterproof.isEnabled()) }
    val scope = rememberCoroutineScope()
    SubScaffold(
        title = stringResource(R.string.touch_settings_title),
        onBack = onBack,
        hero = {
            HeroCard(
                title = stringResource(R.string.touch_waterproof_switch_title),
                subtitle = stringResource(
                    if (enabled) R.string.touch_waterproof_switch_summary_on
                    else R.string.touch_waterproof_switch_summary_off
                ),
                checked = enabled,
                onCheckedChange = {
                    enabled = it
                    scope.launch(Dispatchers.IO) { Waterproof.setEnabled(it) }
                }
            )
        }
    ) {
        item { FooterText(stringResource(R.string.touch_waterproof_footer)) }
    }
}

private val DEBUG_MODES =
    listOf(
        "Game_Mode" to Touch.GAME_MODE,
        "Active_Mode" to 1,
        "Up_Threshold" to Touch.UP_THRESHOLD,
        "Tolerance" to Touch.TOLERANCE,
        "Aim_Sensitivity" to Touch.AIM_SENSITIVITY,
        "Tap_Stability" to Touch.TAP_STABILITY,
        "Expert_Mode" to Touch.EXPERT_MODE,
        "Edge_Filter" to Touch.EDGE_FILTER,
        "Panel_Orientation" to Touch.PANEL_ORIENTATION,
        "Report_Rate" to 9,
        "Super_Report" to Touch.SUPER_REPORT,
        "THP_Report_Rate" to Touch.THP_REPORT_RATE,
        "SMotion_SuperCore" to Touch.SMOTION_SUPER_CORE,
        "SMotion_SuperAlgo" to Touch.SMOTION_SUPER_ALGO,
        "SMotion_GameStart" to Touch.SMOTION_GAME_START,
    )

private fun format(query: ModeQuery): String {
    fun s(value: Int?) = value?.toString() ?: "-"
    val values = query.values?.joinToString(",", "[", "]") ?: "-"
    return "cur=${s(query.cur)}  def=${s(query.def)}  min=${s(query.min)}  " +
        "max=${s(query.max)}  values=$values"
}

/** What the touch backend reports for each mode. */
@Composable
fun DebugScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var round by remember { mutableIntStateOf(0) }
    var results by remember { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(round) {
        results = null
        Touch.attach(context)
        results = withContext(Dispatchers.IO) { DEBUG_MODES.map { (_, mode) -> format(Touch.queryMode(mode)) } }
    }
    SubScaffold(
        title = stringResource(R.string.debug_title),
        onBack = onBack,
        actions = {
            SereneOrbButton(
                icon = Icons.Default.Refresh,
                contentDescription = stringResource(R.string.debug_refresh),
                onClick = { round++ }
            )
        }
    ) {
        item {
            SettingsCard(
                title = stringResource(R.string.debug_backend, Touch.backend.name),
                icon = Icons.Default.Tune
            ) {
                DEBUG_MODES.forEachIndexed { i, (label, mode) ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp)) {
                        Text(
                            text = "$label ($mode)",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium
                        )
                        SelectionContainer {
                            Text(
                                text = results?.getOrNull(i) ?: stringResource(R.string.debug_querying),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AboutScreen(onBack: () -> Unit, open: (String) -> Unit) {
    val context = LocalContext.current
    val version = remember {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
    }
    SubScaffold(
        title = stringResource(R.string.about_title),
        onBack = onBack,
        hero = {
            HeroCard(
                title = stringResource(R.string.app_name),
                subtitle = stringResource(R.string.about_version_short, version),
            )
        }
    ) {
        item {
            SettingsCard(title = stringResource(R.string.about_source), icon = Icons.Default.Code) {
                NavRow(
                    title = stringResource(R.string.about_source),
                    summary = SOURCE_URL,
                    icon = Icons.Default.Code,
                    onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SOURCE_URL))) }
                )
                NavRow(
                    title = stringResource(R.string.debug_title),
                    summary = null,
                    icon = Icons.Default.Tune,
                    onClick = { open(Routes.DEBUG) }
                )
            }
        }
        item {
            SettingsCard(title = stringResource(R.string.credits_title), icon = Icons.Default.Favorite) {
                listOf(
                    R.string.credits_author to R.string.credits_author_summary,
                    R.string.credits_grewal to R.string.credits_grewal_summary,
                ).forEach { (name, summary) ->
                    ZeroOneRow(title = stringResource(name), summary = stringResource(summary))
                }
            }
        }
    }
}
