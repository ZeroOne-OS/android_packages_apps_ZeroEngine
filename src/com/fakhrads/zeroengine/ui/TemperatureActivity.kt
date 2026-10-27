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
        private var graph: TempGraphPreference? = null

        // The groups the graph follows (the hottest reading of each), oldest sample first
        private val history: Map<Temperatures.Group, ArrayDeque<Float?>> =
            GRAPHED.associateWith { ArrayDeque() }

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
            record(snapshot)
            val unknown = getString(R.string.temp_unknown)
            // A fixed order and keys that do not depend on it: sorting by temperature changed
            // the keys on nearly every refresh, which rebuilt the list and scrolled it to the top.
            // The same name can appear twice in a group, so a key also counts its repeats.
            val seen = HashMap<String, Int>()
            val rows =
                snapshot.readings
                    .sortedWith(compareBy({ it.group.ordinal }, { it.name }))
                    .map { reading ->
                        val id = "${reading.group}:${reading.name}"
                        val repeat = seen.merge(id, 1) { a, b -> a + b }
                        "$id:$repeat" to reading
                    }
            val keys = rows.map { it.first } + snapshot.denied.toString()

            if (keys == shownKeys) {
                rows.forEach { (key, reading) ->
                    findPreference<Preference>(key)?.summary =
                        Temperatures.format(reading.celsius, unknown)
                }
                updateGraph()
                return
            }
            shownKeys = keys

            val context = requireContext()
            val screen = preferenceManager.createPreferenceScreen(context)
            val graphCategory =
                PreferenceCategory(context).apply { title = getString(R.string.temp_graph_title) }
            screen.addPreference(graphCategory)
            graph = TempGraphPreference(context).also { graphCategory.addPreference(it) }
            updateGraph()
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
            // A sensor that appears or goes away still rebuilds the list; keep the scroll position
            val scroll = listView?.layoutManager?.onSaveInstanceState()
            preferenceScreen = screen
            if (scroll != null) {
                // The list is bound in a message already queued by setPreferenceScreen
                listView?.post { listView?.layoutManager?.onRestoreInstanceState(scroll) }
            }
        }

        private fun record(snapshot: Temperatures.Snapshot) {
            history.forEach { (group, samples) ->
                samples.addLast(snapshot.hottest(group))
                while (samples.size > HISTORY) samples.removeFirst()
            }
        }

        private fun updateGraph() {
            val context = context ?: return
            val series =
                history.map { (group, samples) ->
                    TempGraphView.Series(
                        getString(group.title),
                        context.getColor(colorOf(group)),
                        samples.toList(),
                    )
                }
            graph?.update(series, HISTORY)
        }

        private fun colorOf(group: Temperatures.Group) =
            when (group) {
                Temperatures.Group.CPU -> R.color.settingslib_materialColorError
                Temperatures.Group.GPU -> R.color.settingslib_materialColorTertiary
                Temperatures.Group.BATTERY -> R.color.settingslib_materialColorPrimary
                else -> R.color.settingslib_materialColorSecondary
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

        // Five minutes of samples at REFRESH_MS
        const val HISTORY = (5 * 60 * 1000 / REFRESH_MS).toInt()

        val GRAPHED =
            listOf(
                Temperatures.Group.CPU,
                Temperatures.Group.GPU,
                Temperatures.Group.BATTERY,
                Temperatures.Group.BOARD,
            )
    }
}
