/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.engine

import android.content.Context
import android.content.SharedPreferences
import com.fakhrads.zeroengine.kprofiles.KProfiles
import com.fakhrads.zeroengine.thermal.SystemMode
import com.fakhrads.zeroengine.thermal.ThermalScenario
import com.fakhrads.zeroengine.touch.Touch
import com.fakhrads.zeroengine.tuning.KernelTweaks

/** ZeroEngine's own settings. The games and their profiles are in GameRegistry. */
class EnginePrefs(context: Context) {

    private val prefs = store(context)

    /** One of the ThermalScenario.MODE_* values. */
    var thermalMode: String
        get() = prefs.getString(KEY_THERMAL_MODE, ThermalScenario.MODE_AUTO)!!
        set(value) = prefs.edit().putString(KEY_THERMAL_MODE, value).apply()

    /** One of the KProfiles.MODE_* values: 0 (Disabled), 1 (Cool Battery), 2 (Battery), 3 (Balance), 4 (High Performance), 5 (Ultra High Performance). */
    var kprofilesMode: String
        get() = prefs.getString(KEY_KPROFILES_MODE, KProfiles.MODE_BALANCED)!!
        set(value) = prefs.edit().putString(KEY_KPROFILES_MODE, value).apply()

    /** Whether Ultra Bypass (KProfiles mode 5) triggers per-frame CPU/bus floor boost. */
    var frameBoostEnabled: Boolean
        get() = prefs.getBoolean(KEY_FRAME_BOOST, true)
        set(value) = prefs.edit().putBoolean(KEY_FRAME_BOOST, value).apply()

    /** Whether Expert mode owns manual Thermal/KProfiles and low-level kernel tweaks. */
    var globalExpertMode: Boolean
        get() = prefs.getBoolean(KEY_GLOBAL_EXPERT, false)
        set(value) = prefs.edit().putBoolean(KEY_GLOBAL_EXPERT, value).apply()

    /** The unified everyday mode chosen on the Device tab when [globalExpertMode] is off. */
    val systemMode: SystemMode
        get() =
            SystemMode.fromId(prefs.getString(KEY_SYSTEM_MODE, null))
                ?: SystemMode.infer(thermalMode, kprofilesMode)

    /** Applies a unified [SystemMode] by writing its paired thermal and KProfiles values together. */
    fun selectSystemMode(mode: SystemMode) {
        prefs.edit()
            .putString(KEY_SYSTEM_MODE, mode.id)
            .putString(KEY_THERMAL_MODE, mode.thermalMode)
            .putString(KEY_KPROFILES_MODE, mode.kprofilesMode)
            .apply()
    }

    /** Turns Expert mode off, resets low-level kernel knobs, and restores [systemMode]. */
    fun disableExpertMode(context: Context) {
        val target = systemMode
        KernelTweaks.setApplyAtBoot(context, false)
        KernelTweaks.resetAll(context)
        prefs.edit()
            .putBoolean(KEY_GLOBAL_EXPERT, false)
            .putString(KEY_SYSTEM_MODE, target.id)
            .putString(KEY_THERMAL_MODE, target.thermalMode)
            .putString(KEY_KPROFILES_MODE, target.kprofilesMode)
            .apply()
    }

    /**
     * The KProfiles modes were renumbered (1 Battery, 2 Balanced, 3 Performance became 2, 3, 4),
     * and a stored mode cannot tell which numbering it was saved with. It goes back to Balance once.
     */
    fun migrateKProfilesMode() {
        if (prefs.getInt(KEY_KPROFILES_SCHEME, 0) >= KPROFILES_SCHEME) return
        prefs.edit()
            .remove(KEY_KPROFILES_MODE)
            .putInt(KEY_KPROFILES_SCHEME, KPROFILES_SCHEME)
            .apply()
    }

    /** Whether the installed apps were scanned for games once. */
    var scanned: Boolean
        get() = prefs.getBoolean(KEY_SCANNED, false)
        set(value) = prefs.edit().putBoolean(KEY_SCANNED, value).apply()

    /** Whether games get the edge handle and its panel. */
    var overlayEnabled: Boolean
        get() = prefs.getBoolean(KEY_OVERLAY, true)
        set(value) = prefs.edit().putBoolean(KEY_OVERLAY, value).apply()

    /** Whether do not disturb goes on while a game is in front. */
    var autoDnd: Boolean
        get() = prefs.getBoolean(KEY_AUTO_DND, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_DND, value).apply()

    /** Whether the notification shade is locked while a game is in front. */
    var autoLockStatusBar: Boolean
        get() = prefs.getBoolean(KEY_AUTO_LOCK_STATUS_BAR, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_LOCK_STATUS_BAR, value).apply()

    /** Whether back, home and recents are locked while a game is in front. */
    var autoLockNavigation: Boolean
        get() = prefs.getBoolean(KEY_AUTO_LOCK_NAVIGATION, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_LOCK_NAVIGATION, value).apply()

    /** Whether notifications fly across the screen as danmaku during games. */
    /**
     * The host the ping measures against. Blank means it does not measure at all.
     *
     * A game's own server cannot be discovered: that needs the socket tables, which are a neverallow
     * for every app domain. So the figure is against a host chosen here, and it says what the link
     * is doing rather than what the match is doing.
     */
    var pingHost: String
        get() = prefs.getString(KEY_PING_HOST, DEFAULT_PING_HOST) ?: DEFAULT_PING_HOST
        set(value) = prefs.edit().putString(KEY_PING_HOST, value.trim()).apply()

    /** Chosen TCP congestion control algorithm ("bbr", "cubic", ...), or null for kernel default. */
    var tcpCongestion: String?
        get() = prefs.getString(KEY_TCP_CC, null)
        set(value) {
            prefs.edit().apply {
                if (value.isNullOrBlank()) remove(KEY_TCP_CC) else putString(KEY_TCP_CC, value)
            }.apply()
        }

    /** Whether the connection figures are measured and shown in a notification while playing. */
    var networkNotice: Boolean
        get() = prefs.getBoolean(KEY_NETWORK_NOTICE, true)
        set(value) = prefs.edit().putBoolean(KEY_NETWORK_NOTICE, value).apply()

    var danmakuEnabled: Boolean
        get() = prefs.getBoolean(KEY_DANMAKU, true)
        set(value) = prefs.edit().putBoolean(KEY_DANMAKU, value).apply()

    /** Whether regular heads-up notification popups are suppressed during games. */
    var blockHeadsUp: Boolean
        get() = prefs.getBoolean(KEY_BLOCK_HEADSUP, true)
        set(value) = prefs.edit().putBoolean(KEY_BLOCK_HEADSUP, value).apply()

    /**
     * The heads-up setting from before a game suppressed it, or null while nothing is suppressed.
     *
     * It is kept here and not in memory. It used to live in a field of the danmaku manager, so a
     * game that ended without the restore running (or a restart in the middle of one) left the
     * setting at 0 with nothing that knew the old value, and the next game then took that 0 for the
     * normal value and put it back. [commit] because it is written once per game and has to be on
     * disk before the setting is changed.
     */
    var headsUpBefore: Int?
        get() = if (prefs.contains(KEY_HEADSUP_BEFORE)) prefs.getInt(KEY_HEADSUP_BEFORE, 1) else null
        set(value) {
            prefs.edit().apply {
                    if (value == null) remove(KEY_HEADSUP_BEFORE) else putInt(KEY_HEADSUP_BEFORE, value)
                }
                .commit()
        }

    /** Whether the small frame rate counter shows over games. */
    var fpsCounter: Boolean
        get() = prefs.getBoolean(KEY_FPS_COUNTER, false)
        set(value) = prefs.edit().putBoolean(KEY_FPS_COUNTER, value).apply()

    /** Whether the system monitor (frame rate, CPU, GPU, memory, power) shows over games. */
    var monitorHud: Boolean
        get() = prefs.getBoolean(KEY_MONITOR_HUD, false)
        set(value) = prefs.edit().putBoolean(KEY_MONITOR_HUD, value).apply()

    /**
     * How solid the floating monitor is over the game, in percent.
     *
     * The monitor sits on top of the game, so the useful range is the one that still lets the text
     * read: below [MONITOR_ALPHA_MIN] the digits disappear into whatever is behind them whatever
     * palette is in use, so the slider stops there rather than offering a setting that cannot work.
     */
    var monitorOpacity: Int
        get() = prefs.getInt(KEY_MONITOR_OPACITY, MONITOR_ALPHA_DEFAULT).coerceIn(MONITOR_ALPHA_MIN, 100)
        set(value) =
            prefs.edit()
                .putInt(KEY_MONITOR_OPACITY, value.coerceIn(MONITOR_ALPHA_MIN, 100))
                .apply()

    /** The accent theme of the in-game overlay panel and HUD. */
    var overlayTheme: String
        get() = prefs.getString(KEY_OVERLAY_THEME, THEME_DYNAMIC) ?: THEME_DYNAMIC
        set(value) = prefs.edit().putString(KEY_OVERLAY_THEME, value).apply()

    /** Corner shape preset of the in-game overlay cards and tiles. */
    var overlayShape: String
        get() = prefs.getString(KEY_OVERLAY_SHAPE, SHAPE_ROUNDED) ?: SHAPE_ROUNDED
        set(value) = prefs.edit().putString(KEY_OVERLAY_SHAPE, value).apply()

    /** How solid the in-game overlay panel and dock are over the game, in percent. */
    var panelOpacity: Int
        get() = prefs.getInt(KEY_PANEL_OPACITY, PANEL_ALPHA_DEFAULT).coerceIn(PANEL_ALPHA_MIN, 100)
        set(value) =
            prefs.edit()
                .putInt(KEY_PANEL_OPACITY, value.coerceIn(PANEL_ALPHA_MIN, 100))
                .apply()

    /** Whether the music controller appears in the panel while something is playing or paused. */
    var musicPlayer: Boolean
        get() = prefs.getBoolean(KEY_MUSIC_PLAYER, true)
        set(value) = prefs.edit().putBoolean(KEY_MUSIC_PLAYER, value).apply()

    /** The edge handle: on the right edge, and its center as a share of the screen height. */
    /** A tap on the handle opens the quick rail first; off, it opens the full panel at once. */
    var quickRail: Boolean
        get() = prefs.getBoolean(KEY_QUICK_RAIL, true)
        set(value) = prefs.edit().putBoolean(KEY_QUICK_RAIL, value).apply()

    var handleRight: Boolean
        get() = prefs.getBoolean(KEY_HANDLE_RIGHT, false)
        set(value) = prefs.edit().putBoolean(KEY_HANDLE_RIGHT, value).apply()

    var handleY: Float
        get() = prefs.getFloat(KEY_HANDLE_Y, 0.3f)
        set(value) = prefs.edit().putFloat(KEY_HANDLE_Y, value).apply()

    /** The apps pinned to the floating apps row, in order; null until first chosen. */
    var floatingApps: List<String>?
        get() = prefs.getString(KEY_FLOATING_APPS, null)?.split(";")?.filter { it.isNotEmpty() }
        set(value) = prefs.edit().putString(KEY_FLOATING_APPS, value?.joinToString(";")).apply()

    /** Whether the live AI device health card is shown on the front (Games) screen. */
    var homeAiHealth: Boolean
        get() = prefs.getBoolean(KEY_HOME_AI_HEALTH, true)
        set(value) = prefs.edit().putBoolean(KEY_HOME_AI_HEALTH, value).apply()

    /**
     * Whether the session report may let a downloaded model reword its summary. Off until the user
     * turns it on: nothing is downloaded, loaded or sent anywhere before that.
     */
    var aiSummary: Boolean
        get() = prefs.getBoolean(KEY_AI_SUMMARY, false)
        set(value) = prefs.edit().putBoolean(KEY_AI_SUMMARY, value).apply()

    /** The downloaded model the summary uses (its id), null when there is none. */
    var aiModelId: String?
        get() = prefs.getString(KEY_AI_MODEL_ID, null)
        set(value) = prefs.edit().putString(KEY_AI_MODEL_ID, value).apply()

    /** The size of that model: a file of another size is not the whole file. */
    var aiModelSize: Long
        get() = prefs.getLong(KEY_AI_MODEL_SIZE, 0L)
        set(value) = prefs.edit().putLong(KEY_AI_MODEL_SIZE, value).apply()

    /** Whether every session is recorded, so a report can be read afterwards. */
    var sessionHistory: Boolean
        get() = prefs.getBoolean(KEY_SESSION_HISTORY, true)
        set(value) = prefs.edit().putBoolean(KEY_SESSION_HISTORY, value).apply()

    /**
     * Whether a game sets the panel refresh rate instead of using the one from Settings. On by
     * default: the per game picker is the feature, and off it would look broken.
     */
    var refreshRatePerGame: Boolean
        get() = prefs.getBoolean(KEY_REFRESH_PER_GAME, true)
        set(value) = prefs.edit().putBoolean(KEY_REFRESH_PER_GAME, value).apply()

    /** Which packages may interrupt [pkg] with a notification; empty means every app may. */
    fun notificationAllow(pkg: String): Set<String> =
        prefs.getStringSet(allowKey(pkg), null)?.toSet() ?: emptySet()

    fun setNotificationAllow(pkg: String, packages: Set<String>) {
        prefs.edit().putStringSet(allowKey(pkg), packages.toMutableSet()).apply()
    }

    fun hasNotificationAllow(pkg: String): Boolean = prefs.contains(allowKey(pkg))

    fun clearNotificationAllow(pkg: String) {
        prefs.edit().remove(allowKey(pkg)).apply()
    }

    /** The refresh rate [pkg] wants, 0 when it keeps whatever the system has. */
    fun refreshRate(pkg: String): Float = prefs.getFloat(refreshKey(pkg), 0f)

    fun setRefreshRate(pkg: String, hz: Float) =
        prefs.edit().putFloat(refreshKey(pkg), hz).apply()

    /**
     * ZeroEngine's choice for "Mobile data always active", or null until one is made here; then the
     * system keeps whatever it has. The engine holds a choice against Developer options' reset.
     */
    var mobileDataAlwaysOn: Boolean?
        get() =
            if (prefs.contains(KEY_MOBILE_DATA_ALWAYS_ON)) prefs.getBoolean(KEY_MOBILE_DATA_ALWAYS_ON, true)
            else null
        set(value) {
            val edit = prefs.edit()
            if (value == null) edit.remove(KEY_MOBILE_DATA_ALWAYS_ON) else edit.putBoolean(KEY_MOBILE_DATA_ALWAYS_ON, value)
            edit.apply()
        }

    /** Overheat protection: everything stops while the battery is too hot. */
    var heatGuard: Boolean
        get() = prefs.getBoolean(KEY_HEAT_GUARD, true)
        set(value) = prefs.edit().putBoolean(KEY_HEAT_GUARD, value).apply()

    /** Battery temperature (in °C) that triggers HeatGuard. Default 46 °C. */
    var heatGuardTriggerC: Int
        get() =
            prefs.getInt(KEY_HEAT_GUARD_TRIGGER_C, HEAT_GUARD_TRIGGER_DEFAULT)
                .coerceIn(HEAT_GUARD_TRIGGER_MIN, HEAT_GUARD_TRIGGER_MAX)
        set(value) {
            val clamped = value.coerceIn(HEAT_GUARD_TRIGGER_MIN, HEAT_GUARD_TRIGGER_MAX)
            val edit = prefs.edit().putInt(KEY_HEAT_GUARD_TRIGGER_C, clamped)
            val currentRelease = prefs.getInt(KEY_HEAT_GUARD_RELEASE_C, HEAT_GUARD_RELEASE_DEFAULT)
            if (currentRelease >= clamped) {
                edit.putInt(KEY_HEAT_GUARD_RELEASE_C, (clamped - 1).coerceAtLeast(HEAT_GUARD_RELEASE_MIN))
            }
            edit.apply()
        }

    /** Battery temperature (in °C) where HeatGuard releases the screen. Default 43 °C. */
    var heatGuardReleaseC: Int
        get() {
            val maxRelease = (heatGuardTriggerC - 1).coerceAtLeast(HEAT_GUARD_RELEASE_MIN)
            return prefs.getInt(KEY_HEAT_GUARD_RELEASE_C, HEAT_GUARD_RELEASE_DEFAULT)
                .coerceIn(HEAT_GUARD_RELEASE_MIN, maxRelease)
        }
        set(value) {
            val maxRelease = (heatGuardTriggerC - 1).coerceAtLeast(HEAT_GUARD_RELEASE_MIN)
            prefs.edit()
                .putInt(KEY_HEAT_GUARD_RELEASE_C, value.coerceIn(HEAT_GUARD_RELEASE_MIN, maxRelease))
                .apply()
        }

    /** Whether background apps are killed when a game starts. */
    var autoBoost: Boolean
        get() = prefs.getBoolean(KEY_AUTO_BOOST, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_BOOST, value).apply()

    /** The render scale [pkg] runs at, 1.0 for full size. */
    fun resolutionScale(pkg: String): Float = prefs.getFloat(scaleKey(pkg), 1f)

    fun setResolutionScale(pkg: String, scale: Float) =
        prefs.edit().putFloat(scaleKey(pkg), scale).apply()

    /** Frame generation in [pkg]: whether its buttons are kept apart from the moving picture. */
    fun frameControlsApart(pkg: String): Boolean = prefs.getBoolean(frameApartKey(pkg), true)

    fun setFrameControlsApart(pkg: String, on: Boolean) =
        prefs.edit().putBoolean(frameApartKey(pkg), on).apply()

    /** Whether a small square in the corner shows that frames are being made. */
    fun frameSign(pkg: String): Boolean = prefs.getBoolean(frameSignKey(pkg), false)

    fun setFrameSign(pkg: String, on: Boolean) =
        prefs.edit().putBoolean(frameSignKey(pkg), on).apply()

    /** Crashes of [pkg] with frame generation on, and since when they are looked for. */
    fun frameCrashes(pkg: String): Int = prefs.getInt("$KEY_FRAME_CRASHES$pkg", 0)

    fun frameCrashes(pkg: String, count: Int) =
        prefs.edit().apply { if (count == 0) remove("$KEY_FRAME_CRASHES$pkg") else putInt("$KEY_FRAME_CRASHES$pkg", count) }.apply()

    fun frameWatchSince(pkg: String): Long = prefs.getLong("$KEY_FRAME_SINCE$pkg", 0L)

    fun startFrameWatch(pkg: String) =
        prefs.edit().putLong("$KEY_FRAME_SINCE$pkg", System.currentTimeMillis()).apply()

    /** The audio preset [pkg] wants: off, bass, vocal, footsteps or flat. */
    fun audioPreset(pkg: String): String = prefs.getString(presetKey(pkg), AUDIO_OFF) ?: AUDIO_OFF

    fun setAudioPreset(pkg: String, preset: String) =
        prefs.edit().putString(presetKey(pkg), preset).apply()

    /** In-game visual filter for [pkg]: 0=off, 1=shadow boost, 2=esports vivid, 3=night grind. */
    fun visualFilter(pkg: String): Int =
        prefs.getInt("vfilter_$pkg", 0).coerceIn(0, 3)

    fun setVisualFilter(pkg: String, mode: Int) =
        prefs.edit().putInt("vfilter_$pkg", mode.coerceIn(0, 3)).apply()

    /** Tactical crosshair style for [pkg]: -1=off, 0=dot, 1=cross, 2=ring+dot, 3=chevron. */
    fun crosshairStyle(pkg: String): Int =
        prefs.getInt("xhair_style_$pkg", -1).coerceIn(-1, 3)

    fun setCrosshairStyle(pkg: String, style: Int) =
        prefs.edit().putInt("xhair_style_$pkg", style.coerceIn(-1, 3)).apply()

    fun crosshairColor(pkg: String): Int =
        prefs.getInt("xhair_color_$pkg", 0).coerceIn(0, 4)

    fun setCrosshairColor(pkg: String, idx: Int) =
        prefs.edit().putInt("xhair_color_$pkg", idx.coerceIn(0, 4)).apply()

    fun crosshairSize(pkg: String): Int =
        prefs.getInt("xhair_size_$pkg", 1).coerceIn(0, 2)

    fun setCrosshairSize(pkg: String, size: Int) =
        prefs.edit().putInt("xhair_size_$pkg", size.coerceIn(0, 2)).apply()

    /** Whether charging is bypassed while a game is in front. */
    var autoBypassCharging: Boolean
        get() = prefs.getBoolean(KEY_AUTO_BYPASS, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_BYPASS, value).apply()

    /** Whether the battery reading stays in the notification shade. */
    var batteryWatch: Boolean
        get() = prefs.getBoolean(KEY_BATTERY_WATCH, false)
        set(value) = prefs.edit().putBoolean(KEY_BATTERY_WATCH, value).apply()

    /** Whether the AFK OLED blackout & touch lock shortcut is shown in the rail and panel. */
    var afkBlackoutEnabled: Boolean
        get() = prefs.getBoolean("afk_blackout_enabled", true)
        set(value) = prefs.edit().putBoolean("afk_blackout_enabled", value).apply()

    /** Whether Wi-Fi low latency (power save off) is forced for gaming. */
    var wifiLowLatency: Boolean
        get() = prefs.getBoolean(KEY_WIFI_LOW_LATENCY, false)
        set(value) = prefs.edit().putBoolean(KEY_WIFI_LOW_LATENCY, value).apply()

    fun touchGameMode(pkg: String) = prefs.getBoolean(touchKey(pkg), true)

    fun setTouchGameMode(pkg: String, enabled: Boolean) =
        prefs.edit().putBoolean(touchKey(pkg), enabled).apply()

    fun isExpert(pkg: String) = prefs.getBoolean(expertKey(pkg), false)

    fun setExpert(pkg: String, enabled: Boolean) =
        prefs.edit().putBoolean(expertKey(pkg), enabled).apply()

    fun expertPreset(pkg: String) = prefs.getInt(expertPresetKey(pkg), Touch.EXPERT_RANGE.def)

    fun setExpertPreset(pkg: String, preset: Int) =
        prefs.edit().putInt(expertPresetKey(pkg), preset).apply()

    fun tuning(pkg: String, mode: Int) =
        prefs.getInt(tuneKey(pkg, mode), Touch.TUNING.getValue(mode).def)

    fun setTuning(pkg: String, mode: Int, value: Int) =
        prefs.edit().putInt(tuneKey(pkg, mode), value).apply()

    fun smotionSuperCoreEnabled(pkg: String) = prefs.getBoolean(smotionCoreOnKey(pkg), false)

    fun setSmotionSuperCoreEnabled(pkg: String, enabled: Boolean) =
        prefs.edit().putBoolean(smotionCoreOnKey(pkg), enabled).apply()

    fun smotionSuperCoreLevel(pkg: String) =
        prefs.getInt(smotionCoreLevelKey(pkg), Touch.SMOTION_CORE_RANGE.def)
            .coerceIn(Touch.SMOTION_CORE_RANGE.min, Touch.SMOTION_CORE_RANGE.max)

    fun setSmotionSuperCoreLevel(pkg: String, level: Int) =
        prefs.edit()
            .putInt(
                smotionCoreLevelKey(pkg),
                level.coerceIn(Touch.SMOTION_CORE_RANGE.min, Touch.SMOTION_CORE_RANGE.max),
            )
            .apply()

    fun smotionSuperAlgoEnabled(pkg: String) = prefs.getBoolean(smotionAlgoOnKey(pkg), false)

    fun setSmotionSuperAlgoEnabled(pkg: String, enabled: Boolean) =
        prefs.edit().putBoolean(smotionAlgoOnKey(pkg), enabled).apply()

    fun smotionSuperAlgoLevel(pkg: String) =
        prefs.getInt(smotionAlgoLevelKey(pkg), Touch.SMOTION_ALGO_RANGE.def)
            .coerceIn(Touch.SMOTION_ALGO_RANGE.min, Touch.SMOTION_ALGO_RANGE.max)

    fun setSmotionSuperAlgoLevel(pkg: String, level: Int) =
        prefs.edit()
            .putInt(
                smotionAlgoLevelKey(pkg),
                level.coerceIn(Touch.SMOTION_ALGO_RANGE.min, Touch.SMOTION_ALGO_RANGE.max),
            )
            .apply()

    /** Returns the configured thermal profile for [pkg], or [ThermalScenario.MODE_AUTO] if default. */
    fun appThermalProfile(pkg: String): String =
        prefs.getString(appThermalKey(pkg), ThermalScenario.MODE_AUTO) ?: ThermalScenario.MODE_AUTO

    /** Sets the thermal profile for [pkg]. If set to [ThermalScenario.MODE_AUTO], the override is removed. */
    fun setAppThermalProfile(pkg: String, mode: String) {
        prefs.edit().apply {
            if (mode == ThermalScenario.MODE_AUTO) {
                remove(appThermalKey(pkg))
            } else {
                putString(appThermalKey(pkg), mode)
            }
            apply()
        }
    }

    /** Returns the count of apps that have an active per-app thermal profile override. */
    fun configuredAppThermalCount(): Int =
        prefs.all.keys.count { it.startsWith(PREFIX_APP_THERMAL) }

    /** Drops the touch settings of [pkg]. */
    // Advanced settings of one game. FOLLOW (or a missing value) leaves the choice to the game's
    // profile (scenario, CPU profile) or to the global setting of the Panel tab (HUD, DND).

    /** The mi_thermald scenario this game runs instead of its profile's, or [FOLLOW]. */
    fun gameScenario(pkg: String): Int = prefs.getInt(gameScenarioKey(pkg), FOLLOW)

    fun setGameScenario(pkg: String, scenario: Int) = putOrFollow(gameScenarioKey(pkg), scenario)

    /** The KProfiles mode this game runs instead of its profile's, or null. */
    fun gameKprofiles(pkg: String): String? = prefs.getString(gameCpuKey(pkg), null)

    fun setGameKprofiles(pkg: String, mode: String?) =
        prefs.edit().apply { if (mode == null) remove(gameCpuKey(pkg)) else putString(gameCpuKey(pkg), mode) }.apply()

    /** The HUD over this game (0 off, 1 FPS, 2 monitor) instead of the global one, or [FOLLOW]. */
    fun gameHud(pkg: String): Int = prefs.getInt(gameHudKey(pkg), FOLLOW)

    fun setGameHud(pkg: String, mode: Int) = putOrFollow(gameHudKey(pkg), mode)

    /** Do not disturb while this game is in front (1 on, 0 off) instead of the global one, or [FOLLOW]. */
    fun gameDnd(pkg: String): Int = prefs.getInt(gameDndKey(pkg), FOLLOW)

    fun setGameDnd(pkg: String, value: Int) = putOrFollow(gameDndKey(pkg), value)

    /** The HUD that shows over [pkg]: its own, else the global one. */
    fun hudModeFor(pkg: String?): Int {
        val own = pkg?.let(::gameHud) ?: FOLLOW
        if (own != FOLLOW) return own
        return when {
            monitorHud -> HUD_MONITOR
            fpsCounter -> HUD_FPS
            else -> HUD_OFF
        }
    }

    /** Sets the HUD for [pkg]: its own when it has one, else the global one. */
    fun setHudModeFor(pkg: String?, mode: Int) {
        if (pkg != null && gameHud(pkg) != FOLLOW) {
            setGameHud(pkg, mode)
        } else {
            fpsCounter = mode == HUD_FPS
            monitorHud = mode == HUD_MONITOR
        }
    }

    /** Whether Do not disturb goes on when [pkg] comes to the front. */
    fun autoDndFor(pkg: String): Boolean =
        when (gameDnd(pkg)) {
            1 -> true
            0 -> false
            else -> autoDnd
        }

    private fun putOrFollow(key: String, value: Int) =
        prefs.edit().apply { if (value == FOLLOW) remove(key) else putInt(key, value) }.apply()

    fun reset(pkg: String) {
        // Touch only, as the reset says; the advanced settings go back with their Follow choice
        prefs.edit().apply {
            remove(touchKey(pkg))
            remove(expertKey(pkg))
            remove(expertPresetKey(pkg))
            Touch.TUNING.keys.forEach { remove(tuneKey(pkg, it)) }
            remove(smotionCoreOnKey(pkg))
            remove(smotionCoreLevelKey(pkg))
            remove(smotionAlgoOnKey(pkg))
            remove(smotionAlgoLevelKey(pkg))
            apply()
        }
    }

    companion object {
        const val NAME = "engine"
        /** An advanced game setting left to the profile or to the global setting. */
        const val FOLLOW = -1
        const val HUD_OFF = 0
        const val HUD_FPS = 1
        const val HUD_MONITOR = 2
        fun isGameThermalKey(key: String) = key.startsWith("game_scenario_") || key.startsWith("game_cpu_")
        fun isHudKey(key: String) =
            key.startsWith("game_hud_") || key == KEY_MONITOR_HUD || key == KEY_FPS_COUNTER
        private fun gameScenarioKey(pkg: String) = "game_scenario_$pkg"
        private fun gameCpuKey(pkg: String) = "game_cpu_$pkg"
        private fun gameHudKey(pkg: String) = "game_hud_$pkg"
        private fun gameDndKey(pkg: String) = "game_dnd_$pkg"
        const val KEY_THERMAL_MODE = "thermal_mode"
        const val KEY_KPROFILES_MODE = "kprofiles_mode"
        const val KEY_SYSTEM_MODE = "system_mode"
        const val KEY_GLOBAL_EXPERT = "global_expert_mode"
        private const val KEY_KPROFILES_SCHEME = "kprofiles_scheme"
        private const val KPROFILES_SCHEME = 2
        private const val KEY_SCANNED = "scanned"
        const val KEY_OVERLAY = "overlay"
        const val KEY_AUTO_DND = "auto_dnd"
        const val KEY_AUTO_LOCK_STATUS_BAR = "auto_lock_status_bar"
        const val KEY_AUTO_LOCK_NAVIGATION = "auto_lock_navigation"
        const val KEY_DANMAKU = "danmaku_enabled"
        private const val KEY_HEADSUP_BEFORE = "heads_up_before"
        const val KEY_PING_HOST = "ping_host"
        const val KEY_NETWORK_NOTICE = "network_notice"
        // A global anycast resolver: always reachable, close to everyone, and never a game server
        const val DEFAULT_PING_HOST = "1.1.1.1"
        const val KEY_BLOCK_HEADSUP = "block_headsup"
        const val KEY_FPS_COUNTER = "fps_counter"
        const val KEY_MONITOR_HUD = "monitor_hud"
        const val KEY_QUICK_RAIL = "quick_rail"
        const val KEY_MONITOR_OPACITY = "monitor_opacity"
        // 90% is what the monitor used before it was adjustable
        const val MONITOR_ALPHA_DEFAULT = 90
        const val MONITOR_ALPHA_MIN = 35
        const val KEY_OVERLAY_THEME = "overlay_theme"
        const val KEY_OVERLAY_SHAPE = "overlay_shape"
        const val KEY_PANEL_OPACITY = "panel_opacity"
        const val PANEL_ALPHA_DEFAULT = 95
        const val PANEL_ALPHA_MIN = 75

        const val THEME_DYNAMIC = "dynamic"
        const val THEME_CYBER = "cyber"
        const val THEME_CRIMSON = "crimson"
        const val THEME_EMERALD = "emerald"
        const val THEME_VIOLET = "violet"
        const val THEME_GOLD = "gold"
        val OVERLAY_THEMES =
            listOf(THEME_DYNAMIC, THEME_CYBER, THEME_CRIMSON, THEME_EMERALD, THEME_VIOLET, THEME_GOLD)

        const val SHAPE_ROUNDED = "rounded"
        const val SHAPE_SHARP = "sharp"
        const val SHAPE_PILL = "pill"
        val OVERLAY_SHAPES = listOf(SHAPE_ROUNDED, SHAPE_SHARP, SHAPE_PILL)

        fun isOverlayStyleKey(key: String) =
            key == KEY_OVERLAY_THEME || key == KEY_OVERLAY_SHAPE || key == KEY_PANEL_OPACITY
        private const val KEY_MUSIC_PLAYER = "music_player"
        const val KEY_WIFI_LOW_LATENCY = "wifi_low_latency"
        const val KEY_BATTERY_WATCH = "battery_watch"
        private const val KEY_HANDLE_RIGHT = "handle_right"
        private const val KEY_HANDLE_Y = "handle_y"
        private const val KEY_FLOATING_APPS = "floating_apps"
        const val KEY_SESSION_HISTORY = "session_history"
        const val KEY_HOME_AI_HEALTH = "home_ai_health"
        const val KEY_AI_SUMMARY = "ai_summary"
        private const val KEY_AI_MODEL_ID = "ai_model_id"
        private const val KEY_AI_MODEL_SIZE = "ai_model_size"
        const val KEY_REFRESH_PER_GAME = "refresh_per_game"
        const val KEY_AUTO_BOOST = "auto_boost"
        const val KEY_MOBILE_DATA_ALWAYS_ON = "mobile_data_always_on"
        const val KEY_TCP_CC = "tcp_cc"
        const val KEY_FRAME_BOOST = "kprofiles_frame_boost"
        const val KEY_HEAT_GUARD = "heat_guard"
        const val KEY_HEAT_GUARD_TRIGGER_C = "heat_guard_trigger_c"
        const val KEY_HEAT_GUARD_RELEASE_C = "heat_guard_release_c"
        const val HEAT_GUARD_TRIGGER_DEFAULT = 46
        const val HEAT_GUARD_RELEASE_DEFAULT = 43
        const val HEAT_GUARD_TRIGGER_MIN = 38
        const val HEAT_GUARD_TRIGGER_MAX = 55
        const val HEAT_GUARD_RELEASE_MIN = 35
        fun isHeatGuardKey(key: String) =
            key == KEY_HEAT_GUARD || key == KEY_HEAT_GUARD_TRIGGER_C || key == KEY_HEAT_GUARD_RELEASE_C
        const val KEY_AUTO_BYPASS = "auto_bypass_charging"
        private const val KEY_REFRESH_PREFIX = "refresh_"

        fun refreshKey(pkg: String) = "$KEY_REFRESH_PREFIX$pkg"
        private const val KEY_ALLOW_PREFIX = "notif_allow_"
        private const val KEY_SCALE_PREFIX = "res_scale_"
        private const val KEY_FRAME_APART = "frame_apart_"
        private const val KEY_FRAME_SIGN = "frame_sign_"
        private const val KEY_FRAME_CRASHES = "frame_crashes_"
        private const val KEY_FRAME_SINCE = "frame_since_"

        private fun frameApartKey(pkg: String) = "$KEY_FRAME_APART$pkg"

        private fun frameSignKey(pkg: String) = "$KEY_FRAME_SIGN$pkg"

        fun isFrameKey(key: String) = key.startsWith(KEY_FRAME_APART) || key.startsWith(KEY_FRAME_SIGN)
        private const val KEY_PRESET_PREFIX = "audio_preset_"

        private fun allowKey(pkg: String) = "$KEY_ALLOW_PREFIX$pkg"

        private fun scaleKey(pkg: String) = "$KEY_SCALE_PREFIX$pkg"

        private fun presetKey(pkg: String) = "$KEY_PRESET_PREFIX$pkg"

        const val AUDIO_OFF = "off"
        const val AUDIO_BASS = "bass"
        const val AUDIO_VOCAL = "vocal"
        const val AUDIO_FOOTSTEPS = "footsteps"
        const val AUDIO_FLAT = "flat"

        /** Every audio preset, in the order the picker shows them. */
        val AUDIO_PRESETS = listOf(AUDIO_OFF, AUDIO_BASS, AUDIO_VOCAL, AUDIO_FOOTSTEPS, AUDIO_FLAT)

        fun store(context: Context): SharedPreferences =
            context
                .createDeviceProtectedStorageContext()
                .getSharedPreferences(NAME, Context.MODE_PRIVATE)

        fun touchKey(pkg: String) = "touch_$pkg"

        fun expertKey(pkg: String) = "expert_$pkg"

        fun expertPresetKey(pkg: String) = "expertpreset_$pkg"

        fun tuneKey(pkg: String, mode: Int) = "tune_${pkg}_$mode"

        fun smotionCoreOnKey(pkg: String) = "smotion_core_on_$pkg"

        fun smotionCoreLevelKey(pkg: String) = "smotion_core_lvl_$pkg"

        fun smotionAlgoOnKey(pkg: String) = "smotion_algo_on_$pkg"

        fun smotionAlgoLevelKey(pkg: String) = "smotion_algo_lvl_$pkg"

        const val PREFIX_APP_THERMAL = "thermal_app_"

        fun appThermalKey(pkg: String) = "$PREFIX_APP_THERMAL$pkg"

        /** The game whose render scale [key] is, or null when it is another setting. */
        fun scalePackage(key: String): String? = key.removePrefix(KEY_SCALE_PREFIX).takeIf { it != key }

        /** Whether [key] is the audio preset of [pkg]. */
        fun isAudioKey(key: String, pkg: String) = key == presetKey(pkg)

        /** Whether [key] is one of the per-game touch settings of [pkg]. */
        fun isTouchKey(key: String, pkg: String) =
            key == touchKey(pkg) ||
                key == expertKey(pkg) ||
                key == expertPresetKey(pkg) ||
                key.startsWith("tune_${pkg}_") ||
                key == smotionCoreOnKey(pkg) ||
                key == smotionCoreLevelKey(pkg) ||
                key == smotionAlgoOnKey(pkg) ||
                key == smotionAlgoLevelKey(pkg)
    }
}
