/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.SystemProperties
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.touch.ModeQuery
import com.fakhrads.zeroengine.touch.Touch
import com.fakhrads.zeroengine.ui.components.FooterText
import com.fakhrads.zeroengine.ui.components.HeroCard
import com.fakhrads.zeroengine.ui.components.NavRow
import com.fakhrads.zeroengine.ui.components.SettingSwitch
import com.fakhrads.zeroengine.ui.components.SettingsCard
import com.fakhrads.zeroengine.ui.components.SubScaffold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val PROP_TOUCH_WATERPROOF = "persist.sys.touch.waterproof"
private const val PROP_VENDOR_WATERPROOF = "persist.vendor.hostprocess.waterproof"
private const val SOURCE_URL = "https://github.com/fakhrads/android_packages_apps_ZeroEngine"

private fun isWaterproofActive(): Boolean {
    val sysProp = SystemProperties.get(PROP_TOUCH_WATERPROOF, "")
    if (sysProp.isNotEmpty()) return sysProp.toBoolean()
    return SystemProperties.getBoolean(PROP_VENDOR_WATERPROOF, false)
}

private fun setWaterproof(enabled: Boolean) {
    val value = enabled.toString()
    runCatching { SystemProperties.set(PROP_TOUCH_WATERPROOF, value) }
    runCatching { SystemProperties.set(PROP_VENDOR_WATERPROOF, value) }
}

/** Wet touch rejection; also opened on its own from Settings > Display. */
@Composable
fun WetTouchScreen(onBack: () -> Unit) {
    var enabled by remember { mutableStateOf(isWaterproofActive()) }
    SubScaffold(title = stringResource(R.string.touch_settings_title), onBack = onBack) {
        item {
            HeroCard(
                title = stringResource(R.string.touch_waterproof_switch_title),
                subtitle = stringResource(
                    if (enabled) R.string.touch_waterproof_switch_summary_on
                    else R.string.touch_waterproof_switch_summary_off
                ),
                icon = Icons.Default.WaterDrop,
                active = enabled,
                checked = enabled,
                onCheckedChange = {
                    setWaterproof(it)
                    enabled = isWaterproofActive()
                }
            )
        }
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
            IconButton(onClick = { round++ }) {
                Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.debug_refresh))
            }
        }
    ) {
        item {
            SettingsCard(
                title = stringResource(R.string.debug_backend, Touch.backend.name),
                icon = Icons.Default.Tune
            ) {
                DEBUG_MODES.forEachIndexed { i, (label, mode) ->
                    Column {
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
fun AboutScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val version = remember {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
    }
    SubScaffold(title = stringResource(R.string.about_title), onBack = onBack) {
        item {
            HeroCard(
                title = stringResource(R.string.app_name),
                subtitle = stringResource(R.string.about_version_short, version),
                icon = Icons.Default.Info,
                active = true
            )
        }
        item {
            SettingsCard(title = stringResource(R.string.about_source), icon = Icons.Default.Code) {
                NavRow(
                    title = stringResource(R.string.about_source),
                    summary = SOURCE_URL,
                    icon = Icons.Default.Code,
                    onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SOURCE_URL))) }
                )
            }
        }
        item {
            SettingsCard(title = stringResource(R.string.credits_title), icon = Icons.Default.Favorite) {
                listOf(
                    R.string.credits_author to R.string.credits_author_summary,
                    R.string.credits_grewal to R.string.credits_grewal_summary,
                ).forEach { (name, summary) ->
                    Column {
                        Text(
                            text = stringResource(name),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = stringResource(summary),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
