/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.engine

import android.app.ActivityManager
import android.app.ActivityManager.RunningTaskInfo
import android.app.ActivityTaskManager
import android.app.TaskStackListener
import android.app.WindowConfiguration
import android.content.Context
import android.os.Handler
import android.os.RemoteException
import android.util.Log
import android.view.Display

/** The app in the foreground, its task, and the app that started that task. */
data class Foreground(val pkg: String, val taskId: Int, val base: String? = null)

/**
 * Reports the app in the foreground: the top visible task that fills the screen. Floating
 * (freeform) windows and picture-in-picture do not count, so an app opened in a window over a
 * game leaves the game in the foreground, as the framework's game session does too.
 */
class ForegroundWatcher(
    context: Context,
    private val handler: Handler,
    private val onChange: (Foreground?) -> Unit,
) {
    private val activityManager = context.getSystemService(ActivityManager::class.java)
    private var registered = false

    private val check = Runnable { onChange(top()) }

    private val listener =
        object : TaskStackListener() {
            override fun onTaskStackChanged() = schedule()

            override fun onTaskMovedToFront(taskInfo: RunningTaskInfo) = schedule()

            override fun onTaskRemoved(taskId: Int) = schedule()

            override fun onTaskFocusChanged(taskId: Int, focused: Boolean) = schedule()
        }

    fun start() {
        if (registered) return
        try {
            ActivityTaskManager.getService().registerTaskStackListener(listener)
            registered = true
        } catch (e: RemoteException) {
            Log.e(TAG, "Cannot watch the tasks", e)
        }
        schedule()
    }

    fun stop() {
        if (!registered) return
        handler.removeCallbacks(check)
        try {
            ActivityTaskManager.getService().unregisterTaskStackListener(listener)
        } catch (e: RemoteException) {
            Log.e(TAG, "Cannot stop watching the tasks", e)
        }
        registered = false
    }

    /** Checks again after the task changes settle, for example on a screen or lock change. */
    fun schedule() {
        handler.removeCallbacks(check)
        handler.postDelayed(check, SETTLE_MS)
    }

    private fun top(): Foreground? {
        val tasks =
            try {
                activityManager.getRunningTasks(MAX_TASKS)
            } catch (e: RuntimeException) {
                Log.e(TAG, "Cannot list the tasks", e)
                return null
            }
        val task =
            tasks.firstOrNull {
                // A floating app runs full screen on a virtual display of its own (LMOFreeform);
                // taken as the front task, it ended the game under the window opened over it
                it.displayId == Display.DEFAULT_DISPLAY &&
                    it.isVisible() &&
                    it.configuration.windowConfiguration.windowingMode !in FLOATING_MODES
            } ?: return null
        val pkg = task.topActivity?.packageName ?: task.baseActivity?.packageName ?: return null
        return Foreground(pkg, task.taskId, task.baseActivity?.packageName)
    }

    companion object {
        private const val TAG = "ZeroEngineForeground"
        private const val MAX_TASKS = 8
        // Task changes come in bursts (a launch reports several); check once they are done
        private const val SETTLE_MS = 150L
        private val FLOATING_MODES =
            setOf(WindowConfiguration.WINDOWING_MODE_FREEFORM, WindowConfiguration.WINDOWING_MODE_PINNED)
    }
}
