/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity
import com.android.settingslib.collapsingtoolbar.R as ToolbarR
import com.android.settingslib.widget.SettingsBasePreferenceFragment
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.thermal.Temperatures
import java.util.concurrent.Executors

class TemperatureActivity : CollapsingToolbarBaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(ToolbarR.id.content_frame, TemperatureFragment())
                .commit()
        }
    }

    /** Lists every temperature the app can read, refreshed while the screen is open. */
    class TemperatureFragment : SettingsBasePreferenceFragment() {

        private val main = Handler(Looper.getMainLooper())
        private val worker = Executors.newSingleThreadExecutor()
        private var shownKeys: List<String> = emptyList()

        private val refresh =
            object : Runnable {
                override fun run() {
                    val appContext: Context = context?.applicationContext ?: return
                    worker.execute {
                        val snapshot = Temperatures.read(appContext)
                        main.post {
                            if (!isResumed) return@post
                            show(snapshot)
                            main.postDelayed(this, REFRESH_MS)
                        }
                    }
                }
            }

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
        }

        override fun onResume() {
            super.onResume()
            main.post(refresh)
        }

        override fun onPause() {
            super.onPause()
            main.removeCallbacks(refresh)
        }

        override fun onDestroy() {
            super.onDestroy()
            worker.shutdownNow()
        }

        private fun show(snapshot: Temperatures.Snapshot) {
            val unknown = getString(R.string.temp_unknown)
            // The same name can appear twice (a zone and the HAL), so a key carries its position
            val rows =
                snapshot.readings
                    .sortedByDescending { it.celsius }
                    .mapIndexed { index, reading -> "${reading.group}:${reading.name}:$index" to reading }
            val keys = rows.map { it.first } + snapshot.denied.toString()

            if (keys == shownKeys) {
                rows.forEach { (key, reading) ->
                    findPreference<Preference>(key)?.summary =
                        Temperatures.format(reading.celsius, unknown)
                }
                return
            }
            shownKeys = keys

            val context = requireContext()
            val screen = preferenceManager.createPreferenceScreen(context)
            for (group in Temperatures.Group.values()) {
                val inGroup = rows.filter { it.second.group == group }
                if (inGroup.isEmpty()) continue
                val category =
                    PreferenceCategory(context).apply { title = getString(group.title) }
                screen.addPreference(category)
                inGroup.forEach { (key, reading) ->
                    category.addPreference(
                        Preference(context).apply {
                            this.key = key
                            title = reading.name
                            summary = Temperatures.format(reading.celsius, unknown)
                            isSelectable = false
                            isIconSpaceReserved = false
                        }
                    )
                }
            }
            if (rows.isEmpty()) screen.addPreference(note(context, R.string.temp_none))
            if (snapshot.denied > 0) {
                screen.addPreference(
                    note(context, R.string.temp_denied, snapshot.denied)
                )
            }
            preferenceScreen = screen
        }

        private fun note(context: Context, text: Int, vararg args: Any) =
            Preference(context).apply {
                summary = getString(text, *args)
                isSelectable = false
                isIconSpaceReserved = false
            }
    }

    private companion object {
        const val REFRESH_MS = 2000L
    }
}
