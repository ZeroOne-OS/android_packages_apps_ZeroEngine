/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.floating

import android.app.ActivityManager
import android.app.ActivityManager.RunningTaskInfo
import android.app.ActivityOptions
import android.app.ActivityTaskManager
import android.app.WindowConfiguration
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import android.window.WindowContainerToken
import android.window.WindowContainerTransaction
import kotlin.math.roundToInt

/** An app open in a floating window, where it is and whether it can be seen. */
data class FloatingTask(
    val taskId: Int,
    val pkg: String,
    val minimized: Boolean,
    val bounds: Rect = Rect(),
    val visible: Boolean = true,
    val token: WindowContainerToken? = null,
)

/**
 * Opens apps in floating (freeform) windows that stay above the game, and moves them around.
 * Starting a task that stays on top is only allowed for the system uid, which ZeroEngine runs as.
 */
class FloatingWindows(private val context: Context) {

    private val activityManager = context.getSystemService(ActivityManager::class.java)
    private val windowManager = context.getSystemService(WindowManager::class.java)
    // Tasks this app minimized; they are freeform tasks behind the game
    private val minimized = mutableSetOf<Int>()

    /** Opens [pkg] in a floating window via LMOFreeform. */
    fun open(pkg: String) {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg)
        val cls = launchIntent?.component?.className ?: ""
        val intent = Intent("com.libremobileos.freeform.START_FREEFORM").apply {
            setPackage("com.libremobileos.freeform")
            putExtra("packageName", pkg)
            if (cls.isNotEmpty()) {
                putExtra("activityName", cls)
            }
        }
        context.sendBroadcast(intent)
    }

    /** The floating windows, the minimized ones included. */
    fun tasks(): List<FloatingTask> {
        val freeform = freeformTasks()
        minimized.retainAll(freeform.map { it.taskId }.toSet())
        return freeform.mapNotNull { task ->
            val pkg = task.baseActivity?.packageName ?: task.topActivity?.packageName ?: return@mapNotNull null
            FloatingTask(
                task.taskId,
                pkg,
                task.taskId in minimized,
                Rect(task.configuration.windowConfiguration.bounds),
                task.isVisible,
                task.token,
            )
        }
    }

    /** Moves the window behind the game; [restore] brings it back. */
    fun minimize(taskId: Int) {
        val task = find(taskId) ?: return
        apply(WindowContainerTransaction().setAlwaysOnTop(task.token, false).reorder(task.token, false))
        minimized.add(taskId)
    }

    fun restore(taskId: Int) {
        val task = find(taskId) ?: return
        apply(WindowContainerTransaction().setAlwaysOnTop(task.token, true).reorder(task.token, true))
        minimized.remove(taskId)
    }

    /** Moves or resizes a window; the frame calls this for every step of a drag. */
    fun setBounds(token: WindowContainerToken, bounds: Rect) {
        apply(WindowContainerTransaction().setBounds(token, bounds))
    }

    /** The other way to set the bounds, for when the transaction leaves the window where it was. */
    fun resizeTask(taskId: Int, bounds: Rect) {
        try {
            ActivityTaskManager.getService()
                .resizeTask(taskId, bounds, ActivityTaskManager.RESIZE_MODE_USER)
        } catch (e: Exception) {
            Log.e(TAG, "Cannot resize task $taskId", e)
        }
    }

    /** Turns the window into a normal full screen app, which then leaves the game. */
    fun fullscreen(taskId: Int) {
        val task = find(taskId) ?: return
        apply(
            WindowContainerTransaction()
                .setAlwaysOnTop(task.token, false)
                .setWindowingMode(task.token, WindowConfiguration.WINDOWING_MODE_FULLSCREEN)
                .setBounds(task.token, Rect())
                .reorder(task.token, true)
        )
        minimized.remove(taskId)
    }

    fun close(taskId: Int) {
        try {
            ActivityTaskManager.getService().removeTask(taskId)
        } catch (e: Exception) {
            Log.e(TAG, "Cannot close task $taskId", e)
        }
        minimized.remove(taskId)
    }

    /** The launchable apps that can go in a window, by label. */
    fun launchableApps(): List<String> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
            .map { it.activityInfo.packageName }
            .distinct()
            .filter { it != context.packageName }
            .map { it to pm.getApplicationLabel(pm.getApplicationInfo(it, 0)).toString().lowercase() }
            .sortedBy { it.second }
            .map { it.first }
    }

    private fun freeformTasks(): List<RunningTaskInfo> =
        try {
            activityManager.getRunningTasks(MAX_TASKS).filter {
                it.configuration.windowConfiguration.windowingMode ==
                    WindowConfiguration.WINDOWING_MODE_FREEFORM
            }
        } catch (e: RuntimeException) {
            Log.e(TAG, "Cannot list the tasks", e)
            emptyList()
        }

    private fun find(taskId: Int) = freeformTasks().firstOrNull { it.taskId == taskId }

    private fun apply(transaction: WindowContainerTransaction) {
        try {
            ActivityTaskManager.getService().windowOrganizerController.applyTransaction(transaction)
        } catch (e: Exception) {
            Log.e(TAG, "Cannot change the window", e)
        }
    }

    /**
     * A phone-shaped window on the side of the screen, moved down a little for each window
     * already open so they do not cover each other.
     */
    private fun nextBounds(): Rect {
        val screen = windowManager.currentWindowMetrics.bounds
        val density = context.resources.displayMetrics.density
        val margin = (16 * density).roundToInt()
        val step = (40 * density).roundToInt() * freeformTasks().size
        return if (screen.width() > screen.height()) {
            val height = (screen.height() * 0.82f).roundToInt()
            val width = (height * 0.56f).roundToInt()
            val top = (screen.height() - height) / 2
            val right = screen.right - margin - step
            Rect(right - width, top, right, top + height)
        } else {
            val width = (screen.width() * 0.86f).roundToInt()
            val height = (screen.height() * 0.5f).roundToInt()
            val left = (screen.width() - width) / 2
            val top = screen.top + (screen.height() * 0.12f).roundToInt() + step
            Rect(left, top, left + width, top + height)
        }
    }

    /**
     * Freeform windows need the window manager's support switched on. It takes effect at once
     * for launches; the window frame (caption) of the shell only appears after a reboot, which
     * is why the device also declares the freeform feature.
     */
    private fun enableFreeform() {
        val resolver = context.contentResolver
        if (Settings.Global.getInt(resolver, Settings.Global.DEVELOPMENT_ENABLE_FREEFORM_WINDOWS_SUPPORT, 0) == 0) {
            Settings.Global.putInt(resolver, Settings.Global.DEVELOPMENT_ENABLE_FREEFORM_WINDOWS_SUPPORT, 1)
        }
    }

    companion object {
        private const val TAG = "ZeroEngineFloating"
        private const val MAX_TASKS = 20
    }
}
