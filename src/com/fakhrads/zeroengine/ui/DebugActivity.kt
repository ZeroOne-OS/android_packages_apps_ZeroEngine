/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.preference.Preference
import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity
import com.android.settingslib.collapsingtoolbar.R as ToolbarR
import com.android.settingslib.widget.SettingsBasePreferenceFragment
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.touch.ModeQuery
import com.fakhrads.zeroengine.touch.Touch

/** Shows what the touch backend reports for each mode. */
class DebugActivity : CollapsingToolbarBaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Touch.attach(this)
        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(ToolbarR.id.content_frame, DebugFragment())
                .commit()
        }
    }

    class DebugFragment : SettingsBasePreferenceFragment() {

        private val rows = mutableListOf<Pair<Preference, Int>>()

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            val context = requireContext()
            val screen = preferenceManager.createPreferenceScreen(context)
            screen.addPreference(
                Preference(context).apply {
                    title = getString(R.string.debug_refresh)
                    summary = getString(R.string.debug_backend, Touch.backend.name)
                    isIconSpaceReserved = false
                    setOnPreferenceClickListener {
                        refresh()
                        true
                    }
                }
            )
            MODES.forEach { (label, mode) ->
                val pref =
                    Preference(context).apply {
                        title = "$label ($mode)"
                        isSelectable = false
                        isIconSpaceReserved = false
                    }
                screen.addPreference(pref)
                rows.add(pref to mode)
            }
            preferenceScreen = screen
            refresh()
        }

        private fun refresh() {
            rows.forEach { (pref, _) -> pref.summary = getString(R.string.debug_querying) }
            val main = Handler(Looper.getMainLooper())
            Thread {
                    val results = rows.map { (pref, mode) -> pref to Touch.queryMode(mode) }
                    main.post { results.forEach { (pref, query) -> pref.summary = format(query) } }
                }
                .start()
        }

        private fun format(query: ModeQuery): String {
            fun s(value: Int?) = value?.toString() ?: "-"
            val values = query.values?.joinToString(",", "[", "]") ?: "-"
            return "cur=${s(query.cur)}  def=${s(query.def)}  min=${s(query.min)}  " +
                "max=${s(query.max)}  values=$values"
        }
    }

    companion object {
        private val MODES =
            listOf(
                "Game_Mode" to Touch.GAME_MODE,
                "Active_Mode" to 1,
                "Up_Threshold" to Touch.UP_THRESHOLD,
                "Tolerance" to Touch.TOLERANCE,
                "Aim_Sensitivity" to Touch.AIM_SENSITIVITY,
                "Tap_Stability" to Touch.TAP_STABILITY,
                "Expert_Mode" to Touch.EXPERT_MODE,
                "Edge_Filter" to Touch.EDGE_FILTER,
                "Panel_Orientation" to Touch.PANEL_ORIENTATION,
                "Report_Rate" to 9,
                "Super_Report" to Touch.SUPER_REPORT,
            )
    }
}
