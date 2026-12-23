/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.screens

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Balance
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.AutoAwesomeMotion
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DisplaySettings
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Rocket
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.games.FrameGeneration
import com.fakhrads.zeroengine.games.GameModes
import com.fakhrads.zeroengine.games.GameRegistry
import com.fakhrads.zeroengine.games.GameSpoof
import com.fakhrads.zeroengine.games.Profile
import com.fakhrads.zeroengine.platform.RomPlatform
import com.fakhrads.zeroengine.thermal.ThermalPolicy
import com.fakhrads.zeroengine.thermal.ThermalScenario
import com.fakhrads.zeroengine.touch.Backend
import com.fakhrads.zeroengine.touch.Touch
import com.fakhrads.zeroengine.ui.KPROFILES_MODES
import com.fakhrads.zeroengine.ui.appLabel
import com.fakhrads.zeroengine.ui.theme.SereneTheme
import com.fakhrads.zeroengine.ui.components.Choice
import com.fakhrads.zeroengine.ui.components.ChoiceBottomSheet
import com.fakhrads.zeroengine.ui.components.ConfirmDialog
import com.fakhrads.zeroengine.ui.components.FooterText
import com.fakhrads.zeroengine.ui.components.Haptic
import com.fakhrads.zeroengine.ui.components.HeroCard
import com.fakhrads.zeroengine.ui.components.NavRow
import com.fakhrads.zeroengine.ui.components.PickerRow
import com.fakhrads.zeroengine.ui.components.SegmentedChoiceBar
import com.fakhrads.zeroengine.ui.components.SettingSlider
import com.fakhrads.zeroengine.ui.components.SettingSwitch
import com.fakhrads.zeroengine.ui.components.SettingsCard
import com.fakhrads.zeroengine.ui.components.SubSectionLabel
import com.fakhrads.zeroengine.ui.components.SubScaffold
import com.fakhrads.zeroengine.ui.components.rememberHaptic
import com.fakhrads.zeroengine.ui.components.squishable
import com.fakhrads.zeroengine.ui.kprofilesLabel
import com.fakhrads.zeroengine.ui.profileName
import com.fakhrads.zeroengine.ui.profileSummary
import com.fakhrads.zeroengine.ui.rememberPref
import com.fakhrads.zeroengine.ui.rememberPrefsVersion
import com.fakhrads.zeroengine.ui.thermalLabel
import kotlin.math.roundToInt

private fun refreshChoices(context: Context): List<Int> {
    val display =
        context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
    val rates =
        display?.supportedModes.orEmpty().map { it.refreshRate.roundToInt() }.distinct().sorted()
    return listOf(0) + rates
}

private fun audioLabel(preset: String): Int =
    when (preset) {
        EnginePrefs.AUDIO_BASS -> R.string.audio_bass
        EnginePrefs.AUDIO_VOCAL -> R.string.audio_vocal
        EnginePrefs.AUDIO_FOOTSTEPS -> R.string.audio_footsteps
        EnginePrefs.AUDIO_FLAT -> R.string.audio_flat
        else -> R.string.audio_off
    }

private fun scenarioShortLabel(scenario: Int): Int =
    when (scenario) {
        ThermalScenario.NORMAL -> R.string.hero_thermal_normal
        ThermalScenario.GAME -> R.string.scen_tgame_title
        ThermalScenario.STRICT_GAME -> R.string.scen_mgame_title
        ThermalScenario.HEAVY_GAME -> R.string.profile_heavy
        else -> R.string.game_override_auto
    }

private fun profileIcon(p: Profile): ImageVector =
    when (p) {
        Profile.HEAVY -> Icons.Default.Whatshot
        Profile.PERFORMANCE -> Icons.Default.Rocket
        Profile.BALANCED -> Icons.Default.Balance
        Profile.BATTERY -> Icons.Default.BatterySaver
    }

private val TUNING_LABELS =
    mapOf(
        Touch.UP_THRESHOLD to R.string.tune_up_threshold,
        Touch.TOLERANCE to R.string.tune_tolerance,
        Touch.AIM_SENSITIVITY to R.string.tune_aim_sensitivity,
        Touch.TAP_STABILITY to R.string.tune_tap_stability,
        Touch.EDGE_FILTER to R.string.tune_edge_filter,
    )

private enum class GameSheet { THERMAL, CPU, SPOOF }

/** One game: its profile, display/audio tuning, overlay overrides and touch settings. */
@Composable
fun GameScreen(pkg: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { EnginePrefs(context) }
    val registry = remember { GameRegistry(context) }
    val label = remember(pkg) { appLabel(context.packageManager, pkg) }
    val prefsVersion = rememberPrefsVersion()
    var profile by remember { mutableStateOf(registry.profile(pkg) ?: Profile.DEFAULT) }
    var resetVersion by remember { mutableIntStateOf(0) }
    var confirmReset by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var confirmFrames by remember { mutableStateOf(false) }
    var framesOn by remember(pkg) { mutableStateOf(FrameGeneration.isOn(context, pkg)) }
    val framesApart = remember(pkg, prefsVersion) { prefs.frameControlsApart(pkg) }
    val framesSign = remember(pkg, prefsVersion) { prefs.frameSign(pkg) }
    var activeSheet by remember { mutableStateOf<GameSheet?>(null) }

    val rateChoices = remember(context) { refreshChoices(context) }
    val rateNow = remember(pkg, prefsVersion) { prefs.refreshRate(pkg).toInt() }
    val scaleNow = remember(pkg, prefsVersion) { (prefs.resolutionScale(pkg) * 100).toInt() }
    val audioNow = remember(pkg, prefsVersion) { prefs.audioPreset(pkg) }
    val touchOn = remember(pkg, prefsVersion) { prefs.touchGameMode(pkg) }
    val expertOn = remember(pkg, prefsVersion) { prefs.isExpert(pkg) }
    val smotionCoreOn = remember(pkg, prefsVersion) { prefs.smotionSuperCoreEnabled(pkg) }
    val smotionCoreLevel = remember(pkg, prefsVersion) { prefs.smotionSuperCoreLevel(pkg) }
    val smotionAlgoOn = remember(pkg, prefsVersion) { prefs.smotionSuperAlgoEnabled(pkg) }
    val smotionAlgoLevel = remember(pkg, prefsVersion) { prefs.smotionSuperAlgoLevel(pkg) }
    val globalThermal = rememberPref { prefs.thermalMode }
    val appThermal = rememberPref(pkg) { prefs.appThermalProfile(pkg) }
    val globalKProfiles = rememberPref { prefs.kprofilesMode }
    val gameScenario = remember(pkg, prefsVersion) { prefs.gameScenario(pkg) }
    val gameKprofiles = remember(pkg, prefsVersion) { prefs.gameKprofiles(pkg) }
    val gameHud = remember(pkg, prefsVersion) { prefs.gameHud(pkg) }
    val gameDnd = remember(pkg, prefsVersion) { prefs.gameDnd(pkg) }
    var spoof by remember(pkg) { mutableStateOf(GameSpoof.deviceFor(context, pkg)?.id ?: "") }

    val effective = ThermalPolicy.resolve(
        global = globalThermal,
        app = appThermal,
        profile = profile,
        kprofiles = globalKProfiles,
        autoScenario = ThermalScenario.NORMAL,
        interactive = true,
        gameScenario = gameScenario,
        gameKprofiles = gameKprofiles,
    )
    val overridden = effective.source == ThermalPolicy.Source.OVERRIDE ||
        effective.source == ThermalPolicy.Source.APP

    val selectedProfileSummary = if (profile == Profile.BATTERY) {
        stringResource(profileSummary(profile), GameModes.BATTERY_FPS)
    } else {
        stringResource(profileSummary(profile))
    }

    val effectiveThermalText = stringResource(thermalLabel(effective.mode))
    val effectiveCpuText = stringResource(kprofilesLabel(effective.kprofiles))
    val thermalRowValue = if (gameScenario == EnginePrefs.FOLLOW) {
        stringResource(R.string.game_override_auto_value, effectiveThermalText)
    } else {
        stringResource(scenarioShortLabel(gameScenario))
    }
    val cpuRowValue = if (gameKprofiles == null) {
        stringResource(R.string.game_override_auto_value, effectiveCpuText)
    } else {
        stringResource(kprofilesLabel(gameKprofiles))
    }
    val spoofName = GameSpoof.DEVICES.firstOrNull { it.id == spoof }?.name
        ?: stringResource(R.string.overlay_state_off)

    SubScaffold(
        title = label,
        onBack = onBack,
        actions = {
            IconButton(onClick = { confirmReset = true }) {
                Icon(Icons.Default.RestartAlt, contentDescription = stringResource(R.string.reset_title))
            }
        }
    ) {
        item {
            HeroCard(
                title = label,
                subtitle = stringResource(profileName(profile)),
                icon = Icons.Default.SportsEsports,
                active = touchOn,
                chips = listOf(
                    Icons.Default.TouchApp to stringResource(
                        if (touchOn) R.string.game_touch_chip_on else R.string.game_touch_chip_off
                    ),
                    Icons.Default.Thermostat to effectiveThermalText,
                    Icons.Default.Memory to stringResource(R.string.hero_chip_kprofiles, effectiveCpuText)
                )
            )
        }

        // 1. Compact 2x2 Profile Selector Grid + live description of the chosen profile
        item {
            SettingsCard(title = stringResource(R.string.profile_title), icon = Icons.Default.Rocket) {
                ProfileGrid(
                    selected = profile,
                    enabled = !overridden,
                    onSelect = {
                        registry.put(pkg, it)
                        profile = it
                    }
                )
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = selectedProfileSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                    )
                }
                when (effective.source) {
                    ThermalPolicy.Source.OVERRIDE -> {
                        FooterText(stringResource(R.string.game_profile_overridden_bypass))
                        NavRow(
                            title = stringResource(R.string.game_profile_use_auto),
                            summary = null,
                            icon = Icons.Default.RestartAlt,
                            onClick = { prefs.thermalMode = ThermalScenario.MODE_AUTO }
                        )
                    }
                    ThermalPolicy.Source.APP -> {
                        FooterText(
                            stringResource(
                                R.string.game_profile_overridden_app,
                                stringResource(thermalLabel(appThermal))
                            )
                        )
                        NavRow(
                            title = stringResource(R.string.game_profile_use_game),
                            summary = null,
                            icon = Icons.Default.RestartAlt,
                            onClick = { prefs.setAppThermalProfile(pkg, ThermalScenario.MODE_AUTO) }
                        )
                    }
                    else -> {}
                }
            }
        }

        // 2. Display & Audio: compact segmented bars + render scale + optional device spoof sheet
        item(key = "tuning_$resetVersion") {
            SettingsCard(
                title = stringResource(R.string.game_display_audio_title),
                icon = Icons.Default.DisplaySettings
            ) {
                SubSectionLabel(stringResource(R.string.game_refresh_title))
                SegmentedChoiceBar(
                    choices = rateChoices.map { hz ->
                        Choice(
                            value = hz,
                            title = if (hz == 0) stringResource(R.string.game_refresh_auto_short)
                            else "$hz Hz"
                        )
                    },
                    selected = rateNow,
                    onSelect = { hz -> prefs.setRefreshRate(pkg, hz.toFloat()) }
                )
                FooterText(
                    stringResource(
                        if (rateNow == 0) R.string.game_refresh_system_summary
                        else R.string.game_refresh_summary
                    )
                )

                SettingSlider(
                    title = stringResource(R.string.game_scale_title),
                    value = scaleNow,
                    min = 50,
                    max = 100,
                    step = 5,
                    valueLabel = { "$it%" },
                    onValueChange = { prefs.setResolutionScale(pkg, it / 100f) }
                )
                FooterText(stringResource(R.string.game_scale_footer))

                SubSectionLabel(stringResource(R.string.game_audio_title))
                SegmentedChoiceBar(
                    choices = EnginePrefs.AUDIO_PRESETS.map { preset ->
                        Choice(value = preset, title = stringResource(audioLabel(preset)))
                    },
                    selected = audioNow,
                    onSelect = { prefs.setAudioPreset(pkg, it) }
                )

                if (RomPlatform.gamePropsSpoof) {
                    Spacer(Modifier.height(2.dp))
                    PickerRow(
                        title = stringResource(R.string.game_spoof_title),
                        valueText = spoofName,
                        icon = Icons.Default.PhoneAndroid,
                        isCustomized = spoof.isNotEmpty(),
                        onClick = { activeSheet = GameSheet.SPOOF }
                    )
                }
            }
        }

        // Frame generation, where the ROM has it
        if (FrameGeneration.isAvailable()) {
            item(key = "frames") {
                val competitive = FrameGeneration.isCompetitive(pkg)
                SettingsCard(
                    title = stringResource(R.string.frame_title),
                    icon = Icons.Default.AutoAwesomeMotion
                ) {
                    SettingSwitch(
                        title = stringResource(R.string.frame_switch),
                        subtitle = stringResource(
                            if (competitive) R.string.frame_competitive else R.string.frame_summary
                        ),
                        checked = framesOn && !competitive,
                        enabled = !competitive,
                        // Turning it on asks first
                        optimistic = false,
                        onCheckedChange = { on ->
                            if (on) {
                                confirmFrames = true
                            } else {
                                FrameGeneration.set(context, pkg, on = false)
                                framesOn = FrameGeneration.isOn(context, pkg)
                            }
                        }
                    )
                    AnimatedVisibility(visible = framesOn && !competitive) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            SettingSwitch(
                                title = stringResource(R.string.frame_apart_title),
                                subtitle = stringResource(R.string.frame_apart_summary),
                                checked = framesApart,
                                onCheckedChange = { prefs.setFrameControlsApart(pkg, it) }
                            )
                            SettingSwitch(
                                title = stringResource(R.string.frame_sign_title),
                                subtitle = stringResource(R.string.frame_sign_summary),
                                checked = framesSign,
                                onCheckedChange = { prefs.setFrameSign(pkg, it) }
                            )
                        }
                    }
                    if (!competitive) FooterText(stringResource(R.string.frame_footer))
                }
            }
        }

        // 3. Overlay & Overrides: compact segmented bars for HUD/DND + bottom-sheet pickers for Thermal/CPU
        item(key = "advanced_$resetVersion") {
            SettingsCard(
                title = stringResource(R.string.game_overrides_title),
                icon = Icons.Default.Tune
            ) {
                SubSectionLabel(stringResource(R.string.overlay_hud))
                SegmentedChoiceBar(
                    choices = listOf(
                        Choice(EnginePrefs.FOLLOW, stringResource(R.string.game_override_auto)),
                        Choice(EnginePrefs.HUD_OFF, stringResource(R.string.overlay_hud_off)),
                        Choice(EnginePrefs.HUD_FPS, stringResource(R.string.overlay_hud_fps)),
                        Choice(EnginePrefs.HUD_MONITOR, stringResource(R.string.overlay_monitor)),
                    ),
                    selected = gameHud,
                    onSelect = { prefs.setGameHud(pkg, it) }
                )

                SubSectionLabel(stringResource(R.string.overlay_dnd))
                SegmentedChoiceBar(
                    choices = listOf(
                        Choice(EnginePrefs.FOLLOW, stringResource(R.string.game_override_auto)),
                        Choice(1, stringResource(R.string.overlay_state_on)),
                        Choice(0, stringResource(R.string.overlay_state_off)),
                    ),
                    selected = gameDnd,
                    onSelect = { prefs.setGameDnd(pkg, it) }
                )

                Spacer(Modifier.height(2.dp))
                // Only a device whose device.json lists thermal scenarios has them
                if (remember { ThermalScenario.isAvailable() }) {
                    PickerRow(
                        title = stringResource(R.string.game_adv_scenario_title),
                        valueText = thermalRowValue,
                        icon = Icons.Default.Thermostat,
                        isCustomized = gameScenario != EnginePrefs.FOLLOW,
                        enabled = !overridden,
                        onClick = { activeSheet = GameSheet.THERMAL }
                    )
                }
                PickerRow(
                    title = stringResource(R.string.game_adv_cpu_title),
                    valueText = cpuRowValue,
                    icon = Icons.Default.Memory,
                    isCustomized = gameKprofiles != null,
                    enabled = !overridden,
                    onClick = { activeSheet = GameSheet.CPU }
                )
                FooterText(stringResource(R.string.game_overrides_summary))
            }
        }

        // 4. Touch tuning
        item(key = "touch_$resetVersion") {
            SettingsCard(title = stringResource(R.string.touch_category_title), icon = Icons.Default.TouchApp) {
                SettingSwitch(
                    title = stringResource(R.string.touch_game_mode_title),
                    subtitle = stringResource(R.string.touch_game_mode_summary),
                    checked = touchOn,
                    onCheckedChange = { prefs.setTouchGameMode(pkg, it) }
                )
                AnimatedVisibility(visible = touchOn) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SettingSwitch(
                            title = stringResource(R.string.expert_mode_title),
                            subtitle = stringResource(R.string.expert_mode_summary),
                            checked = expertOn,
                            enabled = touchOn,
                            onCheckedChange = { prefs.setExpert(pkg, it) }
                        )
                        val expertPreset = rememberPref(pkg) { prefs.expertPreset(pkg) }
                        AnimatedVisibility(visible = expertOn) {
                            SettingSlider(
                                title = stringResource(R.string.expert_preset_title),
                                value = expertPreset,
                                min = Touch.EXPERT_RANGE.min,
                                max = Touch.EXPERT_RANGE.max,
                                enabled = touchOn,
                                onValueChange = { prefs.setExpertPreset(pkg, it) }
                            )
                        }
                        AnimatedVisibility(visible = !expertOn) {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Touch.TUNING.forEach { (mode, range) ->
                                    val tuned = rememberPref(pkg, mode) { prefs.tuning(pkg, mode) }
                                    SettingSlider(
                                        title = stringResource(TUNING_LABELS.getValue(mode)),
                                        value = tuned,
                                        min = range.min,
                                        max = range.max,
                                        enabled = touchOn,
                                        onValueChange = { prefs.setTuning(pkg, mode, it) }
                                    )
                                }
                            }
                        }
                        if (Touch.backend == Backend.HAL) {
                            SubSectionLabel(stringResource(R.string.smotion_section_title))
                            SettingSwitch(
                                title = stringResource(R.string.smotion_super_core_title),
                                subtitle = stringResource(R.string.smotion_super_core_summary),
                                checked = smotionCoreOn,
                                enabled = touchOn,
                                onCheckedChange = { prefs.setSmotionSuperCoreEnabled(pkg, it) }
                            )
                            AnimatedVisibility(visible = smotionCoreOn) {
                                SettingSlider(
                                    title = stringResource(R.string.smotion_super_core_level),
                                    value = smotionCoreLevel,
                                    min = Touch.SMOTION_CORE_RANGE.min,
                                    max = Touch.SMOTION_CORE_RANGE.max,
                                    enabled = touchOn,
                                    onValueChange = { prefs.setSmotionSuperCoreLevel(pkg, it) }
                                )
                            }
                            SettingSwitch(
                                title = stringResource(R.string.smotion_super_algo_title),
                                subtitle = stringResource(R.string.smotion_super_algo_summary),
                                checked = smotionAlgoOn,
                                enabled = touchOn,
                                onCheckedChange = { prefs.setSmotionSuperAlgoEnabled(pkg, it) }
                            )
                            AnimatedVisibility(visible = smotionAlgoOn) {
                                SettingSlider(
                                    title = stringResource(R.string.smotion_super_algo_level),
                                    value = smotionAlgoLevel,
                                    min = Touch.SMOTION_ALGO_RANGE.min,
                                    max = Touch.SMOTION_ALGO_RANGE.max,
                                    enabled = touchOn,
                                    onValueChange = { prefs.setSmotionSuperAlgoLevel(pkg, it) }
                                )
                            }
                        }
                    }
                }
            }
        }

        // 5. Remove game
        item {
            SettingsCard(title = stringResource(R.string.remove_game_title), icon = Icons.Default.Delete) {
                FooterText(stringResource(R.string.remove_game_summary))
                FilledTonalButton(
                    onClick = { confirmRemove = true },
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.remove_game_confirm))
                }
            }
        }
    }

    when (activeSheet) {
        GameSheet.THERMAL -> {
            ChoiceBottomSheet(
                title = stringResource(R.string.game_adv_scenario_title),
                subtitle = stringResource(R.string.game_overrides_summary),
                choices = listOf(
                    Choice(EnginePrefs.FOLLOW, stringResource(R.string.game_adv_follow_profile)),
                    Choice(
                        ThermalScenario.NORMAL,
                        stringResource(R.string.hero_thermal_normal),
                        stringResource(R.string.scen_normal_summary),
                    ),
                    Choice(
                        ThermalScenario.GAME,
                        stringResource(R.string.scen_tgame_title),
                        stringResource(R.string.scen_tgame_summary),
                    ),
                    Choice(
                        ThermalScenario.STRICT_GAME,
                        stringResource(R.string.scen_mgame_title),
                        stringResource(R.string.scen_mgame_summary),
                    ),
                    Choice(
                        ThermalScenario.HEAVY_GAME,
                        stringResource(R.string.profile_heavy),
                        stringResource(R.string.scen_heavy_summary),
                    ),
                ).filter { it.value == EnginePrefs.FOLLOW || ThermalScenario.supports(it.value) },
                selected = gameScenario,
                onSelect = { prefs.setGameScenario(pkg, it) },
                onDismiss = { activeSheet = null }
            )
        }
        GameSheet.CPU -> {
            ChoiceBottomSheet(
                title = stringResource(R.string.game_adv_cpu_title),
                subtitle = stringResource(R.string.game_overrides_summary),
                choices = listOf(Choice<String?>(null, stringResource(R.string.game_adv_follow_profile))) +
                    KPROFILES_MODES.map { Choice<String?>(it, stringResource(kprofilesLabel(it))) },
                selected = gameKprofiles,
                onSelect = { prefs.setGameKprofiles(pkg, it) },
                onDismiss = { activeSheet = null }
            )
        }
        GameSheet.SPOOF -> {
            ChoiceBottomSheet(
                title = stringResource(R.string.game_spoof_title),
                subtitle = stringResource(
                    if (RomPlatform.spoofsSoc) R.string.game_spoof_summary
                    else R.string.game_spoof_summary_model
                ),
                choices = listOf(Choice("", stringResource(R.string.game_spoof_off))) +
                    GameSpoof.DEVICES.map { device ->
                        Choice(
                            device.id,
                            device.name,
                            if (RomPlatform.spoofsSoc) {
                                stringResource(R.string.game_spoof_soc, device.soc)
                            } else null,
                        )
                    },
                selected = spoof,
                onSelect = { id ->
                    spoof = id
                    GameSpoof.setDevice(context, pkg, GameSpoof.DEVICES.firstOrNull { it.id == id })
                },
                onDismiss = { activeSheet = null }
            )
        }
        null -> {}
    }

    if (confirmReset) {
        ConfirmDialog(
            title = stringResource(R.string.reset_title),
            message = stringResource(R.string.reset_message),
            icon = Icons.Default.RestartAlt,
            confirmLabel = stringResource(android.R.string.ok),
            onConfirm = {
                prefs.reset(pkg)
                resetVersion++
                confirmReset = false
            },
            onDismiss = { confirmReset = false }
        )
    }
    if (confirmFrames) {
        ConfirmDialog(
            title = stringResource(R.string.frame_confirm_title),
            message = stringResource(R.string.frame_confirm_message),
            icon = Icons.Default.AutoAwesomeMotion,
            confirmLabel = stringResource(R.string.frame_confirm_ok),
            onConfirm = {
                confirmFrames = false
                FrameGeneration.set(context, pkg, on = true)
                framesOn = FrameGeneration.isOn(context, pkg)
            },
            onDismiss = { confirmFrames = false }
        )
    }
    if (confirmRemove) {
        ConfirmDialog(
            title = stringResource(R.string.remove_game_title),
            message = stringResource(R.string.remove_game_message),
            icon = Icons.Default.Delete,
            confirmLabel = stringResource(R.string.remove_game_confirm),
            onConfirm = {
                confirmRemove = false
                FrameGeneration.set(context, pkg, on = false)
                registry.remove(pkg)
                onBack()
            },
            onDismiss = { confirmRemove = false }
        )
    }
}

@Composable
private fun ProfileGrid(
    selected: Profile,
    enabled: Boolean,
    onSelect: (Profile) -> Unit
) {
    val haptic = rememberHaptic()
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.5f),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Profile.entries.chunked(2).forEach { pair ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                pair.forEach { item ->
                    val isSelected = item == selected
                    val serene = SereneTheme.palette
                    val bg by animateColorAsState(
                        if (isSelected) serene.tonalActive else serene.well,
                        label = "profile_bg"
                    )
                    Surface(
                        onClick = {
                            if (!isSelected) {
                                haptic(Haptic.CLICK)
                                onSelect(item)
                            }
                        },
                        enabled = enabled,
                        modifier = Modifier
                            .weight(1f)
                            .squishable(enabled, scaleDown = 0.95f),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
                        color = bg
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (isSelected) colors.primary
                                            else colors.onSurfaceVariant.copy(alpha = 0.12f)
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = profileIcon(item),
                                        contentDescription = null,
                                        tint = if (isSelected) colors.onPrimary else colors.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = colors.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Text(
                                text = stringResource(profileName(item)),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                                color = if (isSelected) colors.onPrimaryContainer else colors.onSurface,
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
