/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui.charging

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.util.Log

/** What the charging page shows; the limits come from BypassCharging, not from here. */
data class ChargingState(
    val installed: Boolean = false,
    val supported: Boolean = false,
    val active: Boolean = false,
    val mode: Int = MODE_SMART,
    val activeLimit: Int = -1,
    val smartLimit: Int = 80,
    val coolEnabled: Boolean = false,
    val limitSupported: Boolean = false,
    val limitEnabled: Boolean = false,
    val watts: Int = 30,
    val minWatts: Int = 5,
    val maxWatts: Int = 60,
    val stepWatts: Int = 5
) {
    companion object {
        const val MODE_SMART = 0
        const val MODE_BYPASS = 1
    }
}

/** Charging control; each call blocks on the app that owns it, so call it off the main thread. */
interface ChargingControl {
    fun state(): ChargingState

    /** These return null when the change was applied, otherwise why it was not. */
    fun setBypass(enabled: Boolean): String?

    /**
     * Holds the battery at its current level (never below 20%) for a game, without touching the
     * stored mode or bypass setting; false lets go of the hold.
     */
    fun setGameHold(enabled: Boolean): String?

    fun setMode(mode: Int): String?

    fun setCool(enabled: Boolean): String?

    fun setLimit(enabled: Boolean, watts: Int): String?
}

/**
 * BypassCharging's control provider. BypassCharging stays its own app (its process holds the
 * charging votes and has the SELinux access to the charger nodes); this only asks it.
 */
class ProviderChargingControl(context: Context) : ChargingControl {
    private val resolver = context.applicationContext.contentResolver

    override fun state(): ChargingState {
        val b = call(METHOD_STATE, Bundle()) ?: return ChargingState()
        return ChargingState(
            installed = true,
            supported = b.getBoolean(KEY_SUPPORTED),
            active = b.getBoolean(KEY_ACTIVE),
            mode = b.getInt(KEY_MODE),
            activeLimit = b.getInt(KEY_ACTIVE_LIMIT, -1),
            smartLimit = b.getInt(KEY_SMART_LIMIT, 80),
            coolEnabled = b.getBoolean(KEY_COOL_ENABLED),
            limitSupported = b.getBoolean(KEY_LIMIT_SUPPORTED),
            limitEnabled = b.getBoolean(KEY_LIMIT_ENABLED),
            watts = b.getInt(KEY_WATTS, 30),
            minWatts = b.getInt(KEY_MIN_WATTS, 5),
            maxWatts = b.getInt(KEY_MAX_WATTS, 60),
            stepWatts = b.getInt(KEY_STEP_WATTS, 5)
        )
    }

    override fun setBypass(enabled: Boolean) =
        change(METHOD_SET_BYPASS, Bundle().apply { putBoolean(KEY_ENABLED, enabled) })

    override fun setGameHold(enabled: Boolean) =
        change(METHOD_SET_GAME_HOLD, Bundle().apply { putBoolean(KEY_ENABLED, enabled) })

    override fun setMode(mode: Int) = change(METHOD_SET_MODE, Bundle().apply { putInt(KEY_MODE, mode) })

    override fun setCool(enabled: Boolean) =
        change(METHOD_SET_COOL, Bundle().apply { putBoolean(KEY_ENABLED, enabled) })

    override fun setLimit(enabled: Boolean, watts: Int) =
        change(METHOD_SET_LIMIT, Bundle().apply {
            putBoolean(KEY_ENABLED, enabled)
            putInt(KEY_WATTS, watts)
        })

    private fun change(method: String, extras: Bundle): String? {
        val result = call(method, extras) ?: return UNREACHABLE
        return if (result.getBoolean(KEY_OK)) null else result.getString(KEY_ERROR) ?: UNKNOWN
    }

    private fun call(method: String, extras: Bundle): Bundle? =
        try {
            resolver.call(URI, method, null, extras)
        } catch (e: RuntimeException) {
            // Not installed (unknown authority), refused, or its process went away
            Log.w(TAG, "BypassCharging $method failed", e)
            null
        }

    private companion object {
        const val TAG = "ZeroEngineCharging"
        const val UNREACHABLE = "BypassCharging did not answer"
        const val UNKNOWN = "unknown error"

        // The contract of dev.fakhrads.bypasscharging.ControlProvider
        val URI: Uri = Uri.parse("content://dev.fakhrads.bypasscharging.control")
        const val METHOD_STATE = "state"
        const val METHOD_SET_BYPASS = "set_bypass"
        const val METHOD_SET_GAME_HOLD = "set_game_hold"
        const val METHOD_SET_MODE = "set_mode"
        const val METHOD_SET_COOL = "set_cool"
        const val METHOD_SET_LIMIT = "set_limit"
        const val KEY_OK = "ok"
        const val KEY_ERROR = "error"
        const val KEY_ENABLED = "enabled"
        const val KEY_SUPPORTED = "supported"
        const val KEY_ACTIVE = "active"
        const val KEY_MODE = "mode"
        const val KEY_ACTIVE_LIMIT = "active_limit"
        const val KEY_SMART_LIMIT = "smart_limit"
        const val KEY_COOL_ENABLED = "cool_enabled"
        const val KEY_LIMIT_SUPPORTED = "limit_supported"
        const val KEY_LIMIT_ENABLED = "limit_enabled"
        const val KEY_WATTS = "watts"
        const val KEY_MIN_WATTS = "min_watts"
        const val KEY_MAX_WATTS = "max_watts"
        const val KEY_STEP_WATTS = "step_watts"
    }
}
