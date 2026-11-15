/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.screens

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.Balance
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Rocket
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.games.GameModes
import com.fakhrads.zeroengine.games.GameRegistry
import com.fakhrads.zeroengine.games.Profile
import com.fakhrads.zeroengine.thermal.ThermalPolicy
import com.fakhrads.zeroengine.thermal.ThermalScenario
import com.fakhrads.zeroengine.touch.Touch
import com.fakhrads.zeroengine.ui.appLabel
import com.fakhrads.zeroengine.ui.kprofilesLabel
import com.fakhrads.zeroengine.ui.thermalLabel
import com.fakhrads.zeroengine.games.GameSpoof
import com.fakhrads.zeroengine.platform.RomPlatform
import com.fakhrads.zeroengine.ui.components.SectionTitle
import com.fakhrads.zeroengine.ui.KPROFILES_MODES
import com.fakhrads.zeroengine.ui.components.Choice
import com.fakhrads.zeroengine.ui.components.ChoiceList
import com.fakhrads.zeroengine.ui.components.ConfirmDialog
import com.fakhrads.zeroengine.ui.components.FooterText
import com.fakhrads.zeroengine.ui.components.HeroCard
import com.fakhrads.zeroengine.ui.components.NavRow
import com.fakhrads.zeroengine.ui.components.SettingSlider
import com.fakhrads.zeroengine.ui.components.SettingSwitch
import com.fakhrads.zeroengine.ui.components.SettingsCard
import com.fakhrads.zeroengine.ui.components.SubScaffold
import com.fakhrads.zeroengine.ui.profileName
import com.fakhrads.zeroengine.ui.profileSummary
import com.fakhrads.zeroengine.ui.rememberPref
import com.fakhrads.zeroengine.ui.rememberPrefsVersion

/**
 * The rates this panel actually has, so the list never offers one the screen cannot show. Zero stays
 * first: it means the game keeps whatever Settings holds.
 */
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
        EnginePrefs.AUDIO_FLAT -> R.string.audio_flat
        else -> R.string.audio_off
    }

private val TUNING_LABELS =
    mapOf(
        Touch.UP_THRESHOLD to R.string.tune_up_threshold,
        Touch.TOLERANCE to R.string.tune_tolerance,
        Touch.AIM_SENSITIVITY to R.string.tune_aim_sensitivity,
        Touch.TAP_STABILITY to R.string.tune_tap_stability,
        Touch.EDGE_FILTER to R.string.tune_edge_filter,
    )

/** One game: its profile and touch settings. */
@Composable
fun GameScreen(pkg: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { EnginePrefs(context) }
    val registry = remember { GameRegistry(context) }
    val label = remember(pkg) { appLabel(context.packageManager, pkg) }
    // The engine applies touch changes to the running game as they are written. The version has to be
    // read, not just requested: a preference written by a choice below only reaches the screen again
    // if something the composition depends on changes, and this is that something. Without it the
    // tick mark stays where it was until the screen is left and opened again.
    val prefsVersion = rememberPrefsVersion()
    var profile by remember { mutableStateOf(registry.profile(pkg) ?: Profile.DEFAULT) }
    var resetVersion by remember { mutableIntStateOf(0) }
    var confirmReset by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }

    val rateChoices = remember(context) { refreshChoices(context) }
    // Values the controls draw from, re-read whenever the store changes
    val rateNow = remember(pkg, prefsVersion) { prefs.refreshRate(pkg).toInt() }
    val scaleNow = remember(pkg, prefsVersion) { (prefs.resolutionScale(pkg) * 100).toInt() }
    val audioNow = remember(pkg, prefsVersion) { prefs.audioPreset(pkg) }
    val touchOn = prefs.touchGameMode(pkg)
    val expertOn = prefs.isExpert(pkg)
    // What this game gets, from the same rule the engine applies, so this page never claims a
    // profile that something more specific is overriding
    val globalThermal = rememberPref { prefs.thermalMode }
    val appThermal = rememberPref(pkg) { prefs.appThermalProfile(pkg) }
    val globalKProfiles = rememberPref { prefs.kprofilesMode }
    val gameScenario = remember(pkg, prefsVersion) { prefs.gameScenario(pkg) }
    val gameKprofiles = remember(pkg, prefsVersion) { prefs.gameKprofiles(pkg) }
    val gameHud = remember(pkg, prefsVersion) { prefs.gameHud(pkg) }
    val gameDnd = remember(pkg, prefsVersion) { prefs.gameDnd(pkg) }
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
    // No limits or a per-app thermal profile decides instead of anything set for the game: its
    // thermal choices are shown, but greyed out, with the way to give the decision back
    val overridden = effective.source == ThermalPolicy.Source.OVERRIDE ||
        effective.source == ThermalPolicy.Source.APP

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
                    Icons.Default.Thermostat to stringResource(thermalLabel(effective.mode)),
                    Icons.Default.Memory to stringResource(
                        R.string.hero_chip_kprofiles, stringResource(kprofilesLabel(effective.kprofiles))
                    )
                )
            )
        }

        item {
            SettingsCard(title = stringResource(R.string.profile_title), icon = Icons.Default.Rocket) {
                ChoiceList(
                    choices = Profile.entries.map {
                        Choice(
                            value = it,
                            title = stringResource(profileName(it)),
                            summary = if (it == Profile.BATTERY) {
                                stringResource(profileSummary(it), GameModes.BATTERY_FPS)
                            } else {
                                stringResource(profileSummary(it))
                            },
                            icon = when (it) {
                                Profile.HEAVY -> Icons.Default.Whatshot
                                Profile.PERFORMANCE -> Icons.Default.Rocket
                                Profile.BALANCED -> Icons.Default.Balance
                                Profile.BATTERY -> Icons.Default.BatterySaver
                            }
                        )
                    },
                    selected = profile,
                    enabled = !overridden,
                    onSelect = {
                        registry.put(pkg, it)
                        profile = it
                    }
                )
                // Said here, where the choice is made, when something else decides instead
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
                            stringResource(R.string.game_profile_overridden_app, stringResource(thermalLabel(appThermal)))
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

        item(key = "advanced_$resetVersion") {
            SettingsCard(title = stringResource(R.string.game_advanced_title), icon = Icons.Default.Tune) {
                SectionTitle(stringResource(R.string.game_adv_scenario_title))
                ChoiceList(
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
                    ),
                    selected = gameScenario,
                    enabled = !overridden,
                    onSelect = { prefs.setGameScenario(pkg, it) }
                )
                SectionTitle(stringResource(R.string.game_adv_cpu_title))
                ChoiceList(
                    choices = listOf(Choice<String?>(null, stringResource(R.string.game_adv_follow_profile))) +
                        KPROFILES_MODES.map { Choice<String?>(it, stringResource(kprofilesLabel(it))) },
                    selected = gameKprofiles,
                    enabled = !overridden,
                    onSelect = { prefs.setGameKprofiles(pkg, it) }
                )
                SectionTitle(stringResource(R.string.overlay_hud))
                ChoiceList(
                    choices = listOf(
                        Choice(EnginePrefs.FOLLOW, stringResource(R.string.game_adv_follow_global)),
                        Choice(EnginePrefs.HUD_OFF, stringResource(R.string.overlay_hud_off)),
                        Choice(EnginePrefs.HUD_FPS, stringResource(R.string.overlay_fps_counter)),
                        Choice(EnginePrefs.HUD_MONITOR, stringResource(R.string.overlay_monitor)),
                    ),
                    selected = gameHud,
                    onSelect = { prefs.setGameHud(pkg, it) }
                )
                SectionTitle(stringResource(R.string.overlay_dnd))
                ChoiceList(
                    choices = listOf(
                        Choice(EnginePrefs.FOLLOW, stringResource(R.string.game_adv_follow_global)),
                        Choice(1, stringResource(R.string.overlay_state_on)),
                        Choice(0, stringResource(R.string.overlay_state_off)),
                    ),
                    selected = gameDnd,
                    onSelect = { prefs.setGameDnd(pkg, it) }
                )
                FooterText(stringResource(R.string.game_adv_footer))
            }
        }

        item(key = "tuning_$resetVersion") {
            SettingsCard(title = stringResource(R.string.game_tuning_title), icon = Icons.Default.Tune) {
                ChoiceList(
                    choices = rateChoices.map { hz ->
                        Choice(
                            value = hz,
                            title = if (hz == 0) stringResource(R.string.game_refresh_system)
                            else "$hz Hz",
                            summary = if (hz == 0) stringResource(R.string.game_refresh_system_summary)
                            else stringResource(R.string.game_refresh_summary)
                        )
                    },
                    selected = rateNow,
                    onSelect = { hz ->
                        // The engine applies it as soon as this game comes to the front
                        prefs.setRefreshRate(pkg, hz.toFloat())
                    }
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
                FooterText(stringResource(R.string.game_scale_summary))
            }
        }

        if (RomPlatform.gamePropsSpoof) item {
            var spoof by remember(pkg) { mutableStateOf(GameSpoof.deviceFor(context, pkg)?.id ?: "") }
            SettingsCard(title = stringResource(R.string.game_spoof_title), icon = Icons.Default.PhoneAndroid) {
                ChoiceList(
                    choices =
                        listOf(Choice("", stringResource(R.string.game_spoof_off))) +
                            GameSpoof.DEVICES.map { device ->
                                Choice(device.id, device.name, stringResource(R.string.game_spoof_soc, device.soc))
                            },
                    selected = spoof,
                    onSelect = { id ->
                        spoof = id
                        GameSpoof.setDevice(context, pkg, GameSpoof.DEVICES.firstOrNull { it.id == id })
                    }
                )
                FooterText(stringResource(R.string.game_spoof_summary))
            }
        }

        item {
            SettingsCard(title = stringResource(R.string.game_audio_title), icon = Icons.Default.VolumeUp) {
                ChoiceList(
                    choices = EnginePrefs.AUDIO_PRESETS.map { preset ->
                        Choice(value = preset, title = stringResource(audioLabel(preset)))
                    },
                    selected = audioNow,
                    onSelect = { prefs.setAudioPreset(pkg, it) }
                )
                val replayOn = rememberPref { prefs.replayBuffer }
                SettingSwitch(
                    title = stringResource(R.string.game_replay_title),
                    subtitle = stringResource(R.string.game_replay_summary),
                    checked = replayOn,
                    onCheckedChange = { prefs.replayBuffer = it }
                )
            }
        }

        item(key = "touch_$resetVersion") {
            SettingsCard(title = stringResource(R.string.touch_category_title), icon = Icons.Default.TouchApp) {
                SettingSwitch(
                    title = stringResource(R.string.touch_game_mode_title),
                    subtitle = stringResource(R.string.touch_game_mode_summary),
                    checked = touchOn,
                    onCheckedChange = { prefs.setTouchGameMode(pkg, it) }
                )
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
            }
        }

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
    if (confirmRemove) {
        ConfirmDialog(
            title = stringResource(R.string.remove_game_title),
            message = stringResource(R.string.remove_game_message),
            icon = Icons.Default.Delete,
            confirmLabel = stringResource(R.string.remove_game_confirm),
            onConfirm = {
                confirmRemove = false
                registry.remove(pkg)
                onBack()
            },
            onDismiss = { confirmRemove = false }
        )
    }
}
