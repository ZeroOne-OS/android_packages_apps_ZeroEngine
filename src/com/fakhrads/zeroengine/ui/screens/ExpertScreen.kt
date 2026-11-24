/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.screens

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.monitor.SystemMonitor
import com.fakhrads.zeroengine.tuning.KernelTweaks
import com.fakhrads.zeroengine.tuning.KernelTweaks.Group
import com.fakhrads.zeroengine.tuning.KernelTweaks.Kind
import com.fakhrads.zeroengine.tuning.KernelTweaks.Knob
import com.fakhrads.zeroengine.ui.components.Choice
import com.fakhrads.zeroengine.ui.components.ChoiceList
import com.fakhrads.zeroengine.ui.components.ConfirmDialog
import com.fakhrads.zeroengine.ui.components.FooterText
import com.fakhrads.zeroengine.ui.components.NavRow
import com.fakhrads.zeroengine.ui.components.SettingSwitch
import com.fakhrads.zeroengine.ui.components.SettingsCard
import com.fakhrads.zeroengine.ui.components.SubScaffold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Seconds a new CPU or GPU frequency limit waits to be kept before it is undone. */
private const val KEEP_SECONDS = 15
private val TIMED_KINDS = setOf(Kind.MIN_FREQ, Kind.MAX_FREQ)

/** What the kernel has now and what Expert mode chose, read off the main thread. */
private data class KnobState(val knob: Knob, val current: String?, val chosen: String?, val writable: Boolean)

/** CPU, GPU, storage and network knobs of the kernel; see KernelTweaks. */
@Composable
fun ExpertScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var round by remember { mutableIntStateOf(0) }
    var states by remember { mutableStateOf<List<KnobState>>(emptyList()) }
    var applyAtBoot by remember { mutableStateOf(KernelTweaks.applyAtBoot(context)) }
    var guardTripped by remember { mutableStateOf(KernelTweaks.guardTripped(context)) }
    var fullRange by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf<KnobState?>(null) }
    // A pinning governor waiting for its warning to be accepted
    var pinning by remember { mutableStateOf<Pair<Knob, String>?>(null) }
    var info by remember { mutableStateOf<Pair<Kind, List<String>>?>(null) }
    var confirmFullRange by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    // A new CPU or GPU limit waiting to be kept: the knob and what it had before
    var keeping by remember { mutableStateOf<Pair<Knob, String?>?>(null) }
    var keepSeconds by remember { mutableIntStateOf(KEEP_SECONDS) }
    val failed = stringResource(R.string.expert_failed)

    LaunchedEffect(round) {
        withContext(Dispatchers.IO) {
            val read = KernelTweaks.knobs().map {
                val chosen = KernelTweaks.chosen(context, it)
                // A knob without a node is what ZeroEngine holds
                val current = if (it.readable) it.current() else chosen ?: it.reset
                KnobState(it, current, chosen, it.writable())
            }
            val full = KernelTweaks.fullRange(context)
            withContext(Dispatchers.Main) {
                states = read
                fullRange = full
            }
        }
    }

    fun apply(knob: Knob, value: String) {
        val previous = states.firstOrNull { it.knob.key == knob.key }?.chosen
        scope.launch {
            val ok = withContext(Dispatchers.IO) { KernelTweaks.set(context, knob, value) }
            if (!ok) Toast.makeText(context, failed, Toast.LENGTH_SHORT).show()
            // A frequency limit can leave the phone too slow to reach this screen again: it goes
            // back by itself unless it is kept
            if (ok && knob.kind in TIMED_KINDS) {
                keepSeconds = KEEP_SECONDS
                keeping = knob to previous
            }
            round++
        }
    }

    fun undo(knob: Knob, previous: String?) {
        keeping = null
        scope.launch {
            withContext(Dispatchers.IO) { KernelTweaks.revert(context, knob, previous) }
            round++
        }
    }

    LaunchedEffect(keeping) {
        val pending = keeping ?: return@LaunchedEffect
        while (keepSeconds > 0) {
            delay(1000)
            keepSeconds--
        }
        if (keeping === pending) undo(pending.first, pending.second)
    }

    SubScaffold(title = stringResource(R.string.expert_title), onBack = onBack) {
        if (guardTripped) item {
            // The boot guard turned apply at boot off by itself; say so once, instead of a switch
            // that is just off the next time the screen opens
            SettingsCard(title = stringResource(R.string.expert_guard_title), icon = Icons.Default.Warning) {
                FooterText(stringResource(R.string.expert_guard_message))
                TextButton(
                    onClick = {
                        KernelTweaks.clearGuardTripped(context)
                        guardTripped = false
                    }
                ) {
                    Text(stringResource(R.string.expert_guard_ok))
                }
            }
        }
        item {
            // A row, not the hero: writing kernel values on every boot is the riskiest choice here
            SettingsCard(title = stringResource(R.string.expert_apply_boot_title), icon = Icons.Default.Science) {
                SettingSwitch(
                    title = stringResource(R.string.expert_apply_boot_title),
                    subtitle = stringResource(
                        if (applyAtBoot) R.string.expert_apply_boot_on else R.string.expert_apply_boot_off
                    ),
                    checked = applyAtBoot,
                    onCheckedChange = {
                        applyAtBoot = it
                        KernelTweaks.setApplyAtBoot(context, it)
                        if (it) {
                            KernelTweaks.clearGuardTripped(context)
                            guardTripped = false
                        }
                    }
                )
            }
        }
        item {
            SettingsCard(title = stringResource(R.string.expert_full_range_title), icon = Icons.Default.Warning) {
                SettingSwitch(
                    title = stringResource(R.string.expert_full_range_title),
                    subtitle = stringResource(
                        if (fullRange) R.string.expert_full_range_on else R.string.expert_full_range_off
                    ),
                    checked = fullRange,
                    // Turning it on opens a warning first, and the switch must not show it on yet
                    optimistic = false,
                    onCheckedChange = {
                        if (it) {
                            confirmFullRange = true
                        } else {
                            scope.launch {
                                withContext(Dispatchers.IO) { KernelTweaks.setFullRange(context, false) }
                                round++
                            }
                        }
                    }
                )
            }
        }
        Group.entries.forEach { group ->
            val inGroup = states.filter { it.knob.group == group }
            if (inGroup.isEmpty()) return@forEach
            // One card per CPU cluster, one for each other group
            inGroup.groupBy { it.knob.cpus }.forEach { (cpus, cardStates) ->
                item {
                    SettingsCard(title = groupTitle(group, cpus), icon = groupIcon(group)) {
                        cardStates.forEach { state ->
                            NavRow(
                                title = kindTitle(state.knob.kind),
                                summary = summary(state),
                                onClick = { if (state.writable) picking = state }
                            )
                        }
                    }
                }
            }
        }
        item {
            NavRow(
                title = stringResource(R.string.expert_reset),
                summary = stringResource(R.string.expert_reset_summary),
                icon = Icons.Default.RestartAlt,
                onClick = { confirmReset = true }
            )
        }
        item { FooterText(stringResource(R.string.expert_footer)) }
    }

    picking?.let { state ->
        val selected = state.chosen ?: state.current.orEmpty()
        val choices = KernelTweaks.choices(context, state.knob, states.map { it.knob })
        val explained = state.knob.kind in EXPLAINED
        AlertDialog(
            onDismissRequest = { picking = null },
            title = { Text(kindTitle(state.knob.kind)) },
            text = {
                Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                    ChoiceList(
                        choices = choices.map {
                            Choice(it, choiceTitle(state.knob.kind, valueLabel(state.knob, it)), choiceNote(state.knob, it))
                        },
                        selected = selected,
                        onSelect = { value ->
                            picking = null
                            if (state.knob.isPinning(value)) pinning = state.knob to value
                            else apply(state.knob, value)
                        }
                    )
                }
            },
            dismissButton = if (explained) {
                {
                    TextButton(onClick = { info = state.knob.kind to state.knob.choices }) {
                        Icon(Icons.Default.Info, contentDescription = null)
                        Text(stringResource(R.string.expert_info_button))
                    }
                }
            } else null,
            confirmButton = {
                TextButton(onClick = { picking = null }) { Text(stringResource(android.R.string.cancel)) }
            }
        )
    }

    info?.let { (kind, names) ->
        AlertDialog(
            onDismissRequest = { info = null },
            icon = { Icon(Icons.Default.Info, contentDescription = null) },
            title = { Text(kindTitle(kind)) },
            text = {
                Column(
                    Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    names.forEach { name ->
                        Column {
                            Text(
                                choiceTitle(kind, name),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                infoText(kind, name)?.let { stringResource(it) }
                                    ?: stringResource(R.string.expert_info_unknown),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { info = null }) { Text(stringResource(android.R.string.ok)) }
            }
        )
    }

    pinning?.let { (knob, value) ->
        ConfirmDialog(
            title = stringResource(R.string.expert_pinning_title, value),
            message = stringResource(
                R.string.expert_pinning_message,
                infoText(knob.kind, value)?.let { stringResource(it) }.orEmpty()
            ),
            icon = Icons.Default.Warning,
            confirmLabel = stringResource(R.string.expert_pinning_confirm),
            onConfirm = {
                pinning = null
                apply(knob, value)
            },
            onDismiss = { pinning = null }
        )
    }

    keeping?.let { (knob, previous) ->
        AlertDialog(
            onDismissRequest = {},
            icon = { Icon(Icons.Default.Warning, contentDescription = null) },
            title = { Text(stringResource(R.string.expert_keep_title)) },
            text = { Text(stringResource(R.string.expert_keep_message, keepSeconds)) },
            confirmButton = {
                TextButton(onClick = { keeping = null }) { Text(stringResource(R.string.expert_keep)) }
            },
            dismissButton = {
                TextButton(onClick = { undo(knob, previous) }) { Text(stringResource(R.string.expert_keep_undo)) }
            },
        )
    }

    if (confirmFullRange) {
        ConfirmDialog(
            title = stringResource(R.string.expert_full_range_warning_title),
            message = stringResource(R.string.expert_full_range_warning),
            icon = Icons.Default.Warning,
            confirmLabel = stringResource(R.string.expert_full_range_confirm),
            onConfirm = {
                confirmFullRange = false
                scope.launch {
                    withContext(Dispatchers.IO) { KernelTweaks.setFullRange(context, true) }
                    round++
                }
            },
            onDismiss = { confirmFullRange = false }
        )
    }

    if (confirmReset) {
        ConfirmDialog(
            title = stringResource(R.string.expert_reset),
            message = stringResource(R.string.expert_reset_message),
            icon = Icons.Default.RestartAlt,
            confirmLabel = stringResource(R.string.expert_reset_confirm),
            onConfirm = {
                confirmReset = false
                scope.launch {
                    withContext(Dispatchers.IO) { KernelTweaks.resetAll(context) }
                    round++
                }
            },
            onDismiss = { confirmReset = false }
        )
    }
}

/** Sched boost values are numbers and bbr runs BBRv3; everything else shows the kernel's own name. */
@Composable
private fun choiceTitle(kind: Kind, label: String): String =
    when {
        kind == Kind.SCHED_BOOST -> when (label) {
            "0" -> stringResource(R.string.expert_sched_boost_off)
            "1" -> stringResource(R.string.expert_sched_boost_full)
            else -> label
        }
        kind == Kind.TCP && label == "bbr" -> "BBRv3"
        else -> label
    }

// Kinds whose choices have an explanation
private val EXPLAINED = setOf(Kind.GOVERNOR, Kind.SCHED_BOOST, Kind.SCHEDULER, Kind.TCP)

/** A warning under a choice: a pinning governor, or a value only Full range allows. */
@Composable
private fun choiceNote(knob: Knob, value: String): String? =
    when {
        knob.isPinning(value) -> stringResource(R.string.expert_note_pinning)
        knob.kind == Kind.SCHED_BOOST && value == "1" -> stringResource(R.string.expert_note_sched_boost)
        !knob.isSafe(value) -> stringResource(R.string.expert_note_unsafe)
        else -> null
    }

/** The full explanation of a governor, sched boost, I/O scheduler or TCP algorithm. */
private fun infoText(kind: Kind, name: String): Int? =
    if (kind == Kind.SCHED_BOOST) {
        if (name == "1") R.string.info_sched_boost_full else R.string.info_sched_boost_off
    } else when (name) {
        "walt" -> R.string.info_walt
        "schedutil" -> R.string.info_schedutil
        "conservative" -> R.string.info_conservative
        "ondemand" -> R.string.info_ondemand
        "performance" -> R.string.info_performance
        "powersave" -> R.string.info_powersave
        "userspace" -> R.string.info_userspace
        "msm-adreno-tz" -> R.string.info_msm_adreno_tz
        "simple_ondemand" -> R.string.info_simple_ondemand
        "mq-deadline" -> R.string.info_mq_deadline
        "kyber" -> R.string.info_kyber
        "bfq" -> R.string.info_bfq
        "none" -> R.string.info_none
        "cubic" -> R.string.info_cubic
        "bbr" -> R.string.info_bbr
        "reno" -> R.string.info_reno
        else -> null
    }

@Composable
private fun summary(state: KnobState): String {
    if (!state.writable) return stringResource(R.string.expert_locked)
    val now = state.current?.let { choiceTitle(state.knob.kind, valueLabel(state.knob, it)) } ?: "-"
    return state.chosen?.let {
        stringResource(R.string.expert_set, choiceTitle(state.knob.kind, valueLabel(state.knob, it)), now)
    }
        ?: stringResource(R.string.expert_kernel, now)
}

/** CPU frequencies are in kHz, the GPU's (devfreq) in Hz, read-ahead in KB. */
private fun valueLabel(knob: Knob, value: String): String =
    when {
        knob.kind == Kind.READ_AHEAD -> "$value KB"
        knob.kind != Kind.MIN_FREQ && knob.kind != Kind.MAX_FREQ -> value
        knob.group == Group.GPU -> SystemMonitor.formatHz(value.toLongOrNull(), value)
        else -> SystemMonitor.formatKhz(value.toIntOrNull(), value)
    }

@Composable
private fun groupTitle(group: Group, cpus: String?): String =
    when (group) {
        Group.CPU -> stringResource(R.string.expert_cpu, cpus.orEmpty())
        Group.SCHEDULER -> stringResource(R.string.expert_scheduler)
        Group.GPU -> stringResource(R.string.expert_gpu)
        Group.STORAGE -> stringResource(R.string.expert_storage)
        Group.NETWORK -> stringResource(R.string.expert_network)
    }

private fun groupIcon(group: Group) =
    when (group) {
        Group.CPU -> Icons.Default.Memory
        Group.SCHEDULER -> Icons.Default.Bolt
        Group.GPU -> Icons.Default.Videocam
        Group.STORAGE -> Icons.Default.SdStorage
        Group.NETWORK -> Icons.Default.NetworkCheck
    }

@Composable
private fun kindTitle(kind: Kind): String =
    stringResource(
        when (kind) {
            Kind.GOVERNOR -> R.string.expert_governor
            Kind.MIN_FREQ -> R.string.expert_min_freq
            Kind.MAX_FREQ -> R.string.expert_max_freq
            Kind.SCHED_BOOST -> R.string.expert_sched_boost
            Kind.SCHEDULER -> R.string.expert_io_scheduler
            Kind.READ_AHEAD -> R.string.expert_read_ahead
            Kind.TCP -> R.string.expert_tcp
        }
    )
