/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.screens

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.DoNotDisturb
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Rocket
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.danmaku.DanmakuManager
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.overlay.OverlayPalette
import com.fakhrads.zeroengine.session.SessionReportActivity
import com.fakhrads.zeroengine.ui.Routes
import com.fakhrads.zeroengine.ui.TabNav
import com.fakhrads.zeroengine.ui.charging.ProviderChargingControl
import com.fakhrads.zeroengine.ui.components.Choice
import com.fakhrads.zeroengine.ui.components.FooterText
import com.fakhrads.zeroengine.ui.components.Haptic
import com.fakhrads.zeroengine.ui.components.HeroCard
import com.fakhrads.zeroengine.ui.components.NavRow
import com.fakhrads.zeroengine.ui.components.SegmentedChoiceBar
import com.fakhrads.zeroengine.ui.components.SettingSlider
import com.fakhrads.zeroengine.ui.components.SettingSwitch
import com.fakhrads.zeroengine.ui.components.SettingsCard
import com.fakhrads.zeroengine.ui.components.TabScaffold
import com.fakhrads.zeroengine.ui.components.rememberHaptic
import com.fakhrads.zeroengine.ui.components.squishable
import com.fakhrads.zeroengine.ui.rememberPrefsVersion
import com.fakhrads.zeroengine.ui.theme.SereneTheme
import kotlin.math.roundToInt
import org.zeroone.support.expressive.FieldTone
import org.zeroone.support.expressive.rememberFieldColors

private const val HUD_OFF = 0
private const val HUD_FPS = 1
private const val HUD_MONITOR = 2

private fun themeLabel(theme: String): Int =
    when (theme) {
        EnginePrefs.THEME_CYBER -> R.string.overlay_theme_cyber
        EnginePrefs.THEME_CRIMSON -> R.string.overlay_theme_crimson
        EnginePrefs.THEME_EMERALD -> R.string.overlay_theme_emerald
        EnginePrefs.THEME_VIOLET -> R.string.overlay_theme_violet
        EnginePrefs.THEME_GOLD -> R.string.overlay_theme_gold
        else -> R.string.overlay_theme_dynamic
    }

private fun shapeCornerDp(shape: String): Int =
    when (shape) {
        EnginePrefs.SHAPE_SHARP -> 6
        EnginePrefs.SHAPE_PILL -> 26
        else -> 18
    }

/**
 * Game panel configuration: master Hero switch, live visual overlay appearance preview + swatches,
 * compact handle & HUD controls, and clearly grouped gameplay tools.
 */
@Composable
fun PanelScreen(open: (String) -> Unit, tabs: TabNav) {
    val context = LocalContext.current
    val prefs = remember { EnginePrefs(context) }
    rememberPrefsVersion()
    val overlayOn = prefs.overlayEnabled
    val hud =
        when {
            prefs.monitorHud -> HUD_MONITOR
            prefs.fpsCounter -> HUD_FPS
            else -> HUD_OFF
        }
    val handleRight = prefs.handleRight
    val handleY = prefs.handleY
    val quickRail = prefs.quickRail
    val overlayTheme = prefs.overlayTheme
    val overlayShape = prefs.overlayShape
    val panelOpacity = prefs.panelOpacity
    val monitorOpacity = prefs.monitorOpacity
    val autoDnd = prefs.autoDnd
    val blockHeadsUp = prefs.blockHeadsUp
    val autoLockStatusBar = prefs.autoLockStatusBar
    val autoLockNavigation = prefs.autoLockNavigation
    val danmakuEnabled = prefs.danmakuEnabled
    val wifiLowLatency = prefs.wifiLowLatency
    val refreshRatePerGame = prefs.refreshRatePerGame
    val musicPlayer = prefs.musicPlayer
    val afkBlackoutEnabled = prefs.afkBlackoutEnabled
    val autoBoost = prefs.autoBoost
    val autoBypassCharging = prefs.autoBypassCharging
    val pingHost = prefs.pingHost
    val networkNotice = prefs.networkNotice
    val sessionHistory = prefs.sessionHistory

    val hudChipLabel = when (hud) {
        HUD_FPS -> stringResource(R.string.overlay_hud_fps)
        HUD_MONITOR -> stringResource(R.string.overlay_monitor)
        else -> stringResource(R.string.overlay_hud_off)
    }

    TabScaffold(
        navItems = tabs.items,
        currentRoute = tabs.current,
        onNavigate = tabs.navigate,
        hero = {
            HeroCard(
                title = stringResource(R.string.overlay_enable_title),
                subtitle = stringResource(
                    if (overlayOn) R.string.overlay_enable_summary else R.string.panel_off_footer
                ),
                checked = overlayOn,
                onCheckedChange = { prefs.overlayEnabled = it },
                chips = listOf(
                    Icons.Default.DragHandle to stringResource(
                        if (handleRight) R.string.panel_handle_right else R.string.panel_handle_left
                    ),
                    Icons.Default.Layers to "${stringResource(R.string.overlay_hud)}: $hudChipLabel",
                    Icons.Default.Palette to stringResource(themeLabel(overlayTheme)),
                )
            )
        }
    ) {
        // 1. Master Hero Card with integrated toggle and active summary chips

        // 2. Overlay Appearance: Live Preview + Labeled Color Swatch Grid + Visual Shape Cards + Opacity
        item {
            SettingsCard(title = stringResource(R.string.overlay_style_title), icon = Icons.Default.Palette) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                OverlayLivePreview(
                    theme = overlayTheme,
                    shape = overlayShape,
                    opacityPercent = panelOpacity,
                    enabled = overlayOn,
                )

                Text(stringResource(R.string.overlay_theme_title), style = MaterialTheme.typography.titleMedium)
                ThemeSwatchGrid(
                    selected = overlayTheme,
                    enabled = overlayOn,
                    onSelect = { prefs.overlayTheme = it }
                )

                Text(stringResource(R.string.overlay_shape_title), style = MaterialTheme.typography.titleMedium)
                ShapeChoiceRow(
                    selected = overlayShape,
                    enabled = overlayOn,
                    onSelect = { prefs.overlayShape = it }
                )
                }

                SettingSlider(
                    title = stringResource(R.string.overlay_opacity_title),
                    value = panelOpacity,
                    min = 75,
                    max = 100,
                    step = 5,
                    enabled = overlayOn,
                    valueLabel = { "$it%" },
                    onValueChange = { prefs.panelOpacity = it },
                )
            }
        }

        // 3. Handle & HUD (compact segmented controls)
        item {
            SettingsCard(title = stringResource(R.string.panel_handle_title), icon = Icons.Default.DragHandle) {
                SegmentedChoiceBar(
                    title = stringResource(R.string.panel_handle_position),
                    choices = listOf(
                        Choice(false, stringResource(R.string.panel_handle_left)),
                        Choice(true, stringResource(R.string.panel_handle_right)),
                    ),
                    selected = handleRight,
                    onSelect = { prefs.handleRight = it },
                    enabled = overlayOn,
                )
                SettingSlider(
                    title = stringResource(R.string.panel_handle_height),
                    value = (handleY * 100).roundToInt(),
                    min = 5,
                    max = 95,
                    step = 5,
                    enabled = overlayOn,
                    valueLabel = { "$it%" },
                    onValueChange = { prefs.handleY = it / 100f },
                )
                SettingSwitch(
                    title = stringResource(R.string.panel_quick_rail_title),
                    subtitle = stringResource(R.string.panel_quick_rail_summary),
                    checked = quickRail,
                    onCheckedChange = { prefs.quickRail = it },
                    enabled = overlayOn,
                )

                SegmentedChoiceBar(
                    title = stringResource(R.string.overlay_hud),
                    choices = listOf(
                        Choice(HUD_OFF, stringResource(R.string.overlay_hud_off)),
                        Choice(HUD_FPS, stringResource(R.string.overlay_hud_fps)),
                        Choice(HUD_MONITOR, stringResource(R.string.overlay_monitor)),
                    ),
                    selected = hud,
                    onSelect = {
                        prefs.fpsCounter = it == HUD_FPS
                        prefs.monitorHud = it == HUD_MONITOR
                    },
                    enabled = overlayOn,
                )
                if (hud != HUD_OFF) {
                    FooterText(
                        stringResource(
                            if (hud == HUD_FPS) R.string.panel_hud_fps_summary
                            else R.string.panel_hud_monitor_summary
                        )
                    )
                }
                AnimatedVisibility(visible = hud == HUD_MONITOR) {
                    SettingSlider(
                        title = stringResource(R.string.monitor_hud_opacity),
                        value = monitorOpacity,
                        min = EnginePrefs.MONITOR_ALPHA_MIN,
                        max = 100,
                        step = 5,
                        enabled = overlayOn && hud == HUD_MONITOR,
                        valueLabel = { "$it%" },
                        onValueChange = { prefs.monitorOpacity = it },
                    )
                }
            }
        }

        // 4. Focus & Interruptions
        item {
            SettingsCard(
                title = stringResource(R.string.panel_focus_title),
                icon = Icons.Default.DoNotDisturb
            ) {
                SettingSwitch(
                    title = stringResource(R.string.overlay_dnd),
                    subtitle = stringResource(R.string.auto_dnd_summary),
                    checked = autoDnd,
                    onCheckedChange = { prefs.autoDnd = it },
                )
                SettingSwitch(
                    title = stringResource(R.string.home_block_headsup),
                    subtitle = stringResource(R.string.block_headsup_summary),
                    checked = blockHeadsUp,
                    onCheckedChange = {
                        prefs.blockHeadsUp = it
                        DanmakuManager.get()?.syncHeadsUpSuppression()
                    },
                )
                SettingSwitch(
                    title = stringResource(R.string.overlay_lock_status_bar),
                    subtitle = null,
                    checked = autoLockStatusBar,
                    onCheckedChange = { prefs.autoLockStatusBar = it },
                )
                SettingSwitch(
                    title = stringResource(R.string.overlay_lock_navigation),
                    subtitle = null,
                    checked = autoLockNavigation,
                    onCheckedChange = { prefs.autoLockNavigation = it },
                )
                SettingSwitch(
                    title = stringResource(R.string.overlay_danmaku),
                    subtitle = stringResource(R.string.danmaku_summary),
                    checked = danmakuEnabled,
                    onCheckedChange = {
                        prefs.danmakuEnabled = it
                        DanmakuManager.get()?.syncState()
                    },
                )
            }
        }

        // 5. Gameplay & Network
        item {
            SettingsCard(
                title = stringResource(R.string.panel_gameplay_title),
                icon = Icons.Default.SportsEsports
            ) {
                SettingSwitch(
                    title = stringResource(R.string.panel_auto_boost_title),
                    subtitle = stringResource(R.string.panel_auto_boost_summary),
                    checked = autoBoost,
                    onCheckedChange = { prefs.autoBoost = it },
                )
                SettingSwitch(
                    title = stringResource(R.string.home_wifi_low_latency),
                    subtitle = null,
                    checked = wifiLowLatency,
                    onCheckedChange = { prefs.wifiLowLatency = it },
                )
                SettingSwitch(
                    title = stringResource(R.string.home_refresh_per_game),
                    subtitle = null,
                    checked = refreshRatePerGame,
                    onCheckedChange = { prefs.refreshRatePerGame = it },
                )
                if (remember { ProviderChargingControl.isAvailable(context) }) {
                    SettingSwitch(
                        title = stringResource(R.string.panel_battery_hold_title),
                        subtitle = stringResource(R.string.panel_battery_hold_summary),
                        checked = autoBypassCharging,
                        onCheckedChange = { prefs.autoBypassCharging = it },
                    )
                }
                SettingSwitch(
                    title = stringResource(R.string.panel_network_notice_title),
                    subtitle = stringResource(R.string.panel_network_notice_summary, pingHost),
                    checked = networkNotice,
                    onCheckedChange = { prefs.networkNotice = it },
                )
                SettingSwitch(
                    title = stringResource(R.string.overlay_music),
                    subtitle = stringResource(R.string.panel_music_summary),
                    checked = musicPlayer,
                    onCheckedChange = { prefs.musicPlayer = it },
                    enabled = overlayOn,
                )
                SettingSwitch(
                    title = stringResource(R.string.overlay_afk_button),
                    subtitle = stringResource(R.string.panel_afk_summary),
                    checked = afkBlackoutEnabled,
                    onCheckedChange = { prefs.afkBlackoutEnabled = it },
                    enabled = overlayOn,
                )
            }
        }

        // 6. Floating apps & Reports
        item {
            SettingsCard(
                title = stringResource(R.string.panel_reports_title),
                icon = Icons.Default.Apps
            ) {
                NavRow(
                    title = stringResource(R.string.floating_apps_title),
                    summary = stringResource(R.string.floating_apps_summary),
                    icon = Icons.Default.Apps,
                    onClick = { open(Routes.FLOATING_APPS) },
                )
                SettingSwitch(
                    title = stringResource(R.string.panel_session_history_title),
                    subtitle = stringResource(R.string.panel_session_history_summary),
                    checked = sessionHistory,
                    onCheckedChange = { prefs.sessionHistory = it },
                )
                NavRow(
                    title = stringResource(R.string.overlay_report_title),
                    summary = stringResource(R.string.panel_session_history_summary),
                    icon = Icons.Default.Assessment,
                    onClick = {
                        context.startActivity(
                            Intent(context, SessionReportActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    },
                )
                NavRow(
                    title = stringResource(R.string.panel_ai_summary_title),
                    summary = stringResource(R.string.panel_ai_summary_summary),
                    icon = Icons.Default.AutoAwesome,
                    onClick = { open(Routes.AI_SUMMARY) },
                )
            }
        }
    }
}

/**
 * Live mini preview of the in-game panel reflecting chosen [theme], [shape], and [opacityPercent].
 */
@Composable
private fun OverlayLivePreview(
    theme: String,
    shape: String,
    opacityPercent: Int,
    enabled: Boolean
) {
    val context = LocalContext.current
    val palette = remember(context, theme) { OverlayPalette.of(context, theme) }
    val cornerDp = shapeCornerDp(shape).dp
    val alpha = (opacityPercent / 100f).coerceIn(0.65f, 1f)
    val surfaceBg = Color(palette.surfaceContainer).copy(alpha = alpha)
    val borderCol = Color(palette.primary).copy(alpha = 0.55f)
    val primaryCol = Color(palette.primary)
    val onSurfaceCol = Color(palette.onSurface)
    val subTextCol = Color(palette.onSurfaceVariant)
    val chipBg = Color(palette.primaryContainer)
    val chipFg = Color(palette.onPrimaryContainer)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f),
        shape = RoundedCornerShape(cornerDp),
        color = surfaceBg,
        border = BorderStroke(1.25.dp, borderCol)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(primaryCol)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.panel_preview_label),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = subTextCol
                    )
                }
                Surface(
                    shape = RoundedCornerShape((cornerDp.value * 0.65f).coerceAtLeast(4f).dp),
                    color = chipBg
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Rocket,
                            contentDescription = null,
                            tint = chipFg,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.profile_performance),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = chipFg
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape((cornerDp.value * 0.7f).coerceAtLeast(4f).dp),
                    color = Color(palette.surfaceContainerHigh)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Speed,
                            contentDescription = null,
                            tint = primaryCol,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "120 FPS",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = onSurfaceCol
                        )
                    }
                }
                Surface(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape((cornerDp.value * 0.7f).coerceAtLeast(4f).dp),
                    color = Color(palette.surfaceContainerHigh)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Thermostat,
                            contentDescription = null,
                            tint = primaryCol,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "36 °C",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = onSurfaceCol
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ThemeSwatchGrid(
    selected: String,
    enabled: Boolean,
    onSelect: (String) -> Unit
) {
    val context = LocalContext.current
    val haptic = rememberHaptic()
    val colors = MaterialTheme.colorScheme
    val themes = listOf(
        EnginePrefs.THEME_DYNAMIC,
        EnginePrefs.THEME_CYBER,
        EnginePrefs.THEME_CRIMSON,
        EnginePrefs.THEME_EMERALD,
        EnginePrefs.THEME_VIOLET,
        EnginePrefs.THEME_GOLD,
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.5f),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        themes.chunked(2).forEach { pair ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                pair.forEach { themeId ->
                    val isSelected = themeId == selected
                    val swatch = remember(context, themeId) {
                        Color(OverlayPalette.swatchColor(context, themeId))
                    }
                    val serene = SereneTheme.palette
                    val bg by animateColorAsState(
                        if (isSelected) serene.tonalActive else serene.well,
                        label = "theme_swatch_bg"
                    )
                    Surface(
                        onClick = {
                            if (!isSelected) {
                                haptic(Haptic.CLICK)
                                onSelect(themeId)
                            }
                        },
                        enabled = enabled,
                        modifier = Modifier
                            .weight(1f)
                            .squishable(enabled, scaleDown = 0.95f),
                        shape = RoundedCornerShape(18.dp),
                        color = bg
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .background(swatch)
                                    .border(
                                        width = 1.5.dp,
                                        color = colors.onSurface.copy(alpha = 0.2f),
                                        shape = CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = if (swatch.luminance() > 0.45f) Color.Black else Color.White,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = stringResource(themeLabel(themeId)),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = if (isSelected) rememberFieldColors(FieldTone.PRIMARY).content else colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShapeChoiceRow(
    selected: String,
    enabled: Boolean,
    onSelect: (String) -> Unit
) {
    val haptic = rememberHaptic()
    val colors = MaterialTheme.colorScheme
    val shapes = listOf(
        Triple(EnginePrefs.SHAPE_ROUNDED, R.string.overlay_shape_rounded, 10.dp),
        Triple(EnginePrefs.SHAPE_SHARP, R.string.overlay_shape_sharp, 3.dp),
        Triple(EnginePrefs.SHAPE_PILL, R.string.overlay_shape_pill, 16.dp),
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.5f),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        shapes.forEach { (id, labelRes, previewRadius) ->
            val isSelected = id == selected
            val serene = SereneTheme.palette
            val bg by animateColorAsState(
                if (isSelected) serene.tonalActive else serene.well,
                label = "shape_bg"
            )
            val strokeColor = if (isSelected) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.55f)
            Surface(
                onClick = {
                    if (!isSelected) {
                        haptic(Haptic.CLICK)
                        onSelect(id)
                    }
                },
                enabled = enabled,
                modifier = Modifier
                    .weight(1f)
                    .squishable(enabled, scaleDown = 0.95f),
                shape = RoundedCornerShape(18.dp),
                color = bg
            ) {
                Column(
                    modifier = Modifier.padding(vertical = 12.dp, horizontal = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .width(34.dp)
                            .height(22.dp)
                            .clip(RoundedCornerShape(previewRadius))
                            .background(
                                if (isSelected) colors.primary.copy(alpha = 0.22f)
                                else colors.surfaceContainerHighest
                            )
                            .border(
                                width = 1.75.dp,
                                color = strokeColor,
                                shape = RoundedCornerShape(previewRadius)
                            )
                    )
                    Text(
                        text = stringResource(labelRes),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        color = if (isSelected) rememberFieldColors(FieldTone.PRIMARY).content else colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
