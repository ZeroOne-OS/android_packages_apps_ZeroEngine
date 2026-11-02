/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceViewHolder
import androidx.preference.SwitchPreferenceCompat
import com.android.settingslib.widget.GroupSectionDividerMixin
import com.android.settingslib.widget.SettingsBasePreferenceFragment
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.floating.FloatingWindows
import com.fakhrads.zeroengine.games.GameRegistry
import com.fakhrads.zeroengine.games.Profile
import com.fakhrads.zeroengine.kprofiles.KProfiles
import com.fakhrads.zeroengine.thermal.Temperatures
import com.fakhrads.zeroengine.thermal.ThermalScenario
import com.fakhrads.zeroengine.wifi.WifiPowerSave
import java.util.concurrent.Executors

class MainFragment : SettingsBasePreferenceFragment() {

    private lateinit var registry: GameRegistry
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var heroRef: HeroPreference? = null
    // Kept across rebuild(), so a new hero card does not flash empty values
    private var lastTemperatures = Temperatures.Summary(null, null, null)

    // The temperatures on the hero card, read off the main thread while the screen is open
    private val heroRefresh =
        object : Runnable {
            override fun run() {
                val appContext = context?.applicationContext ?: return
                worker.execute {
                    val summary = Temperatures.summary(appContext)
                    main.post {
                        if (!isResumed) return@post
                        lastTemperatures = summary
                        heroRef?.setTemperatures(summary)
                        main.postDelayed(this, HERO_REFRESH_MS)
                    }
                }
            }
        }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setHasOptionsMenu(true)
        // Same store as EnginePrefs, which the engine reads
        preferenceManager.setStorageDeviceProtected()
        preferenceManager.sharedPreferencesName = EnginePrefs.NAME
        registry = GameRegistry(requireContext())
        rebuild()
    }

    override fun onResume() {
        super.onResume()
        if (::registry.isInitialized) rebuild()
        main.post(heroRefresh)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(heroRefresh)
    }

    override fun onDestroy() {
        super.onDestroy()
        worker.shutdownNow()
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        menu.add(0, MENU_TOUCH_SETTINGS, 0, R.string.touch_settings_title)
        menu.add(0, MENU_TEST, 1, R.string.touch_test_title)
        menu.add(0, MENU_DEBUG, 2, R.string.debug_title)
        menu.add(0, MENU_ABOUT, 3, R.string.about_title)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        val activity =
            when (item.itemId) {
                MENU_TOUCH_SETTINGS -> TouchSettingsActivity::class.java
                MENU_TEST -> TouchTestActivity::class.java
                MENU_DEBUG -> DebugActivity::class.java
                MENU_ABOUT -> AboutActivity::class.java
                else -> return super.onOptionsItemSelected(item)
            }
        startActivity(Intent(requireContext(), activity))
        return true
    }

    // A section divider to the expressive adapter, so it keeps the card colors instead of
    // painting its own round background over them
    private class HeroPreference(context: Context, initial: Temperatures.Summary) :
        Preference(context), GroupSectionDividerMixin {
        init {
            layoutResource = R.layout.preference_zeroengine_hero
            isSelectable = false
        }

        @Volatile private var temperatures = initial

        fun update() {
            notifyChanged()
        }

        fun setTemperatures(summary: Temperatures.Summary) {
            temperatures = summary
            notifyChanged()
        }

        override fun onBindViewHolder(holder: PreferenceViewHolder) {
            super.onBindViewHolder(holder)
            val prefs = EnginePrefs(context)
            val kpMode = prefs.kprofilesMode
            val kpLabel =
                context.getString(
                    when (kpMode) {
                        KProfiles.MODE_COOL_BATTERY -> R.string.hero_kprofiles_cool_battery
                        KProfiles.MODE_BATTERY -> R.string.hero_kprofiles_battery
                        KProfiles.MODE_BALANCED -> R.string.hero_kprofiles_balanced
                        KProfiles.MODE_HIGH_PERFORMANCE -> R.string.hero_kprofiles_high_performance
                        KProfiles.MODE_ULTRA_HIGH_PERFORMANCE -> R.string.hero_kprofiles_ultra_performance
                        else -> R.string.hero_kprofiles_disabled
                    }
                )
            val thermalLabel =
                context.getString(
                    when (prefs.thermalMode) {
                        ThermalScenario.MODE_ULTRA_COOL -> R.string.hero_thermal_ultra_cool
                        ThermalScenario.MODE_NORMAL -> R.string.hero_thermal_normal
                        ThermalScenario.MODE_NORMAL_PLUS -> R.string.hero_thermal_normal_plus
                        ThermalScenario.MODE_PERFORMANCE,
                        ThermalScenario.MODE_GAME -> R.string.hero_thermal_performance
                        ThermalScenario.MODE_BYPASS,
                        ThermalScenario.MODE_NO_LIMITS -> R.string.hero_thermal_bypass
                        else -> R.string.hero_thermal_auto
                    }
                )
            val view = holder.itemView
            val unknown = context.getString(R.string.temp_unknown)
            view.findViewById<TextView>(R.id.hero_title)?.text =
                context.getString(R.string.hero_chip_kprofiles, kpLabel)
            view.findViewById<TextView>(R.id.hero_subtitle)?.setText(R.string.hero_status_subtitle)
            view.findViewById<TextView>(R.id.stat_thermal)?.text = thermalLabel
            view.findViewById<TextView>(R.id.stat_battery)?.text =
                Temperatures.format(temperatures.battery, unknown)
            view.findViewById<TextView>(R.id.stat_board)?.text =
                Temperatures.format(temperatures.board, unknown)
            view.findViewById<TextView>(R.id.stat_cpu)?.text =
                Temperatures.format(temperatures.cpu, unknown)
        }
    }

    private fun rebuild() {
        val context = requireContext()
        val pm = context.packageManager
        val screen = preferenceManager.createPreferenceScreen(context)

        // Top Hero Status Banner
        val hero = HeroPreference(context, lastTemperatures)
        heroRef = hero
        screen.addPreference(hero)

        // Kernel Profiles (KProfiles)
        val kprofiles = category(R.string.kprofiles_category_title)
        screen.addPreference(kprofiles)
        kprofiles.addPreference(
            ListPreference(context).apply {
                key = EnginePrefs.KEY_KPROFILES_MODE
                title = getString(R.string.kprofiles_mode_title)
                setEntries(R.array.kprofiles_mode_entries)
                setEntryValues(R.array.kprofiles_mode_values)
                setDefaultValue(KProfiles.MODE_BALANCED)
                summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
                isIconSpaceReserved = false
                isEnabled = KProfiles.isAvailable()
                setOnPreferenceChangeListener { _, _ ->
                    hero.update()
                    true
                }
            }
        )
        kprofiles.addPreference(
            footer(
                if (KProfiles.isAvailable()) R.string.kprofiles_mode_footer
                else R.string.kprofiles_unavailable_summary
            )
        )

        // Thermal Profile
        val thermal = category(R.string.thermal_category_title)
        screen.addPreference(thermal)
        thermal.addPreference(
            ListPreference(context).apply {
                key = EnginePrefs.KEY_THERMAL_MODE
                title = getString(R.string.thermal_mode_title)
                setEntries(R.array.thermal_mode_entries)
                entryValues =
                    arrayOf<CharSequence>(
                        ThermalScenario.MODE_AUTO,
                        ThermalScenario.MODE_ULTRA_COOL,
                        ThermalScenario.MODE_NORMAL,
                        ThermalScenario.MODE_NORMAL_PLUS,
                        ThermalScenario.MODE_PERFORMANCE,
                        ThermalScenario.MODE_BYPASS,
                    )
                setDefaultValue(ThermalScenario.MODE_AUTO)
                summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
                isIconSpaceReserved = false
                isEnabled = ThermalScenario.isAvailable()
                setOnPreferenceChangeListener { pref, value ->
                    if (value != ThermalScenario.MODE_BYPASS && value != ThermalScenario.MODE_NO_LIMITS) {
                        hero.update()
                        return@setOnPreferenceChangeListener true
                    }
                    AlertDialog.Builder(context)
                        .setTitle(R.string.thermal_nolimits_title)
                        .setMessage(R.string.thermal_nolimits_message)
                        .setPositiveButton(R.string.thermal_nolimits_confirm) { _, _ ->
                            (pref as ListPreference).value = ThermalScenario.MODE_BYPASS
                            hero.update()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                    false
                }
            }
        )
        thermal.addPreference(
            Preference(context).apply {
                title = getString(R.string.app_profiles_title)
                val count = EnginePrefs(context).configuredAppThermalCount()
                summary = if (count > 0) {
                    resources.getQuantityString(R.plurals.app_profiles_summary, count, count)
                } else {
                    getString(R.string.app_profiles_summary_none)
                }
                isIconSpaceReserved = false
                setOnPreferenceClickListener {
                    startActivity(Intent(context, AppProfilesActivity::class.java))
                    true
                }
            }
        )
        thermal.addPreference(
            Preference(context).apply {
                title = getString(R.string.temp_title)
                summary = getString(R.string.temp_summary)
                isIconSpaceReserved = false
                setOnPreferenceClickListener {
                    startActivity(Intent(context, TemperatureActivity::class.java))
                    true
                }
            }
        )
        thermal.addPreference(
            footer(
                if (ThermalScenario.isAvailable()) R.string.thermal_mode_footer
                else R.string.thermal_unavailable_summary
            )
        )

        // Power & Charging
        val power = category(R.string.category_power_title)
        screen.addPreference(power)
        power.addPreference(
            Preference(context).apply {
                title = getString(R.string.bypass_charging_link_title)
                summary = getString(R.string.bypass_charging_link_summary)
                isIconSpaceReserved = false
                setOnPreferenceClickListener {
                    val intent = Intent().apply {
                        component = ComponentName(
                            "dev.fakhrads.bypasscharging",
                            "dev.fakhrads.bypasscharging.MainActivity"
                        )
                    }
                    try {
                        startActivity(intent)
                    } catch (e: Exception) {
                        Toast.makeText(
                            context,
                            R.string.bypass_charging_not_installed,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    true
                }
            }
        )

        // Network / Gaming Low Latency
        val network = category(R.string.category_network_title)
        screen.addPreference(network)
        network.addPreference(
            SwitchPreferenceCompat(context).apply {
                key = EnginePrefs.KEY_WIFI_LOW_LATENCY
                title = getString(R.string.wifi_low_latency_title)
                summary = getString(R.string.wifi_low_latency_summary)
                setDefaultValue(false)
                isIconSpaceReserved = false
                setOnPreferenceChangeListener { _, newValue ->
                    val enabled = newValue as Boolean
                    WifiPowerSave.apply(context, enabled)
                    true
                }
            }
        )

        val overlay = category(R.string.overlay_category_title)
        screen.addPreference(overlay)
        overlay.addPreference(
            SwitchPreferenceCompat(context).apply {
                key = EnginePrefs.KEY_OVERLAY
                title = getString(R.string.overlay_enable_title)
                summary = getString(R.string.overlay_enable_summary)
                setDefaultValue(true)
                isIconSpaceReserved = false
            }
        )
        overlay.addPreference(
            SwitchPreferenceCompat(context).apply {
                key = EnginePrefs.KEY_AUTO_DND
                title = getString(R.string.auto_dnd_title)
                summary = getString(R.string.auto_dnd_summary)
                setDefaultValue(false)
                isIconSpaceReserved = false
            }
        )
        overlay.addPreference(
            SwitchPreferenceCompat(context).apply {
                key = EnginePrefs.KEY_AUTO_LOCK_STATUS_BAR
                title = getString(R.string.auto_lock_status_bar_title)
                summary = getString(R.string.auto_lock_status_bar_summary)
                setDefaultValue(false)
                isIconSpaceReserved = false
            }
        )
        overlay.addPreference(
            SwitchPreferenceCompat(context).apply {
                key = EnginePrefs.KEY_AUTO_LOCK_NAVIGATION
                title = getString(R.string.auto_lock_navigation_title)
                summary = getString(R.string.auto_lock_navigation_summary)
                setDefaultValue(false)
                isIconSpaceReserved = false
            }
        )
        overlay.addPreference(
            SwitchPreferenceCompat(context).apply {
                key = EnginePrefs.KEY_DANMAKU
                title = getString(R.string.danmaku_title)
                summary = getString(R.string.danmaku_summary)
                setDefaultValue(true)
                isIconSpaceReserved = false
            }
        )
        overlay.addPreference(
            SwitchPreferenceCompat(context).apply {
                key = EnginePrefs.KEY_BLOCK_HEADSUP
                title = getString(R.string.block_headsup_title)
                summary = getString(R.string.block_headsup_summary)
                setDefaultValue(true)
                isIconSpaceReserved = false
            }
        )
        overlay.addPreference(
            Preference(context).apply {
                title = getString(R.string.floating_apps_title)
                summary = getString(R.string.floating_apps_summary)
                isIconSpaceReserved = false
                setOnPreferenceClickListener {
                    showFloatingPicker()
                    true
                }
            }
        )

        val gamesCategory = category(R.string.games_category_title)
        screen.addPreference(gamesCategory)
        val games =
            registry.games().mapNotNull { (pkg, profile) ->
                appInfo(pm, pkg)?.let { it to profile }
            }
        if (games.isEmpty()) gamesCategory.addPreference(footer(R.string.no_games_summary))
        games
            .sortedBy { (app, _) -> label(pm, app) }
            .forEach { (app, profile) -> gamesCategory.addPreference(gameRow(pm, app, profile)) }
        gamesCategory.addPreference(
            Preference(context).apply {
                title = getString(R.string.add_game_title)
                isIconSpaceReserved = false
                setOnPreferenceClickListener {
                    showAppPicker()
                    true
                }
            }
        )
        gamesCategory.addPreference(
            SwitchPreferenceCompat(context).apply {
                title = getString(R.string.auto_detect_title)
                summary = getString(R.string.auto_detect_summary)
                isPersistent = false
                isChecked = registry.autoDetect
                isIconSpaceReserved = false
                setOnPreferenceChangeListener { _, value ->
                    registry.autoDetect = value as Boolean
                    true
                }
            }
        )

        preferenceScreen = screen
    }

    private fun gameRow(pm: PackageManager, app: ApplicationInfo, profile: Profile) =
        Preference(requireContext()).apply {
            title = label(pm, app)
            summary = getString(profileName(profile))
            icon = pm.getApplicationIcon(app)
            setOnPreferenceClickListener {
                startActivity(
                    Intent(requireContext(), GameActivity::class.java)
                        .putExtra(GameActivity.EXTRA_PACKAGE, app.packageName)
                )
                true
            }
        }

    private fun showAppPicker() {
        val context = requireContext()
        val pm = context.packageManager
        val games = registry.games().keys
        val candidates =
            pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
                .filter {
                    it.packageName !in games &&
                        it.packageName != context.packageName &&
                        pm.getLaunchIntentForPackage(it.packageName) != null
                }
                .sortedBy { label(pm, it) }

        val iconSize = (32 * resources.displayMetrics.density).toInt()
        val iconPadding = (12 * resources.displayMetrics.density).toInt()
        val adapter =
            object :
                ArrayAdapter<ApplicationInfo>(
                    context,
                    android.R.layout.select_dialog_item,
                    android.R.id.text1,
                    candidates,
                ) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val view = super.getView(position, convertView, parent)
                    val app = candidates[position]
                    view.findViewById<TextView>(android.R.id.text1).apply {
                        text = label(pm, app)
                        val icon =
                            pm.getApplicationIcon(app).apply { setBounds(0, 0, iconSize, iconSize) }
                        setCompoundDrawablesRelative(icon, null, null, null)
                        compoundDrawablePadding = iconPadding
                    }
                    return view
                }
            }

        AlertDialog.Builder(context)
            .setTitle(R.string.add_game_dialog_title)
            .setAdapter(adapter) { _, which ->
                registry.put(candidates[which].packageName, Profile.DEFAULT)
                rebuild()
            }
            .show()
    }

    /** Picks the apps pinned to the game panel's floating apps row. */
    private fun showFloatingPicker() {
        val context = requireContext()
        val pm = context.packageManager
        val prefs = EnginePrefs(context)
        val apps = FloatingWindows(context).launchableApps()
        val pinned = prefs.floatingApps.orEmpty().toMutableList()
        val labels =
            apps.map { app -> appInfo(pm, app)?.let { label(pm, it) } ?: app }.toTypedArray<CharSequence>()
        val checked = apps.map { it in pinned }.toBooleanArray()
        AlertDialog.Builder(context)
            .setTitle(R.string.floating_apps_title)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                if (isChecked) pinned.add(apps[which]) else pinned.remove(apps[which])
            }
            .setPositiveButton(android.R.string.ok) { _, _ -> prefs.floatingApps = pinned }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun category(title: Int) =
        PreferenceCategory(requireContext()).apply {
            this.title = getString(title)
            isIconSpaceReserved = false
        }

    private fun footer(text: Int) =
        Preference(requireContext()).apply {
            summary = getString(text)
            isSelectable = false
            isIconSpaceReserved = false
        }

    companion object {
        private const val MENU_TOUCH_SETTINGS = 0
        private const val MENU_TEST = 1
        private const val MENU_DEBUG = 2
        private const val MENU_ABOUT = 3
        private const val HERO_REFRESH_MS = 3000L

        fun profileName(profile: Profile) =
            when (profile) {
                Profile.PERFORMANCE -> R.string.profile_performance
                Profile.BALANCED -> R.string.profile_balanced
                Profile.BATTERY -> R.string.profile_battery
            }

        fun appInfo(pm: PackageManager, pkg: String): ApplicationInfo? =
            try {
                pm.getApplicationInfo(pkg, 0)
            } catch (e: PackageManager.NameNotFoundException) {
                null
            }

        fun label(pm: PackageManager, app: ApplicationInfo) = pm.getApplicationLabel(app).toString()
    }
}
