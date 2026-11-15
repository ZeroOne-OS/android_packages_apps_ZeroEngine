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
import android.window.WindowContainerToken
import android.window.WindowContainerTransaction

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

    /**
     * The launchable apps that can go in a window, as package to label, by label. A package
     * manager call per app, so not for the main thread.
     */
    fun launchableApps(): List<Pair<String, String>> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
            .map { it.activityInfo.packageName }
            .distinct()
            .filter { it != context.packageName }
            .mapNotNull { pkg ->
                runCatching { pkg to pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrNull()
            }
            .sortedBy { it.second.lowercase() }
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
     * Shows "Freeform" in the recents menu of Pixel Launcher. The system hands those launches to
     * LMOFreeform, like the floating apps opened here.
     */
    fun enableFreeform() {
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
