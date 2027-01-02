/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.capture

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.widget.Toast
import com.fakhrads.zeroengine.R

/**
 * Asks for the screen capture consent that the replay buffer and the recorder need, then hands the
 * token to [CaptureService]. On ROM builds where ZeroEngine holds CAPTURE_VIDEO_OUTPUT, SystemUI
 * auto-grants full-display capture immediately without a share/cast picker dialog.
 */
class CaptureActivity : Activity() {

    private var activeMode: String = CaptureService.MODE_REPLAY

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestProjection(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        requestProjection(intent)
    }

    private fun requestProjection(launchIntent: Intent?) {
        activeMode = launchIntent?.getStringExtra(EXTRA_MODE) ?: CaptureService.MODE_REPLAY
        val manager = getSystemService(MediaProjectionManager::class.java)
        if (manager == null) {
            Toast.makeText(this, getString(R.string.overlay_capture_unavailable), Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val captureIntent =
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        startActivityForResult(captureIntent, REQUEST)
    }

    @Deprecated("The projection intent is only available through startActivityForResult")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST) {
            finish()
            return
        }
        if (resultCode == RESULT_OK && data != null) {
            CaptureService.start(this, resultCode, data, activeMode)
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
