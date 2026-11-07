/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.capture

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.widget.Toast
import com.fakhrads.zeroengine.R

/**
 * Asks for the screen capture consent that the replay buffer and the recorder need, then hands the
 * token to [CaptureService]. Nothing is captured before the user agrees.
 */
class CaptureActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val manager = getSystemService(MediaProjectionManager::class.java)
        if (manager == null) {
            Toast.makeText(this, getString(R.string.overlay_capture_unavailable), Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        startActivityForResult(manager.createScreenCaptureIntent(), REQUEST)
    }

    @Deprecated("The projection intent is only available through startActivityForResult")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST) {
            finish()
            return
        }
        val mode = intent?.getStringExtra(EXTRA_MODE) ?: CaptureService.MODE_REPLAY
        if (resultCode == RESULT_OK && data != null) {
            CaptureService.start(this, resultCode, data, mode)
            Toast.makeText(this, getString(R.string.overlay_capture_running), Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, getString(R.string.overlay_capture_denied), Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    companion object {
        private const val REQUEST = 41
        private const val EXTRA_MODE = "mode"

        fun replay(context: android.content.Context) = open(context, CaptureService.MODE_REPLAY)

        fun record(context: android.content.Context) = open(context, CaptureService.MODE_RECORD)

        private fun open(context: android.content.Context, mode: String) {
            runCatching {
                context.startActivity(
                    Intent(context, CaptureActivity::class.java)
                        .putExtra(EXTRA_MODE, mode)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }
}
