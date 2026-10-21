/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.engine

import android.content.Context
import android.content.SharedPreferences
import com.fakhrads.zeroengine.thermal.ThermalScenario
import com.fakhrads.zeroengine.touch.Touch

/** ZeroEngine's own settings. The games and their profiles are in GameRegistry. */
class EnginePrefs(context: Context) {

    private val prefs = store(context)

    /** One of the ThermalScenario.MODE_* values. */
    var thermalMode: String
        get() = prefs.getString(KEY_THERMAL_MODE, ThermalScenario.MODE_AUTO)!!
        set(value) = prefs.edit().putString(KEY_THERMAL_MODE, value).apply()

    /** Whether the installed apps were scanned for games once. */
    var scanned: Boolean
        get() = prefs.getBoolean(KEY_SCANNED, false)
        set(value) = prefs.edit().putBoolean(KEY_SCANNED, value).apply()

    fun touchGameMode(pkg: String) = prefs.getBoolean(touchKey(pkg), true)

    fun isExpert(pkg: String) = prefs.getBoolean(expertKey(pkg), false)

    fun expertPreset(pkg: String) = prefs.getInt(expertPresetKey(pkg), Touch.EXPERT_RANGE.def)

    fun tuning(pkg: String, mode: Int) =
        prefs.getInt(tuneKey(pkg, mode), Touch.TUNING.getValue(mode).def)

    /** Drops the touch settings of [pkg]. */
    fun reset(pkg: String) {
        prefs.edit().apply {
            remove(touchKey(pkg))
            remove(expertKey(pkg))
            remove(expertPresetKey(pkg))
            Touch.TUNING.keys.forEach { remove(tuneKey(pkg, it)) }
            apply()
        }
    }

    companion object {
        const val NAME = "engine"
        const val KEY_THERMAL_MODE = "thermal_mode"
        private const val KEY_SCANNED = "scanned"

        fun store(context: Context): SharedPreferences =
            context
                .createDeviceProtectedStorageContext()
                .getSharedPreferences(NAME, Context.MODE_PRIVATE)

        fun touchKey(pkg: String) = "touch_$pkg"

        fun expertKey(pkg: String) = "expert_$pkg"

        fun expertPresetKey(pkg: String) = "expertpreset_$pkg"

        fun tuneKey(pkg: String, mode: Int) = "tune_${pkg}_$mode"

        /** Whether [key] is one of the per-game touch settings of [pkg]. */
        fun isTouchKey(key: String, pkg: String) =
            key == touchKey(pkg) ||
                key == expertKey(pkg) ||
                key == expertPresetKey(pkg) ||
                key.startsWith("tune_${pkg}_")
    }
}
