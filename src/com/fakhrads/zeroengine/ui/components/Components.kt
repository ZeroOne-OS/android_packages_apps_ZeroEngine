/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.components

import android.app.Activity
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.ui.theme.SereneTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import org.zeroone.support.expressive.ExpressiveSwitch
import org.zeroone.support.expressive.FieldStatement
import org.zeroone.support.expressive.FieldTone
import org.zeroone.support.expressive.LocalField
import org.zeroone.support.expressive.LocalFieldTone
import org.zeroone.support.expressive.LocalSegments
import org.zeroone.support.expressive.LocalZeroOneToast
import org.zeroone.support.expressive.NAV_BAR_ROOM
import org.zeroone.support.expressive.NavPlace
import org.zeroone.support.expressive.Section
import org.zeroone.support.expressive.SectionNote
import org.zeroone.support.expressive.ZeroOneBarButton
import org.zeroone.support.expressive.ZeroOneChips
import org.zeroone.support.expressive.ZeroOneChoice
import org.zeroone.support.expressive.ZeroOneChoiceList
import org.zeroone.support.expressive.ZeroOneFrame
import org.zeroone.support.expressive.ZeroOneNavBar
import org.zeroone.support.expressive.ZeroOnePage
import org.zeroone.support.expressive.ZeroOneRow
import org.zeroone.support.expressive.ZeroOneSegments
import org.zeroone.support.expressive.ZeroOneSlider
import org.zeroone.support.expressive.ZeroOneSwitchRow
import org.zeroone.support.expressive.rememberUndoable
import org.zeroone.support.expressive.rowSummaryStyle

/** Haptic feedback through the view, which needs no permission. */
@Composable
fun rememberHaptic(): (Int) -> Unit {
    val view = LocalView.current
    return remember(view) { { type: Int -> view.performHapticFeedback(type) } }
}

object Haptic {
    const val CLICK = HapticFeedbackConstants.CONTEXT_CLICK
    const val TOGGLE_ON = HapticFeedbackConstants.TOGGLE_ON
    const val TOGGLE_OFF = HapticFeedbackConstants.TOGGLE_OFF
    const val TICK = HapticFeedbackConstants.CLOCK_TICK
    const val CONFIRM = HapticFeedbackConstants.CONFIRM
}

/** Shrinks a little while pressed. */
@Composable
fun Modifier.squishable(enabled: Boolean = true, scaleDown: Float = 0.94f): Modifier {
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) scaleDown else 1f,
        animationSpec = spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium),
        label = "squish"
    )
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            awaitPointerEventScope {
                while (true) {
                    when (awaitPointerEvent().type) {
                        PointerEventType.Press -> pressed = true
                        PointerEventType.Release, PointerEventType.Exit -> pressed = false
                    }
                }
            }
        }
}

/** A round button of the bar above a page. */
@Composable
fun SereneOrbButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) = ZeroOneBarButton(icon, contentDescription, modifier, onClick = onClick)

/** How long a switch shows what was tapped while its owner has not caught up. */
private const val TAPPED_MS = 2000L

@Stable
private class SwitchTap(private val enabled: Boolean) {
    var tapped by mutableStateOf<Boolean?>(null)

    fun shown(checked: Boolean) = tapped ?: checked

    fun tap(value: Boolean) {
        if (enabled) tapped = value
    }
}

@Composable
private fun rememberSwitchTap(checked: Boolean, optimistic: Boolean): SwitchTap {
    val tap = remember(optimistic) { SwitchTap(optimistic) }
    LaunchedEffect(checked) { tap.tapped = null }
    LaunchedEffect(tap.tapped) {
        if (tap.tapped != null) {
            delay(TAPPED_MS)
            tap.tapped = null
        }
    }
    return tap
}

/** What the toast says about a switch, such as "Game panel: On". */
@Composable
private fun switchText(title: String, on: Boolean): String =
    title + ": " + stringResource(if (on) R.string.overlay_state_on else R.string.overlay_state_off)

/** A group of rows under its name, each on its own ground. */
@Composable
fun SettingsCard(
    title: String,
    @Suppress("UNUSED_PARAMETER") icon: ImageVector? = null,
    modifier: Modifier = Modifier,
    note: String? = null,
    content: @Composable ColumnScope.() -> Unit
) = Section(title = title, modifier = modifier, note = note, content = content)

@Composable
fun SettingSwitch(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    optimistic: Boolean = true
) {
    val tap = rememberSwitchTap(checked, optimistic)
    val change = rememberUndoable(checked, { switchText(title, it) }, onCheckedChange)
    ZeroOneSwitchRow(
        title = title,
        summary = subtitle,
        icon = icon,
        checked = tap.shown(checked),
        enabled = enabled,
        modifier = modifier,
        onCheckedChange = {
            tap.tap(it)
            change(it)
        },
    )
}

/** A slider over whole numbers from [min] to [max] in steps of [step]. */
@Composable
fun SettingSlider(
    title: String,
    value: Int,
    min: Int,
    max: Int,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    step: Int = 1,
    enabled: Boolean = true,
    subtitle: String? = null,
    valueLabel: (Int) -> String = { it.toString() }
) {
    val haptic = rememberHaptic()
    val toast = LocalZeroOneToast.current
    val change by rememberUpdatedState(onValueChange)
    var dragging by remember { mutableStateOf<Float?>(null) }
    var before by remember { mutableStateOf<Int?>(null) }
    val shown = dragging?.let { snap(it, min, step) } ?: value
    val inRows = LocalSegments.current != null
    Column(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
            .padding(
                horizontal = if (inRows) 16.dp else 0.dp,
                vertical = if (inRows) 12.dp else 0.dp,
            )
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (!subtitle.isNullOrEmpty()) {
                    Text(subtitle, style = rowSummaryStyle(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(
                text = valueLabel(shown),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        ZeroOneSlider(
            value = dragging ?: value.toFloat(),
            enabled = enabled,
            onValueChange = { raw ->
                if (before == null) before = value
                val last = shown
                dragging = raw
                val now = snap(raw, min, step)
                if (now != last) {
                    haptic(Haptic.TICK)
                    onValueChange(now)
                }
            },
            onValueChangeFinished = {
                val old = before
                before = null
                dragging = null
                if (old != null && old != shown) {
                    toast?.show("$title: ${valueLabel(shown)}") { change(old) }
                }
            },
            valueRange = min.toFloat()..max.toFloat(),
            steps = ((max - min) / step - 1).coerceAtLeast(0),
            modifier = Modifier.semantics { contentDescription = title },
        )
    }
}

private fun snap(raw: Float, min: Int, step: Int) = min + ((raw - min) / step).roundToInt() * step

typealias Choice<T> = ZeroOneChoice<T>

@Composable
fun <T> ChoiceList(
    choices: List<Choice<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) = ZeroOneChoiceList(choices, selected, modifier, enabled = { enabled }, onSelect = onSelect)

/** A row that opens another page. */
@Composable
fun NavRow(
    title: String,
    summary: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    value: String? = null,
    leading: (@Composable () -> Unit)? = null
) = ZeroOneRow(
    title = title,
    modifier = modifier,
    summary = summary,
    icon = icon,
    value = value,
    enabled = enabled,
    leading = leading,
    onClick = onClick,
)

/** Small print: a row of its own inside a group, plain text on the page otherwise. */
@Composable
fun FooterText(text: String, modifier: Modifier = Modifier) {
    if (LocalSegments.current != null) {
        Text(
            text = text,
            style = rowSummaryStyle(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)
        )
    } else {
        SectionNote(text, modifier)
    }
}

data class HeroStat(val label: String, val value: String)

/** Small labels on the field, which wrap. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FieldChips(chips: List<Pair<ImageVector, String>>, modifier: Modifier = Modifier) {
    val ink = LocalContentColor.current
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        chips.forEach { (icon, label) ->
            Row(
                modifier = Modifier
                    .background(ink.copy(alpha = 0.10f), CircleShape)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(15.dp))
                Text(label, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

/** Figures on the field, side by side. */
@Composable
fun FieldStats(stats: List<HeroStat>, modifier: Modifier = Modifier) {
    val ink = LocalContentColor.current
    Row(modifier = modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        stats.forEach { stat ->
            Column(
                modifier = Modifier
                    .weight(1f)
                    .background(ink.copy(alpha = 0.10f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Text(stat.value, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                Text(
                    text = stat.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = LocalField.current?.muted ?: ink,
                    maxLines = 2
                )
            }
        }
    }
}

/** What a page has to say first, on its field; with [checked] also the main switch of the page. */
@Composable
fun HeroCard(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    stats: List<HeroStat> = emptyList(),
    chips: List<Pair<ImageVector, String>> = emptyList(),
    checked: Boolean? = null,
    switchEnabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit = {}
) {
    val haptic = rememberHaptic()
    val tap = rememberSwitchTap(checked ?: false, optimistic = true)
    Column(modifier = modifier.fillMaxWidth()) {
        val switch: (@Composable () -> Unit)? = if (checked == null) {
            null
        } else {
            {
                ExpressiveSwitch(
                    checked = tap.shown(checked),
                    enabled = switchEnabled,
                    onCheckedChange = {
                        haptic(Haptic.CONFIRM)
                        tap.tap(it)
                        onCheckedChange(it)
                    },
                    modifier = Modifier.semantics { contentDescription = title },
                )
            }
        }
        FieldStatement(title = title, text = subtitle, mark = switch)
        if (chips.isNotEmpty()) FieldChips(chips, Modifier.padding(top = 14.dp))
        if (stats.isNotEmpty()) FieldStats(stats, Modifier.padding(top = 14.dp))
    }
}

/** One of a few choices, side by side; more than four wrap. */
@Composable
fun <T> SegmentedChoiceBar(
    choices: List<Choice<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    title: String? = null
) {
    val inRows = LocalSegments.current != null
    val options = choices.map { it.value to it.title }
    val pick = rememberUndoable(
        value = selected,
        text = { value ->
            val name = options.firstOrNull { it.first == value }?.second.orEmpty()
            if (title == null) name else "$title: $name"
        },
        set = onSelect,
    )
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(if (inRows) 12.dp else 0.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (title != null) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 4.dp))
        }
        if (choices.size > 4) {
            ZeroOneChips(options, selected, enabled = enabled, onSelect = pick)
        } else {
            ZeroOneSegments(options, selected, enabled = enabled, onSelect = pick)
        }
    }
}

/** A setting with its value, which opens a [ChoiceBottomSheet]. */
@Composable
fun PickerRow(
    title: String,
    valueText: String,
    icon: ImageVector,
    @Suppress("UNUSED_PARAMETER") isCustomized: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    subtitle: String? = null
) = ZeroOneRow(
    title = title,
    modifier = modifier,
    summary = subtitle,
    icon = icon,
    value = valueText,
    enabled = enabled,
    onClick = onClick,
)

/** A sheet with a [ChoiceList], for lists too long for the page. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> ChoiceBottomSheet(
    title: String,
    choices: List<Choice<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
    subtitle: String? = null
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SereneTheme.palette.card
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 14.dp))
            if (!subtitle.isNullOrEmpty()) {
                Text(
                    text = subtitle,
                    style = rowSummaryStyle(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 14.dp)
                )
            }
            Spacer(Modifier.height(4.dp))
            ChoiceList(
                choices = choices,
                selected = selected,
                onSelect = {
                    onSelect(it)
                    onDismiss()
                }
            )
        }
    }
}

@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    icon: ImageVector,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(28.dp),
                tint = MaterialTheme.colorScheme.primary
            )
        },
        title = { Text(title) },
        text = {
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        confirmButton = {
            Button(onClick = onConfirm, shape = CircleShape) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shape = CircleShape) {
                Text(stringResource(android.R.string.cancel))
            }
        },
        containerColor = SereneTheme.palette.card,
        shape = MaterialTheme.shapes.extraLarge
    )
}

data class NavItem(val route: String, val icon: ImageVector, val label: String)

/**
 * A main page: what matters on the field, groups of rows, and the bar at the bottom. Opened from
 * another app, the arrow leads back there.
 */
@Composable
fun TabScaffold(
    navItems: List<NavItem>,
    currentRoute: String,
    onNavigate: (String) -> Unit,
    tone: FieldTone = LocalFieldTone.current,
    actions: @Composable () -> Unit = {},
    hero: @Composable ColumnScope.() -> Unit,
    content: LazyListScope.() -> Unit
) {
    val activity = LocalContext.current as? Activity
    val back: (() -> Unit)? = if (activity != null && !activity.isTaskRoot) ({ activity.finish() }) else null
    ZeroOneFrame(
        key = currentRoute,
        bottomBar = {
            ZeroOneNavBar(
                places = navItems.map { NavPlace(it.route, it.label, it.icon) },
                selected = currentRoute,
                onSelect = { if (it != currentRoute) onNavigate(it) },
            )
        },
    ) {
        ZeroOnePage(
            title = stringResource(R.string.app_name),
            onBack = back,
            tone = tone,
            hero = hero,
            bottomPadding = NAV_BAR_ROOM,
            actions = { actions() },
            content = content,
        )
    }
}

/** A page opened from a main one. */
@Composable
fun SubScaffold(
    title: String,
    onBack: () -> Unit,
    tone: FieldTone = LocalFieldTone.current,
    actions: @Composable () -> Unit = {},
    subtitle: String? = null,
    hero: (@Composable ColumnScope.() -> Unit)? = null,
    content: LazyListScope.() -> Unit
) {
    ZeroOneFrame(key = title) {
        ZeroOnePage(
            title = title,
            onBack = onBack,
            tone = tone,
            subtitle = subtitle,
            hero = hero,
            actions = { actions() },
            content = content,
        )
    }
}
