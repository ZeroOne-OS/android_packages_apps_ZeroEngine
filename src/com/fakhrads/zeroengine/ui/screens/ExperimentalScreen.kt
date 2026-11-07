/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.screens

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.unit.dp
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.tuning.Experimental
import com.fakhrads.zeroengine.ui.components.Choice
import com.fakhrads.zeroengine.ui.components.ChoiceList
import com.fakhrads.zeroengine.ui.components.FooterText
import com.fakhrads.zeroengine.ui.components.SettingSwitch
import com.fakhrads.zeroengine.ui.components.SettingsCard
import com.fakhrads.zeroengine.ui.components.SubScaffold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The GPU's own power management, for measuring rather than for keeping: holding the clock, the bus
 * or the rail open, or making the GPU nap later, all cost heat and drain, and every one of them is
 * released when the screen closes.
 *
 * An undervolt is not on this screen and cannot be: the voltage comes from the RPMh corner that each
 * power level carries in dtbo, so changing it is a build and a flash. The footer says that in the
 * words a user needs, because the alternative is a switch that would quietly do nothing.
 */
@Composable
fun ExperimentalScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var round by remember { mutableIntStateOf(0) }
    var held by remember { mutableStateOf<Set<Experimental.Hold>>(emptySet()) }
    var idle by remember { mutableStateOf<Int?>(null) }
    var driverState by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    val holds = remember { Experimental.holds() }
    val refused = stringResource(R.string.experimental_failed)

    LaunchedEffect(round) {
        withContext(Dispatchers.IO) {
            val now = Experimental.holds().filter { Experimental.isHeld(it) }.toSet()
            val timer = Experimental.idleTimer()
            val state = Experimental.state()
            withContext(Dispatchers.Main) {
                held = now
                idle = timer
                driverState = state
            }
        }
    }

    // A hold nobody is watching any more is just heat, so none of them outlives this screen
    DisposableEffect(Unit) {
        onDispose { Experimental.releaseAll() }
    }

    SubScaffold(title = stringResource(R.string.experimental_title), onBack = onBack) {
        item(key = "holds") {
            SettingsCard(
                title = stringResource(R.string.experimental_holds_title),
                icon = Icons.Default.Bolt
            ) {
                if (holds.isEmpty()) {
                    Text(
                        text = stringResource(R.string.experimental_holds_unavailable),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        for (hold in holds) {
                            SettingSwitch(
                                title = holdTitle(hold),
                                subtitle = holdSummary(hold),
                                checked = hold in held,
                                icon = holdIcon(hold),
                                onCheckedChange = { on ->
                                    scope.launch {
                                        val ok = withContext(Dispatchers.IO) {
                                            Experimental.setHeld(hold, on)
                                        }
                                        if (ok) {
                                            held = if (on) held + hold else held - hold
                                        } else {
                                            Toast.makeText(context, refused, Toast.LENGTH_SHORT)
                                                .show()
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }

        if (idle != null) {
            item(key = "idle") {
                SettingsCard(
                    title = stringResource(R.string.experimental_idle_title),
                    icon = Icons.Default.Speed
                ) {
                    ChoiceList(
                        choices = IDLE_CHOICES.map { ms ->
                            Choice(
                                value = ms,
                                title = if (ms == 0) stringResource(R.string.experimental_idle_driver)
                                else stringResource(R.string.experimental_idle_ms, ms),
                                summary = if (ms == 0) {
                                    stringResource(R.string.experimental_idle_driver_summary)
                                } else {
                                    null
                                }
                            )
                        },
                        selected = idle ?: 0,
                        onSelect = { ms ->
                            scope.launch {
                                val ok = withContext(Dispatchers.IO) {
                                    Experimental.setIdleTimer(ms)
                                }
                                if (ok) idle = ms
                                else Toast.makeText(context, refused, Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                }
            }
        }

        if (driverState.isNotEmpty()) {
            item(key = "state") {
                SettingsCard(
                    title = stringResource(R.string.experimental_state_title),
                    icon = Icons.Default.Memory
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((name, value) in driverState) {
                            Text(
                                text = "$name = $value",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        item(key = "footer") {
            FooterText(stringResource(R.string.experimental_footer))
            // Says what this page cannot do, and where that work actually lives
            FooterText(stringResource(R.string.experimental_undervolt_footer))
        }
    }
}

private val IDLE_CHOICES = listOf(0, 50, 100, 200, 500)

@Composable
private fun holdTitle(hold: Experimental.Hold): String = stringResource(
    when (hold) {
        Experimental.Hold.CLOCK -> R.string.experimental_hold_clock
        Experimental.Hold.BUS -> R.string.experimental_hold_bus
        Experimental.Hold.RAIL -> R.string.experimental_hold_rail
        Experimental.Hold.NO_NAP -> R.string.experimental_hold_nap
    }
)

@Composable
private fun holdSummary(hold: Experimental.Hold): String = stringResource(
    when (hold) {
        Experimental.Hold.CLOCK -> R.string.experimental_hold_clock_summary
        Experimental.Hold.BUS -> R.string.experimental_hold_bus_summary
        Experimental.Hold.RAIL -> R.string.experimental_hold_rail_summary
        Experimental.Hold.NO_NAP -> R.string.experimental_hold_nap_summary
    }
)

private fun holdIcon(hold: Experimental.Hold) = when (hold) {
    Experimental.Hold.CLOCK -> Icons.Default.Speed
    Experimental.Hold.BUS -> Icons.Default.Science
    Experimental.Hold.RAIL -> Icons.Default.Bolt
    Experimental.Hold.NO_NAP -> Icons.Default.Memory
}
