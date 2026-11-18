/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.advisor.AiSummary
import com.fakhrads.zeroengine.advisor.ModelDownloads
import com.fakhrads.zeroengine.advisor.ModelStore
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.ui.components.ConfirmDialog
import com.fakhrads.zeroengine.ui.components.FooterText
import com.fakhrads.zeroengine.ui.components.SettingSwitch
import com.fakhrads.zeroengine.ui.components.SettingsCard
import com.fakhrads.zeroengine.ui.components.SubScaffold
import com.fakhrads.zeroengine.ui.rememberPolled
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val MB = 1024L * 1024L

/** What is known about the model on offer. */
private sealed interface Offer {
    data object Loading : Offer

    data object Unreachable : Offer

    data class Found(val entry: ModelStore.Entry) : Offer
}

/** The optional AI summary: the switch, and the model download that goes with it. */
@Composable
fun AiSummaryScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { EnginePrefs(context) }
    val store = remember { AiSummary.store(context) }
    var enabled by remember { mutableStateOf(prefs.aiSummary) }
    var offer by remember { mutableStateOf<Offer>(Offer.Loading) }
    var retry by remember { mutableIntStateOf(0) }
    var confirmMetered by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    LaunchedEffect(enabled, retry) {
        if (!enabled) return@LaunchedEffect
        offer = Offer.Loading
        offer =
            withContext(Dispatchers.IO) {
                try {
                    val all = store.fetchManifest()
                    val entry = all.firstOrNull { it.isDefault } ?: all.firstOrNull()
                    if (entry != null) Offer.Found(entry) else Offer.Unreachable
                } catch (e: Exception) {
                    Offer.Unreachable
                }
            }
    }

    // The download runs on its own thread; the screen only reads where it is
    val download = rememberPolled(500L, ModelDownloads.state) { ModelDownloads.state }
    val installedId =
        rememberPolled(1000L, null as String?) {
            if (AiSummary.modelFile(context, prefs) != null) prefs.aiModelId else null
        }

    fun startDownload(entry: ModelStore.Entry) {
        ModelDownloads.clearFailure()
        ModelDownloads.start(store, entry) { outcome ->
            if (outcome is ModelStore.Outcome.Done) {
                prefs.aiModelId = entry.id
                prefs.aiModelSize = entry.size
            }
        }
    }

    SubScaffold(title = stringResource(R.string.ai_summary_title), onBack = onBack) {
        item {
            SettingsCard(title = stringResource(R.string.ai_summary_title), icon = Icons.Default.AutoAwesome) {
                SettingSwitch(
                    title = stringResource(R.string.ai_summary_switch_title),
                    subtitle = stringResource(R.string.ai_summary_switch_summary),
                    checked = enabled,
                    onCheckedChange = {
                        enabled = it
                        prefs.aiSummary = it
                    },
                )
                if (enabled) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val ready = installedId != null
                        val running = download as? ModelDownloads.State.Running
                        val failed = download as? ModelDownloads.State.Failed
                        when {
                            ready -> {
                                val size = prefs.aiModelSize / MB
                                Text(
                                    stringResource(R.string.ai_summary_ready, "$installedId", size),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                TextButton(onClick = { confirmDelete = true }) {
                                    Text(stringResource(R.string.ai_summary_delete))
                                }
                            }
                            running != null -> {
                                Text(
                                    stringResource(
                                        R.string.ai_summary_downloading,
                                        running.bytes / MB,
                                        running.total / MB,
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                LinearProgressIndicator(
                                    progress = {
                                        if (running.total > 0) running.bytes.toFloat() / running.total else 0f
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                TextButton(onClick = { ModelDownloads.cancel() }) {
                                    Text(stringResource(R.string.ai_summary_cancel))
                                }
                            }
                            else -> {
                                if (failed != null) {
                                    Text(
                                        stringResource(R.string.ai_summary_failed, failed.reason),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                                when (val o = offer) {
                                    Offer.Loading ->
                                        Text(
                                            stringResource(R.string.ai_summary_checking),
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                    Offer.Unreachable -> {
                                        Text(
                                            stringResource(R.string.ai_summary_unreachable),
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                        TextButton(onClick = { retry++ }) {
                                            Text(stringResource(R.string.ai_summary_retry))
                                        }
                                    }
                                    is Offer.Found -> {
                                        Text(
                                            stringResource(R.string.ai_summary_model_line, o.entry.name, o.entry.size / MB),
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                        Row {
                                            FilledTonalButton(
                                                onClick = {
                                                    if (AiSummary.isMetered(context)) confirmMetered = true
                                                    else startDownload(o.entry)
                                                }
                                            ) {
                                                Text(
                                                    stringResource(
                                                        if (store.partialBytes(o.entry) > 0) R.string.ai_summary_resume
                                                        else R.string.ai_summary_download
                                                    )
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                FooterText(stringResource(R.string.ai_summary_footer))
            }
        }
    }

    val found = (offer as? Offer.Found)?.entry
    if (confirmMetered && found != null) {
        ConfirmDialog(
            title = stringResource(R.string.ai_summary_metered_title),
            message = stringResource(R.string.ai_summary_metered_message, found.size / MB),
            icon = Icons.Default.CloudDownload,
            confirmLabel = stringResource(R.string.ai_summary_download),
            onConfirm = {
                confirmMetered = false
                startDownload(found)
            },
            onDismiss = { confirmMetered = false },
        )
    }
    if (confirmDelete) {
        ConfirmDialog(
            title = stringResource(R.string.ai_summary_delete_title),
            message = stringResource(R.string.ai_summary_delete_message, prefs.aiModelSize / MB),
            icon = Icons.Default.Delete,
            confirmLabel = stringResource(R.string.ai_summary_delete),
            onConfirm = {
                confirmDelete = false
                AiSummary.deleteInstalled(context, prefs)
            },
            onDismiss = { confirmDelete = false },
        )
    }
}
