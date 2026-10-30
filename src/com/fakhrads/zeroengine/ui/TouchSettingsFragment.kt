/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui

import android.os.Bundle
import android.os.SystemProperties
import com.android.settingslib.widget.FooterPreference
import com.android.settingslib.widget.MainSwitchPreference
import com.android.settingslib.widget.SettingsBasePreferenceFragment
import com.fakhrads.zeroengine.R

class TouchSettingsFragment : SettingsBasePreferenceFragment() {

    companion object {
        const val PROP_TOUCH_WATERPROOF = "persist.sys.touch.waterproof"
        const val PROP_VENDOR_WATERPROOF = "persist.vendor.hostprocess.waterproof"
    }

    private lateinit var mainSwitch: MainSwitchPreference

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val screen = preferenceManager.createPreferenceScreen(requireContext())
        preferenceScreen = screen

        val isWaterproofEnabled = isWaterproofActive()

        mainSwitch = MainSwitchPreference(requireContext()).apply {
            key = "wet_touch_switch"
            title = getString(R.string.touch_waterproof_switch_title)
            isChecked = isWaterproofEnabled
            updateSummary(isWaterproofEnabled)
            addOnSwitchChangeListener { _, isChecked ->
                setWaterproof(isChecked)
                updateSummary(isChecked)
            }
        }
        screen.addPreference(mainSwitch)

        val footer = FooterPreference(requireContext()).apply {
            title = getString(R.string.touch_waterproof_footer)
            isSelectable = false
        }
        screen.addPreference(footer)
    }

    override fun onResume() {
        super.onResume()
        if (::mainSwitch.isInitialized) {
            val enabled = isWaterproofActive()
            if (mainSwitch.isChecked != enabled) {
                mainSwitch.isChecked = enabled
            }
            updateSummary(enabled)
        }
    }

    private fun isWaterproofActive(): Boolean {
        val sysProp = SystemProperties.get(PROP_TOUCH_WATERPROOF, "")
        if (sysProp.isNotEmpty()) {
            return sysProp.toBoolean()
        }
        return SystemProperties.getBoolean(PROP_VENDOR_WATERPROOF, false)
    }

    private fun setWaterproof(enabled: Boolean) {
        val valueStr = enabled.toString()
        runCatching {
            SystemProperties.set(PROP_TOUCH_WATERPROOF, valueStr)
        }
        runCatching {
            SystemProperties.set(PROP_VENDOR_WATERPROOF, valueStr)
        }
    }

    private fun updateSummary(enabled: Boolean) {
        mainSwitch.summary = if (enabled) {
            getString(R.string.touch_waterproof_switch_summary_on)
        } else {
            getString(R.string.touch_waterproof_switch_summary_off)
        }
    }
}
