/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.games.GameRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Bumps on every change to the engine's settings, so a screen reading EnginePrefs recomposes
 * when the engine, the tile or another screen changes them.
 */
@Composable
fun rememberPrefsVersion(prefs: SharedPreferences = EnginePrefs.store(LocalContext.current)): Int {
    var version by remember { mutableIntStateOf(0) }
    DisposableEffect(prefs) {
        // SharedPreferences holds listeners weakly; this one lives as long as the effect
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> version++ }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return version
}

/**
 * A value read from the engine's preferences that follows them.
 *
 * Reading `prefs.something` straight inside a lazy item, or inside a lambda that is handed to a
 * scaffold, subscribes to nothing: a preference is not a Compose state, so the value on screen only
 * changed when something else recomposed that part. On the home and monitor screens that something
 * was the temperature poll, so a switch followed a tap by up to a poll period (three seconds on Home,
 * one on Monitor). This reads through a state that a listener updates, so the composable that
 * reads the result is recomposed when the preference changes, and in the next frame.
 *
 * [keys] are what [read] depends on besides the preferences (a package name), so the value is read
 * again when they change.
 */
@Composable
fun <T> rememberPref(
    vararg keys: Any?,
    prefs: SharedPreferences = EnginePrefs.store(LocalContext.current),
    read: () -> T,
): T {
    val current by rememberUpdatedState(read)
    var value by remember(*keys) { mutableStateOf(read()) }
    DisposableEffect(prefs, *keys) {
        // SharedPreferences holds listeners weakly; this one lives as long as the effect
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> value = current() }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        // A write between the first read and the listener
        value = current()
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return value
}

/** Bumps when the game list changes, also from the framework adding a new install. */
@Composable
fun rememberGamesVersion(registry: GameRegistry): Int {
    var version by remember { mutableIntStateOf(0) }
    DisposableEffect(registry) {
        val observer = registry.observe(Handler(Looper.getMainLooper())) { version++ }
        onDispose { registry.unobserve(observer) }
    }
    return version
}

/** Runs [read] off the main thread every [periodMs] while the screen is resumed. */
@Composable
fun <T> rememberPolled(periodMs: Long, initial: T, read: () -> T): T {
    val owner = LocalLifecycleOwner.current
    val currentRead by rememberUpdatedState(read)
    var value by remember { mutableStateOf(initial) }
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                value = withContext(Dispatchers.IO) { currentRead() }
                delay(periodMs)
            }
        }
    }
    return value
}

data class AppEntry(val packageName: String, val label: String, val info: ApplicationInfo)

fun appInfo(pm: PackageManager, pkg: String): ApplicationInfo? =
    try {
        pm.getApplicationInfo(pkg, 0)
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

fun appLabel(pm: PackageManager, pkg: String): String =
    appInfo(pm, pkg)?.let { pm.getApplicationLabel(it).toString() } ?: pkg

/** Apps with a launcher entry, except ZeroEngine itself, sorted by name. */
fun launchableApps(context: Context): List<AppEntry> {
    val pm = context.packageManager
    return pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
        .filter {
            it.packageName != context.packageName &&
                pm.getLaunchIntentForPackage(it.packageName) != null
        }
        .map { AppEntry(it.packageName, pm.getApplicationLabel(it).toString(), it) }
        .sortedBy { it.label.lowercase() }
}

/** The icon of [pkg], loaded off the main thread. */
@Composable
fun AppIcon(pkg: String, size: Dp = 40.dp) {
    val context = LocalContext.current
    val icon by produceState<ImageBitmap?>(null, pkg) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                context.packageManager.getApplicationIcon(pkg).toBitmap().asImageBitmap()
            }.getOrNull()
        }
    }
    icon?.let { Image(bitmap = it, contentDescription = null, modifier = Modifier.size(size)) }
        ?: androidx.compose.foundation.layout.Spacer(modifier = Modifier.size(size))
}
