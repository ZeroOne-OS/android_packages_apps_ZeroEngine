/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui

import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import androidx.appcompat.app.AlertDialog
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.SwitchPreferenceCompat
import com.android.settingslib.widget.SettingsBasePreferenceFragment
import com.android.settingslib.widget.SliderPreference
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.games.GameModes
import com.fakhrads.zeroengine.games.GameRegistry
import com.fakhrads.zeroengine.games.Profile
import com.fakhrads.zeroengine.touch.Touch

class GameFragment : SettingsBasePreferenceFragment() {

    private lateinit var pkg: String
    private lateinit var registry: GameRegistry
    private lateinit var prefs: EnginePrefs

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        pkg = requireArguments().getString(ARG_PACKAGE)!!
        registry = GameRegistry(requireContext())
        prefs = EnginePrefs(requireContext())
        setHasOptionsMenu(true)
        preferenceManager.setStorageDeviceProtected()
        preferenceManager.sharedPreferencesName = EnginePrefs.NAME
        buildScreen()
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        menu.add(0, MENU_RESET, 0, R.string.reset_title).apply {
            setIcon(R.drawable.ic_reset)
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId != MENU_RESET) return super.onOptionsItemSelected(item)
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.reset_title)
            .setMessage(R.string.reset_message)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                prefs.reset(pkg)
                buildScreen()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        return true
    }

    private fun buildScreen() {
        val context = requireContext()
        val screen = preferenceManager.createPreferenceScreen(context)

        val profile = registry.profile(pkg) ?: Profile.DEFAULT
        screen.addPreference(
            ListPreference(context).apply {
                key = KEY_PROFILE
                title = getString(R.string.profile_title)
                entries =
                    Profile.entries
                        .map<Profile, CharSequence> { getString(MainFragment.profileName(it)) }
                        .toTypedArray()
                entryValues = Profile.entries.map<Profile, CharSequence> { it.name }.toTypedArray()
                isPersistent = false
                value = profile.name
                summary = profileSummary(profile)
                isIconSpaceReserved = false
                setOnPreferenceChangeListener { pref, value ->
                    val chosen = Profile.valueOf(value as String)
                    registry.put(pkg, chosen)
                    pref.summary = profileSummary(chosen)
                    true
                }
            }
        )

        val touch = PreferenceCategory(context).apply { title = getString(R.string.touch_category_title) }
        screen.addPreference(touch)

        val touchSwitch =
            SwitchPreferenceCompat(context).apply {
                key = EnginePrefs.touchKey(pkg)
                title = getString(R.string.touch_game_mode_title)
                summary = getString(R.string.touch_game_mode_summary)
                setDefaultValue(true)
                isIconSpaceReserved = false
            }
        touch.addPreference(touchSwitch)

        val expertSwitch =
            SwitchPreferenceCompat(context).apply {
                key = EnginePrefs.expertKey(pkg)
                title = getString(R.string.expert_mode_title)
                summary = getString(R.string.expert_mode_summary)
                setDefaultValue(false)
                isIconSpaceReserved = false
            }
        touch.addPreference(expertSwitch)

        val presetSlider = slider(EnginePrefs.expertPresetKey(pkg), R.string.expert_preset_title, Touch.EXPERT_RANGE)
        touch.addPreference(presetSlider)

        val labels =
            mapOf(
                Touch.UP_THRESHOLD to R.string.tune_up_threshold,
                Touch.TOLERANCE to R.string.tune_tolerance,
                Touch.AIM_SENSITIVITY to R.string.tune_aim_sensitivity,
                Touch.TAP_STABILITY to R.string.tune_tap_stability,
                Touch.EDGE_FILTER to R.string.tune_edge_filter,
            )
        val manual =
            Touch.TUNING.map { (mode, range) ->
                slider(EnginePrefs.tuneKey(pkg, mode), labels.getValue(mode), range).also {
                    touch.addPreference(it)
                }
            }

        var touchOn = prefs.touchGameMode(pkg)
        var expertOn = prefs.isExpert(pkg)
        fun updateEnabled() {
            expertSwitch.isEnabled = touchOn
            presetSlider.isEnabled = touchOn && expertOn
            manual.forEach { it.isEnabled = touchOn && !expertOn }
        }
        updateEnabled()
        touchSwitch.setOnPreferenceChangeListener { _, value ->
            touchOn = value as Boolean
            updateEnabled()
            true
        }
        expertSwitch.setOnPreferenceChangeListener { _, value ->
            expertOn = value as Boolean
            updateEnabled()
            true
        }

        screen.addPreference(
            Preference(context).apply {
                title = getString(R.string.remove_game_title)
                summary = getString(R.string.remove_game_summary)
                isIconSpaceReserved = false
                setOnPreferenceClickListener {
                    AlertDialog.Builder(context)
                        .setTitle(R.string.remove_game_title)
                        .setMessage(R.string.remove_game_message)
                        .setPositiveButton(R.string.remove_game_confirm) { _, _ ->
                            registry.remove(pkg)
                            requireActivity().finish()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                    true
                }
            }
        )

        preferenceScreen = screen
    }

    private fun slider(key: String, title: Int, range: Touch.Range) =
        SliderPreference(requireContext()).apply {
            this.key = key
            this.title = getString(title)
            min = range.min
            max = range.max
            sliderIncrement = 1
            setTickVisible(true)
            // The fragment's store: the preference has no manager of its own until it is added
            value = EnginePrefs.store(requireContext()).getInt(key, range.def)
            setDefaultValue(range.def)
            isIconSpaceReserved = false
        }

    private fun profileSummary(profile: Profile) =
        when (profile) {
            Profile.PERFORMANCE -> getString(R.string.profile_performance_summary)
            Profile.BALANCED -> getString(R.string.profile_balanced_summary)
            Profile.BATTERY -> getString(R.string.profile_battery_summary, GameModes.BATTERY_FPS)
        }

    companion object {
        private const val ARG_PACKAGE = "package"
        private const val KEY_PROFILE = "profile"
        private const val MENU_RESET = 1

        fun forPackage(pkg: String) =
            GameFragment().apply { arguments = Bundle().apply { putString(ARG_PACKAGE, pkg) } }
    }
}
