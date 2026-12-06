/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.charging

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.ElectricBolt
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Power
import androidx.compose.material.icons.filled.PowerOff
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.advisor.Advisor
import com.fakhrads.zeroengine.advisor.AdvisorWords
import com.fakhrads.zeroengine.advisor.Kind
import com.fakhrads.zeroengine.advisor.SessionFacts
import com.fakhrads.zeroengine.ui.components.Choice
import com.fakhrads.zeroengine.ui.components.ChoiceList
import com.fakhrads.zeroengine.ui.components.FooterText
import com.fakhrads.zeroengine.ui.components.HeroCard
import com.fakhrads.zeroengine.ui.components.HeroStat
import com.fakhrads.zeroengine.ui.components.SettingSlider
import com.fakhrads.zeroengine.ui.components.SettingsCard
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale

private const val READING_INTERVAL_MS = 2000L

// Off is a choice of its own next to the two modes, which are the values BypassCharging stores
private const val MODE_OFF = -1

// The USB node is in tenths of a degree, the board node in thousandths
private const val USB_TEMP = "/sys/class/power_supply/usb/temp"
private const val BOARD_TEMP = "/sys/devices/virtual/thermal/thermal_message/board_sensor_temp"

/** A live reading of the battery and the charger. */
data class ChargingReading(
    val charging: Boolean = false,
    val volts: Double = 0.0,
    val amps: Double = 0.0,
    val batteryTemp: Double = Double.NaN,
    val usbTemp: Double = Double.NaN,
    val boardTemp: Double = Double.NaN
) {
    val watts get() = volts * amps
}

private fun read(context: Context): ChargingReading {
    val battery: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
    val tempTenths = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
    val microAmps = context.getSystemService(BatteryManager::class.java)
        ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0
    return ChargingReading(
        charging = status == BatteryManager.BATTERY_STATUS_CHARGING,
        volts = (battery?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0) / 1e3,
        // The sign of current_now differs between drivers
        amps = if (microAmps == Int.MIN_VALUE) 0.0 else Math.abs(microAmps) / 1e6,
        batteryTemp = if (tempTenths > 0) tempTenths / 10.0 else Double.NaN,
        usbTemp = readTemp(USB_TEMP, 10.0),
        boardTemp = readTemp(BOARD_TEMP, 1000.0)
    )
}

/** A temperature from a sysfs node, in degrees; NaN if the node cannot be read. */
private fun readTemp(path: String, divisor: Double): Double =
    try {
        File(path).readText().trim().toInt() / divisor
    } catch (e: Exception) {
        Double.NaN
    }

/** The charging page's state, refreshed while it is on screen, and its actions. */
class ChargingUi(
    val state: ChargingState?,
    val reading: ChargingReading,
    val error: String?,
    val act: (ChargingControl.() -> String?) -> Unit,
    val dismissError: () -> Unit
)

@Composable
fun rememberChargingUi(control: ChargingControl): ChargingUi {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<ChargingState?>(null) }
    var reading by remember { mutableStateOf(ChargingReading()) }
    var error by remember { mutableStateOf<String?>(null) }
    // One change at a time, in order: a slider drag sends several and the last one must win
    val changes = remember { Mutex() }
    LaunchedEffect(owner, control) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val (s, r) = withContext(Dispatchers.IO) { control.state() to read(context) }
                state = s
                reading = r
                delay(READING_INTERVAL_MS)
            }
        }
    }
    return ChargingUi(
        state = state,
        reading = reading,
        error = error,
        act = { block ->
            scope.launch {
                val (failure, s) = changes.withLock {
                    withContext(Dispatchers.IO) { control.block() to control.state() }
                }
                state = s
                if (failure != null) error = failure
            }
        },
        dismissError = { error = null }
    )
}

@Composable
private fun temp(celsius: Double) =
    if (celsius > 0 && celsius < 150) stringResource(R.string.charging_hero_temp, celsius)
    else stringResource(R.string.charging_hero_temp_unknown)

/**
 * The charging page: live hero, the charging mode (off, smart or bypass) and fast charging.
 * [notInstalled] is the title and text shown when the app that does the work is missing.
 */
fun LazyListScope.chargingItems(ui: ChargingUi, notInstalled: Pair<String, String>? = null) {
    val state = ui.state
    item(key = "charging_hero") { ChargingHero(ui) }
    item(key = "charging_advice") { ChargingAdvice(ui.reading) }
    if (state == null) return
    if (!state.installed) {
        if (notInstalled != null) {
            item(key = "charging_missing") {
                SettingsCard(title = notInstalled.first, icon = Icons.Default.Error) {
                    FooterText(notInstalled.second)
                }
            }
        }
        return
    }

    item(key = "charging_speed") {
        val adaptiveSummary = when {
            !state.limitSupported -> stringResource(R.string.charging_limit_not_supported)
            state.adaptivePaused -> stringResource(R.string.charging_fast_adaptive_cooling)
            state.adaptiveLimitMa > 0 -> {
                val approxWatts = (state.adaptiveLimitMa * 42) / 10000
                stringResource(R.string.charging_fast_adaptive_limiting, approxWatts)
            }
            else -> stringResource(R.string.charging_fast_adaptive_summary)
        }
        SettingsCard(title = stringResource(R.string.charging_category_fast_charging), icon = Icons.Default.Speed) {
            ChoiceList(
                choices = listOf(
                    Choice(
                        ChargingState.FAST_MODE_ADAPTIVE,
                        stringResource(R.string.charging_fast_adaptive_title),
                        adaptiveSummary,
                        Icons.Default.AcUnit
                    ),
                    Choice(
                        ChargingState.FAST_MODE_LIMIT,
                        stringResource(R.string.charging_limit_on_title),
                        if (state.limitSupported) {
                            stringResource(R.string.charging_limit_on_summary, state.watts)
                        } else {
                            stringResource(R.string.charging_limit_not_supported)
                        },
                        Icons.Default.Bolt
                    ),
                    Choice(
                        ChargingState.FAST_MODE_FULL,
                        stringResource(R.string.charging_fast_full_title),
                        stringResource(R.string.charging_fast_full_summary),
                        Icons.Default.ElectricBolt
                    ),
                ),
                selected = state.fastChargeMode,
                enabled = state.limitSupported,
                onSelect = { mode -> ui.act { setFastChargeMode(mode, state.watts) } }
            )
            AnimatedVisibility(visible = state.fastChargeMode == ChargingState.FAST_MODE_LIMIT) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    WattPresetRow(
                        current = state.watts,
                        min = state.minWatts,
                        max = state.maxWatts,
                        enabled = state.limitSupported,
                        onSelect = { watts -> ui.act { setFastChargeMode(ChargingState.FAST_MODE_LIMIT, watts) } }
                    )
                    SettingSlider(
                        title = stringResource(R.string.charging_limit_watts_title),
                        value = state.watts,
                        min = state.minWatts,
                        max = state.maxWatts,
                        step = state.stepWatts,
                        enabled = state.limitSupported,
                        valueLabel = { "$it W" },
                        onValueChange = { watts -> ui.act { setFastChargeMode(ChargingState.FAST_MODE_LIMIT, watts) } }
                    )
                }
            }
        }
    }

    item(key = "charging_mode") {
        val selectedBypass = if (state.active) state.mode else MODE_OFF
        SettingsCard(title = stringResource(R.string.charging_category_bypass_mode), icon = Icons.Default.Tune) {
            ChoiceList(
                choices = listOf(
                    Choice(
                        MODE_OFF,
                        stringResource(R.string.charging_mode_off),
                        stringResource(R.string.charging_summary_off),
                        Icons.Default.PowerOff
                    ),
                    Choice(
                        ChargingState.MODE_SMART,
                        stringResource(R.string.charging_mode_smart),
                        stringResource(R.string.charging_summary_smart, state.smartLimit, state.smartLimit - 3),
                        Icons.Default.BatteryChargingFull
                    ),
                    Choice(
                        ChargingState.MODE_BYPASS,
                        stringResource(R.string.charging_mode_bypass),
                        stringResource(R.string.charging_summary_bypass),
                        Icons.Default.Power
                    ),
                ),
                selected = selectedBypass,
                enabled = state.supported,
                onSelect = { mode ->
                    ui.act {
                        if (mode == MODE_OFF) {
                            setBypass(false)
                        } else {
                            // The mode is stored first, so switching on applies it once; while
                            // on, setMode re-applies and the switch call finds nothing to do
                            setMode(mode) ?: setBypass(true)
                        }
                    }
                }
            )
            AnimatedVisibility(visible = selectedBypass == ChargingState.MODE_SMART) {
                SettingSlider(
                    title = stringResource(R.string.charging_smart_limit_title),
                    value = state.smartLimit,
                    min = state.minSmartLimit,
                    max = state.maxSmartLimit,
                    step = state.stepSmartLimit,
                    enabled = state.supported,
                    valueLabel = { "$it%" },
                    onValueChange = { limit -> ui.act { setSmartLimit(limit) } }
                )
            }
        }
    }

    item(key = "charging_footer") { FooterText(stringResource(R.string.charging_footer)) }
}

/** One line about the charge in progress, and what to do if the battery is hot (see Rulebook). */
@Composable
private fun ChargingAdvice(reading: ChargingReading) {
    if (!reading.charging || reading.watts <= 0.1) return
    val context = LocalContext.current
    val watts = Math.round(reading.watts).toInt()
    val batteryC = reading.batteryTemp.takeIf { !it.isNaN() }?.toFloat()
    val text =
        remember(watts, batteryC?.let { SessionFacts.one(it) }) {
            Advisor(AdvisorWords(context))
                .summarize(SessionFacts(Kind.CHARGING, chargeWatts = watts, batteryC = batteryC))
                .text
        }
    FooterText(text)
}

@Composable
private fun ChargingHero(ui: ChargingUi) {
    val state = ui.state
    val reading = ui.reading
    val active = state?.active == true
    // The battery is taking power: before the limit is reached this is true while active too
    val charging = reading.charging && reading.watts > 0.1
    val bypass = state?.mode == ChargingState.MODE_BYPASS
    val limit = state?.activeLimit ?: 0
    val title: String
    val subtitle: String
    when {
        active && charging -> {
            title = stringResource(R.string.charging_hero_charging_title, reading.watts)
            subtitle = stringResource(
                if (bypass) R.string.charging_subtitle_bypass_from else R.string.charging_subtitle_smart_on, limit
            )
        }
        active -> {
            title = stringResource(R.string.charging_tile_label)
            // Held at the limit the charger runs the phone; what the battery still gives shows
            // when the charger is not enough
            subtitle = stringResource(
                R.string.charging_hero_battery_power,
                stringResource(
                    if (bypass) R.string.charging_subtitle_bypass_on else R.string.charging_subtitle_smart_on, limit
                ),
                String.format(Locale.getDefault(), "%.1f", if (reading.watts > 0.05) -reading.watts else 0.0)
            )
        }
        charging -> {
            title = stringResource(R.string.charging_hero_charging_title, reading.watts)
            subtitle = stringResource(R.string.charging_hero_charging_detail, reading.volts, reading.amps)
        }
        else -> {
            title = stringResource(R.string.charging_title)
            subtitle = stringResource(
                if (state != null && state.installed && !state.supported) R.string.charging_not_supported
                else R.string.charging_reading_idle
            )
        }
    }
    val modeLabel = when {
        state == null || !state.installed -> null
        active -> stringResource(if (bypass) R.string.charging_mode_bypass else R.string.charging_mode_smart)
        state.fastChargeMode == ChargingState.FAST_MODE_ADAPTIVE ->
            stringResource(R.string.charging_fast_adaptive_chip)
        state.fastChargeMode == ChargingState.FAST_MODE_LIMIT -> "${state.watts} W"
        else -> stringResource(R.string.charging_fast_full_chip)
    }
    HeroCard(
        title = title,
        subtitle = subtitle,
        icon = if (active) Icons.Default.Power else if (charging) Icons.Default.BatteryChargingFull
        else Icons.Default.PowerOff,
        active = active || charging,
        stats = listOf(
            HeroStat(stringResource(R.string.charging_hero_stat_battery), temp(reading.batteryTemp)),
            HeroStat(stringResource(R.string.charging_hero_stat_usb), temp(reading.usbTemp)),
            HeroStat(stringResource(R.string.charging_hero_stat_board), temp(reading.boardTemp)),
        ),
        chips = listOfNotNull(
            modeLabel?.let {
                (if (state?.fastChargeMode == ChargingState.FAST_MODE_ADAPTIVE && !active) Icons.Default.AcUnit else Icons.Default.Bolt) to it
            },
            when {
                state?.adaptivePaused == true -> Icons.Default.Thermostat to stringResource(R.string.charging_fast_adaptive_paused_chip)
                state?.tempPaused == true -> Icons.Default.Thermostat to stringResource(R.string.charging_temp_paused)
                else -> null
            }
        ),
        // The mode list below turns it on and off
        checked = null
    )
}

@Composable
private fun WattPresetRow(
    current: Int,
    min: Int,
    max: Int,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
) {
    val presets = listOf(15, 30, 45, 60).filter { it in min..max }
    if (presets.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        presets.forEach { watts ->
            val selected = current == watts
            Surface(
                onClick = { onSelect(watts) },
                enabled = enabled,
                shape = CircleShape,
                color = if (selected) colors.primary else colors.surfaceContainerHighest,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = "$watts W",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) colors.onPrimary else colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        }
    }
}

/** Shows why the last change failed, with a button to copy it into a report. */
@Composable
fun ChargingErrorDialog(ui: ChargingUi) {
    val error = ui.error ?: return
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = ui.dismissError,
        icon = { Icon(Icons.Default.Error, contentDescription = null) },
        title = { Text(stringResource(R.string.charging_toggle_failed)) },
        text = { Text(error, style = MaterialTheme.typography.bodySmall) },
        confirmButton = {
            TextButton(onClick = ui.dismissError) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = {
            TextButton(onClick = {
                context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("charging", error))
                ui.dismissError()
            }) { Text(stringResource(android.R.string.copy)) }
        },
        shape = MaterialTheme.shapes.extraLarge
    )
}
