/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.capture

import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.widget.Toast
import com.fakhrads.zeroengine.R

/**
 * Asks for the screen capture consent that the replay buffer and the recorder need, then hands the
 * token to [CaptureService]. Nothing is captured before the user agrees.
 *
 * The consent has to come from an activity, and an activity cannot be drawn inside the game's task,
 * so tapping Record or the replay buffer does move the game off screen for as long as the dialog is
 * up. What must not happen is staying there: the task the tool was asked from is remembered and put
 * back in front as soon as the answer is in, whatever the answer was, so the user lands in the same
 * game they were playing.
 */
class CaptureActivity : Activity() {

    private var returnTask = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        returnTask = intent?.getIntExtra(EXTRA_TASK, -1) ?: -1
        val manager = getSystemService(MediaProjectionManager::class.java)
        if (manager == null) {
            Toast.makeText(this, getString(R.string.overlay_capture_unavailable), Toast.LENGTH_SHORT).show()
            close()
            return
        }
        startActivityForResult(manager.createScreenCaptureIntent(), REQUEST)
    }

    @Deprecated("The projection intent is only available through startActivityForResult")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST) {
            close()
            return
        }
        val mode = intent?.getStringExtra(EXTRA_MODE) ?: CaptureService.MODE_REPLAY
        if (resultCode == RESULT_OK && data != null) {
            CaptureService.start(this, resultCode, data, mode)
            Toast.makeText(this, getString(R.string.overlay_capture_running), Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, getString(R.string.overlay_capture_denied), Toast.LENGTH_SHORT).show()
        }
        close()
    }

    /** Back to the game first, then out of the way: the other order flashes the launcher. */
    private fun close() {
        returnToTask()
        finish()
    }

    private fun returnToTask() {
        val task = returnTask
        if (task <= 0) return
        runCatching {
            getSystemService(ActivityManager::class.java)
                ?.moveTaskToFront(task, ActivityManager.MOVE_TASK_NO_USER_ACTION)
        }
    }

    companion object {
        private const val REQUEST = 41
        private const val EXTRA_MODE = "mode"
        private const val EXTRA_TASK = "task"

        fun replay(context: android.content.Context, task: Int) =
            open(context, CaptureService.MODE_REPLAY, task)

        fun record(context: android.content.Context, task: Int) =
            open(context, CaptureService.MODE_RECORD, task)

        private fun open(context: android.content.Context, mode: String, task: Int) {
            runCatching {
                context.startActivity(
                    Intent(context, CaptureActivity::class.java)
                        .putExtra(EXTRA_MODE, mode)
                        .putExtra(EXTRA_TASK, task)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }
}
