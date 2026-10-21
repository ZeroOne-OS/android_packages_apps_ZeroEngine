/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity
import com.android.settingslib.collapsingtoolbar.R as ToolbarR
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.engine.EngineService
import com.fakhrads.zeroengine.touch.Backend
import com.fakhrads.zeroengine.touch.Touch

class MainActivity : CollapsingToolbarBaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Touch.attach(this)
        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(ToolbarR.id.content_frame, MainFragment())
                .commit()
        }
        EngineService.start(this)
        checkTouch()
    }

    private fun checkTouch() {
        Thread {
                val backend = Touch.backend
                val available = Touch.isAvailable()
                val alternative =
                    if (available) null
                    else Touch.alternativesTo(backend).firstOrNull { Touch.isAvailable(it) }
                runOnUiThread {
                    if (!available && !isFinishing && !isDestroyed) {
                        showTouchError(backend, alternative)
                    }
                }
            }
            .start()
    }

    private fun showTouchError(backend: Backend, alternative: Backend?) {
        val builder =
            AlertDialog.Builder(this)
                .setTitle(
                    when (backend) {
                        Backend.HAL -> R.string.touch_hal_error_title
                        Backend.SYSFS -> R.string.touch_sysfs_error_title
                    }
                )
                .setMessage(
                    when (backend) {
                        Backend.HAL -> R.string.touch_hal_error_message
                        Backend.SYSFS -> R.string.touch_sysfs_error_message
                    }
                )
                .setPositiveButton(R.string.retry) { _, _ -> checkTouch() }
                .setNegativeButton(android.R.string.cancel, null)
        alternative?.let {
            builder.setNeutralButton(
                when (it) {
                    Backend.HAL -> R.string.touch_use_hal
                    Backend.SYSFS -> R.string.touch_use_sysfs
                }
            ) { _, _ ->
                Touch.backend = it
                Toast.makeText(this, R.string.touch_backend_switched, Toast.LENGTH_SHORT).show()
                checkTouch()
            }
        }
        builder.show()
    }
}
