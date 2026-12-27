/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.screens

import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Monitor
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.advisor.AdvisorWords
import com.fakhrads.zeroengine.advisor.AiSummary
import com.fakhrads.zeroengine.advisor.DeviceAdvisor
import com.fakhrads.zeroengine.advisor.DeviceDiagnosis
import com.fakhrads.zeroengine.advisor.DeviceFacts
import com.fakhrads.zeroengine.advisor.DeviceIssue
import com.fakhrads.zeroengine.advisor.DeviceStatus
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.monitor.SystemMonitor
import com.fakhrads.zeroengine.session.SessionReportActivity
import com.fakhrads.zeroengine.ui.Routes
import com.fakhrads.zeroengine.ui.TabNav
import com.fakhrads.zeroengine.ui.components.FooterText
import com.fakhrads.zeroengine.ui.components.Haptic
import com.fakhrads.zeroengine.ui.components.NavRow
import com.fakhrads.zeroengine.ui.components.SereneOrbButton
import com.fakhrads.zeroengine.ui.components.SettingsCard
import com.fakhrads.zeroengine.ui.components.TabScaffold
import com.fakhrads.zeroengine.ui.components.rememberHaptic
import com.fakhrads.zeroengine.ui.rememberPrefsVersion
import com.fakhrads.zeroengine.ui.theme.SereneTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.zeroone.support.expressive.FieldStatement
import org.zeroone.support.expressive.FieldTone
import org.zeroone.support.expressive.LocalField
import org.zeroone.support.expressive.ZeroOneChip
import org.zeroone.support.expressive.rememberFieldColors

/**
 * The AI tab: live device health analyzer that inspects temperatures, CPU/GPU load,
 * scaling_max_freq throttling, RAM pressure, and charging power to explain why the phone feels
 * hot, laggy, or normal—with actionable advice and optional on-device LiteRT-LM rewording.
 */
@Composable
fun DeviceAiScreen(tabs: TabNav, open: (String) -> Unit) {
    val context = LocalContext.current
    val prefs = remember { EnginePrefs(context) }
    val monitor = remember { SystemMonitor(context) }
    val haptic = rememberHaptic()
    rememberPrefsVersion()

    val aiModelReady = remember(prefs.aiSummary, prefs.aiModelId, prefs.aiModelSize) {
        AiSummary.modelFile(context, prefs) != null
    }
    var scanTrigger by remember { mutableIntStateOf(0) }
    var scanning by remember { mutableStateOf(true) }
    var aiThinking by remember { mutableStateOf(false) }
    var facts by remember { mutableStateOf<DeviceFacts?>(null) }
    var diagnosis by remember { mutableStateOf<DeviceDiagnosis?>(null) }

    val aiSession = remember(aiModelReady) {
        if (aiModelReady) AiSummary.open(context, prefs, AdvisorWords(context)) else null
    }
    DisposableEffect(aiSession) {
        onDispose { aiSession?.release() }
    }

    LaunchedEffect(scanTrigger, aiSession) {
        scanning = true
        aiThinking = false
        val sampled = withContext(Dispatchers.IO) {
            // Two quick samples so /proc/stat CPU load delta is populated accurately
            monitor.sample()
            delay(380L)
            DeviceFacts.from(monitor.sample(), prefs)
        }
        val base = DeviceAdvisor.diagnose(context, sampled)
        facts = sampled
        diagnosis = base
        scanning = false

        val session = aiSession ?: return@LaunchedEffect
        aiThinking = true
        val mainHandler = Handler(Looper.getMainLooper())
        val (sysPrompt, userPrompt) = DeviceAdvisor.buildPrompts(sampled, base)
        session.submitPrompt(sysPrompt, userPrompt) { reply ->
            val validated = DeviceAdvisor.validateReword(sampled, reply)
            mainHandler.post {
                if (validated != null) {
                    diagnosis = base.copy(summary = validated, rewordedByAi = true)
                }
                aiThinking = false
            }
        }
    }

    TabScaffold(
        navItems = tabs.items,
        currentRoute = tabs.current,
        onNavigate = tabs.navigate,
        tone = when (diagnosis?.status) {
            DeviceStatus.HOT -> FieldTone.HOT
            DeviceStatus.WARM, DeviceStatus.LAGGY -> FieldTone.WARM
            DeviceStatus.OPTIMAL -> FieldTone.COOL
            null -> FieldTone.NEUTRAL
        },
        hero = {
            DeviceHealth(scanning, aiThinking, diagnosis) { route ->
                haptic(Haptic.CLICK)
                // Another tab is a place to move to, not a page to put on top of this one
                if (tabs.items.any { it.route == route }) tabs.navigate(route) else open(route)
            }
        },
        actions = {
            SereneOrbButton(
                icon = Icons.Default.Refresh,
                contentDescription = stringResource(R.string.device_ai_refresh),
                onClick = {
                    if (!scanning) {
                        haptic(Haptic.CLICK)
                        scanTrigger++
                    }
                }
            )
        },
    ) {
        item {
            DeviceAiChatCard(
                monitor = monitor,
                prefs = prefs,
                aiSession = aiSession,
                latestFacts = facts,
                latestDiagnosis = diagnosis,
                onTelemetryUpdated = { newFacts, newDiag ->
                    facts = newFacts
                    diagnosis = newDiag
                },
            )
        }

        facts?.let { live ->
            item {
                SettingsCard(
                    title = stringResource(R.string.device_ai_telemetry_title),
                    icon = Icons.Default.Memory,
                ) {
                    TelemetryGrid(live)
                }
            }
        }

        item {
            SettingsCard(
                title = stringResource(R.string.device_ai_hub_title),
                icon = Icons.Default.AutoAwesome,
            ) {
                NavRow(
                    title = stringResource(R.string.ai_summary_title),
                    summary = stringResource(
                        when {
                            aiModelReady -> R.string.device_ai_model_ready
                            prefs.aiSummary -> R.string.device_ai_model_not_downloaded
                            else -> R.string.device_ai_model_off
                        }
                    ),
                    icon = Icons.Default.AutoAwesome,
                    onClick = { open(Routes.AI_SUMMARY) },
                )
                NavRow(
                    title = stringResource(R.string.overlay_report_title),
                    summary = stringResource(R.string.panel_session_history_summary),
                    icon = Icons.Default.Assessment,
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(context, SessionReportActivity::class.java))
                        }
                    },
                )
                FooterText(stringResource(R.string.device_ai_footer))
            }
        }
    }
}

private data class AiChatMessage(
    val text: String,
    val fromUser: Boolean,
    val byModel: Boolean = false,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceAiChatCard(
    monitor: SystemMonitor,
    prefs: EnginePrefs,
    aiSession: AiSummary.Session?,
    latestFacts: DeviceFacts?,
    latestDiagnosis: DeviceDiagnosis?,
    onTelemetryUpdated: (DeviceFacts, DeviceDiagnosis) -> Unit,
) {
    val context = LocalContext.current
    val haptic = rememberHaptic()
    val scope = rememberCoroutineScope()
    val messages = remember { mutableStateListOf<AiChatMessage>() }
    var input by remember { mutableStateOf("") }
    var thinking by remember { mutableStateOf(false) }

    fun sendQuestion(raw: String) {
        val question = raw.trim()
        if (question.isEmpty() || thinking) return
        haptic(Haptic.CLICK)
        input = ""
        messages.add(AiChatMessage(text = question, fromUser = true))
        thinking = true

        scope.launch {
            val sampled =
                withContext(Dispatchers.IO) {
                    if (latestFacts != null) {
                        monitor.sample()
                        delay(200L)
                        DeviceFacts.from(monitor.sample(), prefs)
                    } else {
                        monitor.sample()
                        delay(350L)
                        DeviceFacts.from(monitor.sample(), prefs)
                    }
                }
            val base = DeviceAdvisor.diagnose(context, sampled)
            onTelemetryUpdated(sampled, base)

            val session = aiSession
            if (session != null) {
                val mainHandler = Handler(Looper.getMainLooper())
                val (sysPrompt, userPrompt) = DeviceAdvisor.buildChatPrompts(sampled, base, question)
                session.submitPrompt(sysPrompt, userPrompt) { reply ->
                    val clean = DeviceAdvisor.validateChatReply(reply)
                    val finalReply = clean ?: DeviceAdvisor.answerLocally(context, sampled, base, question)
                    mainHandler.post {
                        messages.add(
                            AiChatMessage(
                                text = finalReply,
                                fromUser = false,
                                byModel = clean != null,
                            )
                        )
                        thinking = false
                    }
                }
            } else {
                val localReply = DeviceAdvisor.answerLocally(context, sampled, base, question)
                messages.add(AiChatMessage(text = localReply, fromUser = false, byModel = false))
                thinking = false
            }
        }
    }

    val quickChips = listOf(
        stringResource(R.string.device_ai_chip_heat),
        stringResource(R.string.device_ai_chip_lag),
        stringResource(R.string.device_ai_chip_battery),
        stringResource(R.string.device_ai_chip_ram),
    )

    SettingsCard(
        title = stringResource(R.string.device_ai_chat_title),
        icon = Icons.Default.AutoAwesome,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (messages.isEmpty()) {
                Text(
                    text = stringResource(R.string.device_ai_chat_welcome),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    messages.takeLast(12).forEach { msg ->
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = if (msg.fromUser) Alignment.CenterEnd else Alignment.CenterStart,
                        ) {
                            Surface(
                                modifier = Modifier.widthIn(max = 290.dp),
                                shape = RoundedCornerShape(
                                    topStart = 24.dp,
                                    topEnd = 24.dp,
                                    bottomStart = if (msg.fromUser) 24.dp else 6.dp,
                                    bottomEnd = if (msg.fromUser) 6.dp else 24.dp,
                                ),
                                color = if (msg.fromUser) {
                                    SereneTheme.palette.tonalActive
                                } else {
                                    SereneTheme.palette.well
                                },
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = msg.text,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (msg.fromUser) {
                                            rememberFieldColors(FieldTone.PRIMARY).content
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                    )
                                    if (!msg.fromUser) {
                                        Text(
                                            text = stringResource(
                                                if (msg.byModel) R.string.device_ai_badge_model
                                                else R.string.device_ai_badge_instant
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (thinking) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(vertical = 4.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    Text(
                        text = stringResource(R.string.device_ai_thinking),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                quickChips.forEach { chip ->
                    ZeroOneChip(chip, selected = false, enabled = !thinking) { sendQuestion(chip) }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    enabled = !thinking,
                    placeholder = { Text(stringResource(R.string.device_ai_chat_hint)) },
                    shape = RoundedCornerShape(24.dp),
                )
                FilledIconButton(
                    onClick = { sendQuestion(input) },
                    enabled = !thinking && input.isNotBlank(),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = stringResource(R.string.device_ai_chat_send),
                    )
                }
            }
        }
    }
}

/** How the phone is doing, in words, and what would help. */
@Composable
private fun DeviceHealth(
    scanning: Boolean,
    aiThinking: Boolean,
    diagnosis: DeviceDiagnosis?,
    onQuickAction: (String) -> Unit,
) {
    val field = LocalField.current
    val title = when {
        scanning && diagnosis == null -> R.string.device_ai_scanning
        else -> when (diagnosis?.status) {
            DeviceStatus.HOT -> R.string.device_ai_status_hot
            DeviceStatus.LAGGY -> R.string.device_ai_status_laggy
            DeviceStatus.WARM -> R.string.device_ai_status_warm
            else -> R.string.device_ai_status_optimal
        }
    }
    FieldStatement(
        title = stringResource(title),
        text = diagnosis?.summary ?: stringResource(R.string.device_ai_scanning_sub),
    )
    if (diagnosis == null) return
    Column(
        modifier = Modifier
            .padding(top = 14.dp)
            .fillMaxWidth()
            .background(LocalContentColor.current.copy(alpha = 0.10f), RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(stringResource(R.string.device_ai_advice_label), style = MaterialTheme.typography.labelLarge)
        Text(diagnosis.advice, style = MaterialTheme.typography.bodyMedium)
    }
    Row(
        modifier = Modifier.padding(top = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (scanning || aiThinking) {
            CircularProgressIndicator(
                modifier = Modifier.size(14.dp),
                strokeWidth = 2.dp,
                color = LocalContentColor.current,
            )
        }
        Text(
            text = stringResource(
                when {
                    scanning -> R.string.device_ai_scanning_sub
                    aiThinking -> R.string.device_ai_thinking
                    diagnosis.rewordedByAi -> R.string.device_ai_badge_model
                    else -> R.string.device_ai_badge_instant
                }
            ),
            style = MaterialTheme.typography.labelMedium,
            color = field?.muted ?: LocalContentColor.current,
        )
    }
    val action = quickActionFor(diagnosis.issue) ?: return
    Button(
        onClick = { onQuickAction(action.first) },
        colors = ButtonDefaults.buttonColors(
            containerColor = field?.content ?: MaterialTheme.colorScheme.primary,
            contentColor = field?.container ?: MaterialTheme.colorScheme.onPrimary,
        ),
        modifier = Modifier.padding(top = 14.dp),
    ) {
        Icon(action.third, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(action.second))
    }
}

private fun quickActionFor(issue: DeviceIssue): Triple<String, Int, ImageVector>? =
    when (issue) {
        DeviceIssue.OVERHEAT_CHARGING,
        DeviceIssue.WARM_CHARGING ->
            Triple(Routes.CHARGING, R.string.nav_charging, Icons.Default.BatteryChargingFull)
        DeviceIssue.OVERHEAT_THERMAL,
        DeviceIssue.THERMAL_THROTTLING,
        DeviceIssue.PROFILE_CAPPED ->
            Triple(Routes.PERFORMANCE, R.string.nav_device, Icons.Default.Speed)
        DeviceIssue.HIGH_CPU_LOAD,
        DeviceIssue.HIGH_GPU_LOAD,
        DeviceIssue.HIGH_RAM_PRESSURE ->
            Triple(Routes.MONITOR, R.string.monitor_title, Icons.Default.Monitor)
        DeviceIssue.WARM_USAGE,
        DeviceIssue.NONE -> null
    }

@Composable
private fun TelemetryGrid(f: DeviceFacts) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MetricTile(
                modifier = Modifier.weight(1f),
                label = stringResource(R.string.device_ai_metric_cpu),
                value = f.cpuLoadPct?.let { "$it%" } ?: "–",
                sub = f.cpuCurMhz?.let { "$it MHz" } ?: "–",
                warn = (f.cpuLoadPct ?: 0) >= 80,
            )
            MetricTile(
                modifier = Modifier.weight(1f),
                label = stringResource(R.string.device_ai_metric_max_freq),
                value = f.cpuCapPct?.let { "$it%" } ?: "–",
                sub =
                    if (f.cpuMaxMhz != null && f.cpuHwMaxMhz != null) "${f.cpuMaxMhz}/${f.cpuHwMaxMhz} MHz"
                    else f.cpuMaxMhz?.let { "$it MHz" } ?: "–",
                warn = (f.cpuCapPct ?: 100) < 85,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MetricTile(
                modifier = Modifier.weight(1f),
                label = stringResource(R.string.device_ai_metric_temps),
                value = f.boardC?.let { "${DeviceFacts.one(it)}°C" } ?: "–",
                sub =
                    "CPU ${f.cpuC?.let { "${DeviceFacts.one(it)}°" } ?: "–"} · Bat ${f.batteryC?.let { "${DeviceFacts.one(it)}°" } ?: "–"}",
                warn = (f.boardC ?: 0f) >= 40f || (f.cpuC ?: 0f) >= 70f,
            )
            MetricTile(
                modifier = Modifier.weight(1f),
                label = stringResource(R.string.device_ai_metric_gpu_ram),
                value = f.ramUsedPct?.let { "RAM $it%" } ?: "–",
                sub =
                    "GPU ${f.gpuLoadPct?.let { "$it%" } ?: "–"}" +
                        (f.ramAvailMb?.let { " · ${it} MB free" } ?: ""),
                warn = (f.ramUsedPct ?: 0) >= 88 || (f.gpuLoadPct ?: 0) >= 85,
            )
        }
    }
}

@Composable
private fun MetricTile(
    modifier: Modifier,
    label: String,
    value: String,
    sub: String,
    warn: Boolean,
) {
    val bg =
        if (warn) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
        else SereneTheme.palette.well
    val valueColor =
        if (warn) MaterialTheme.colorScheme.error
        else MaterialTheme.colorScheme.onSurface
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = bg,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = valueColor,
            )
            Text(
                text = sub,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}
