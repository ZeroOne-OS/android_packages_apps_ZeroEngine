/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity
import com.android.settingslib.collapsingtoolbar.R as ToolbarR
import com.android.settingslib.widget.SettingsBasePreferenceFragment
import com.fakhrads.zeroengine.R

class AboutActivity : CollapsingToolbarBaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(ToolbarR.id.content_frame, AboutFragment())
                .commit()
        }
    }

    class AboutFragment : SettingsBasePreferenceFragment() {

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            val context = requireContext()
            val screen = preferenceManager.createPreferenceScreen(context)
            val version =
                context.packageManager.getPackageInfo(context.packageName, 0).versionName

            screen.addPreference(
                Preference(context).apply {
                    title = getString(R.string.app_name)
                    summary = getString(R.string.about_version, version)
                    isIconSpaceReserved = false
                    setOnPreferenceClickListener {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SOURCE_URL)))
                        true
                    }
                }
            )

            val credits =
                PreferenceCategory(context).apply { title = getString(R.string.credits_title) }
            screen.addPreference(credits)
            credits.addPreference(
                Preference(context).apply {
                    title = getString(R.string.credits_author)
                    summary = getString(R.string.credits_author_summary)
                    isSelectable = false
                    isIconSpaceReserved = false
                }
            )
            credits.addPreference(
                Preference(context).apply {
                    title = getString(R.string.credits_grewal)
                    summary = getString(R.string.credits_grewal_summary)
                    isSelectable = false
                    isIconSpaceReserved = false
                }
            )

            preferenceScreen = screen
        }
    }

    companion object {
        private const val SOURCE_URL = "https://github.com/fakhrads/android_packages_apps_ZeroEngine"
    }
}
