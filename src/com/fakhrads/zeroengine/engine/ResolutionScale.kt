/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.engine

import android.content.Context
import android.graphics.Point
import android.util.Log

/**
 * Cleans up after the old render scale, which shrank the whole display through the window
 * manager. The render scale is now per game through GameManager (see GameModes), but the window
 * manager keeps a forced size across a reboot, so a phone whose engine died with a scaled game in
 * front still has one. Kept for one more release so that phone is put right.
 */
class ResolutionScale(context: Context) {

    private val app = context.applicationContext

    /** Undo a forced size left by an engine that died in a game, before any game is tuned. */
    fun repairLeaked() {
        if (!store().getBoolean(KEY_FORCED, false)) return
        val windowManager = service()
        val size = windowManager?.let(::currentSize)
        if (windowManager != null && size != null && setSize(windowManager, size.x, size.y)) {
            store().edit().remove(KEY_FORCED).apply()
            Log.i(TAG, "Put back the display size a game left behind")
        } else {
            Log.w(TAG, "Cannot put back the display size a game left behind")
        }
    }

    private fun store() = EnginePrefs.store(app)

    private fun service(): Any? =
        runCatching {
                // Hidden but present on every AOSP build; reflection keeps the typecheck honest
                val global = Class.forName("android.view.WindowManagerGlobal")
                val instance = global.getMethod("getWindowManagerService").invoke(null)
                instance
            }
            .onFailure { Log.w(TAG, "No window manager service", it) }
            .getOrNull()

    private fun currentSize(windowManager: Any): Point? =
        runCatching {
                val method = windowManager.javaClass.getMethod("getInitialDisplaySize", Int::class.javaPrimitiveType, Point::class.java)
                val point = Point()
                method.invoke(windowManager, 0, point)
                if (point.x > 0 && point.y > 0) point else null
            }
            .getOrNull()

    private fun setSize(windowManager: Any, width: Int, height: Int): Boolean =
        runCatching {
                val method =
                    windowManager.javaClass.getMethod(
                        "setForcedDisplaySize",
                        Int::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType,
                    )
                method.invoke(windowManager, 0, width, height)
                true
            }
            .onFailure { Log.w(TAG, "Cannot set the display size", it) }
            .getOrDefault(false)

    private companion object {
        const val TAG = "ZeroEngineResolution"
        // Set while the display runs at a size this class forced
        const val KEY_FORCED = "resolution_forced"
    }
}
