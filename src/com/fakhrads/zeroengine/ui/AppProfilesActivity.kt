/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui

import android.content.DialogInterface
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.widget.SearchView
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity
import com.android.settingslib.collapsingtoolbar.R as ToolbarR
import com.android.settingslib.widget.SettingsBasePreferenceFragment
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.engine.EngineService
import com.fakhrads.zeroengine.thermal.ThermalScenario
import java.util.concurrent.Executors

class AppProfilesActivity : CollapsingToolbarBaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.app_profiles_title)
        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(ToolbarR.id.content_frame, AppProfilesFragment())
                .commit()
        }
    }

    class AppProfilesFragment : SettingsBasePreferenceFragment() {

        private val worker = Executors.newSingleThreadExecutor()
        private val main = Handler(Looper.getMainLooper())
        private lateinit var prefs: EnginePrefs

        private data class AppItem(
            val appInfo: ApplicationInfo,
            val label: String,
            val packageName: String,
            val icon: Drawable,
            var profile: String
        )

        private val allApps = mutableListOf<AppItem>()
        private var currentQuery = ""

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            prefs = EnginePrefs(requireContext())
            preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
            setHasOptionsMenu(true)
            loadApps()
        }

        override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
            val searchItem = menu.add(0, MENU_SEARCH, 0, android.R.string.search_go)
            searchItem.setIcon(R.drawable.ic_search)
            searchItem.setShowAsAction(
                MenuItem.SHOW_AS_ACTION_ALWAYS or MenuItem.SHOW_AS_ACTION_COLLAPSE_ACTION_VIEW
            )
            val searchView = SearchView(requireContext()).apply {
                queryHint = getString(R.string.app_profiles_search_hint)
                setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                    override fun onQueryTextSubmit(query: String?): Boolean = false

                    override fun onQueryTextChange(newText: String?): Boolean {
                        currentQuery = newText.orEmpty().trim().lowercase()
                        filterAndDisplay()
                        return true
                    }
                })
            }
            searchItem.actionView = searchView

            val resetItem = menu.add(0, MENU_RESET, 1, R.string.app_profiles_reset_all)
            resetItem.setIcon(R.drawable.ic_reset)
            resetItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        }

        override fun onOptionsItemSelected(item: MenuItem): Boolean {
            if (item.itemId == MENU_RESET) {
                showResetAllConfirmation()
                return true
            }
            return super.onOptionsItemSelected(item)
        }

        private fun showResetAllConfirmation() {
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.app_profiles_reset_all)
                .setMessage(R.string.app_profiles_reset_confirm)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    for (app in allApps) {
                        if (app.profile != ThermalScenario.MODE_AUTO) {
                            prefs.setAppThermalProfile(app.packageName, ThermalScenario.MODE_AUTO)
                            app.profile = ThermalScenario.MODE_AUTO
                        }
                    }
                    filterAndDisplay()
                    EngineService.start(requireContext())
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        private fun loadApps() {
            val context = requireContext()
            val pm = context.packageManager
            worker.execute {
                val launchableApps = pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
                    .filter {
                        it.packageName != context.packageName &&
                            pm.getLaunchIntentForPackage(it.packageName) != null
                    }
                    .map {
                        AppItem(
                            appInfo = it,
                            label = it.loadLabel(pm).toString(),
                            packageName = it.packageName,
                            icon = pm.getApplicationIcon(it),
                            profile = prefs.appThermalProfile(it.packageName)
                        )
                    }
                    .sortedBy { it.label.lowercase() }

                main.post {
                    if (!isAdded) return@post
                    allApps.clear()
                    allApps.addAll(launchableApps)
                    filterAndDisplay()
                }
            }
        }

        private fun filterAndDisplay() {
            val screen = preferenceScreen ?: return
            screen.removeAll()

            val filtered = if (currentQuery.isEmpty()) {
                allApps
            } else {
                allApps.filter {
                    it.label.lowercase().contains(currentQuery) ||
                        it.packageName.lowercase().contains(currentQuery)
                }
            }

            for (app in filtered) {
                val pref = Preference(requireContext()).apply {
                    key = app.packageName
                    title = app.label
                    summary = getProfileLabel(app.profile)
                    icon = app.icon
                    isIconSpaceReserved = false
                    setOnPreferenceClickListener {
                        showProfilePicker(app, this)
                        true
                    }
                }
                screen.addPreference(pref)
            }
        }

        private fun showProfilePicker(app: AppItem, pref: Preference) {
            val entries = arrayOf(
                getString(R.string.hero_thermal_auto),
                getString(R.string.hero_thermal_ultra_cool),
                getString(R.string.hero_thermal_normal),
                getString(R.string.hero_thermal_normal_plus),
                getString(R.string.hero_thermal_performance),
                getString(R.string.hero_thermal_bypass)
            )
            val values = arrayOf(
                ThermalScenario.MODE_AUTO,
                ThermalScenario.MODE_ULTRA_COOL,
                ThermalScenario.MODE_NORMAL,
                ThermalScenario.MODE_NORMAL_PLUS,
                ThermalScenario.MODE_PERFORMANCE,
                ThermalScenario.MODE_BYPASS
            )
            val currentIndex = values.indexOf(app.profile).let { if (it >= 0) it else 0 }

            AlertDialog.Builder(requireContext())
                .setTitle(app.label)
                .setSingleChoiceItems(entries, currentIndex) { dialog, which ->
                    val selectedMode = values[which]
                    if (selectedMode == ThermalScenario.MODE_BYPASS) {
                        showBypassWarning(app, pref, dialog)
                    } else {
                        applyAppProfile(app, selectedMode, pref)
                        dialog.dismiss()
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        private fun showBypassWarning(app: AppItem, pref: Preference, parentDialog: DialogInterface) {
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.thermal_nolimits_title)
                .setMessage(R.string.thermal_nolimits_message)
                .setPositiveButton(R.string.thermal_nolimits_confirm) { _, _ ->
                    applyAppProfile(app, ThermalScenario.MODE_BYPASS, pref)
                    parentDialog.dismiss()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        private fun applyAppProfile(app: AppItem, mode: String, pref: Preference) {
            prefs.setAppThermalProfile(app.packageName, mode)
            app.profile = mode
            pref.summary = getProfileLabel(mode)
            EngineService.start(requireContext())
        }

        private fun getProfileLabel(mode: String): String =
            when (mode) {
                ThermalScenario.MODE_ULTRA_COOL -> getString(R.string.hero_thermal_ultra_cool)
                ThermalScenario.MODE_NORMAL -> getString(R.string.hero_thermal_normal)
                ThermalScenario.MODE_NORMAL_PLUS -> getString(R.string.hero_thermal_normal_plus)
                ThermalScenario.MODE_PERFORMANCE,
                ThermalScenario.MODE_GAME -> getString(R.string.hero_thermal_performance)
                ThermalScenario.MODE_BYPASS,
                ThermalScenario.MODE_NO_LIMITS -> getString(R.string.hero_thermal_bypass)
                else -> getString(R.string.app_profile_follow_global, getGlobalProfileLabel())
            }

        private fun getGlobalProfileLabel(): String =
            when (prefs.thermalMode) {
                ThermalScenario.MODE_ULTRA_COOL -> getString(R.string.hero_thermal_ultra_cool)
                ThermalScenario.MODE_NORMAL -> getString(R.string.hero_thermal_normal)
                ThermalScenario.MODE_NORMAL_PLUS -> getString(R.string.hero_thermal_normal_plus)
                ThermalScenario.MODE_PERFORMANCE,
                ThermalScenario.MODE_GAME -> getString(R.string.hero_thermal_performance)
                ThermalScenario.MODE_BYPASS,
                ThermalScenario.MODE_NO_LIMITS -> getString(R.string.hero_thermal_bypass)
                else -> getString(R.string.hero_thermal_auto)
            }

        override fun onDestroy() {
            super.onDestroy()
            worker.shutdownNow()
        }

        companion object {
            private const val MENU_SEARCH = 1001
            private const val MENU_RESET = 1002
        }
    }
}
