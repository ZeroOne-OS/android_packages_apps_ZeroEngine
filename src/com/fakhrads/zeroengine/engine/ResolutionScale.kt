/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.engine

import android.content.Context
import android.graphics.Point
import android.util.Log

/**
 * A smaller render resolution for one game, restored when it leaves.
 *
 * This shrinks the whole display through the window manager, which is why it is off by default and
 * always restored. The window manager keeps a forced size across a reboot, so a mark on disk says
 * one is applied and [repairLeaked] undoes it for an engine that died before its restore. Some
 * games detect the smaller size and some letterbox instead of upscaling.
 */
class ResolutionScale(context: Context) {

    private val app = context.applicationContext
    private var saved: Point? = null
    private var applied = false

    /** The scale currently applied, 1.0 when the display is untouched. */
    var current: Float = 1f
        private set

    fun apply(scale: Float): Boolean {
        if (scale >= 0.99f) {
            restore()
            return false
        }
        val windowManager = service() ?: return false
        val size = currentSize(windowManager) ?: return false
        if (saved == null) saved = size
        val base = saved ?: return false
        // Even numbers, because a half pixel is refused by the window manager
        val target =
            Point(
                ((base.x * scale).toInt() / 2 * 2).coerceAtLeast(320),
                ((base.y * scale).toInt() / 2 * 2).coerceAtLeast(320),
            )
        // The mark is on disk before the size changes, never after: the engine can die in between
        store().edit().putBoolean(KEY_FORCED, true).commit()
        val ok = setSize(windowManager, target.x, target.y)
        if (ok) {
            applied = true
            current = scale
            Log.i(TAG, "Display forced to ${target.x}x${target.y} for scale $scale")
        } else if (!applied) {
            store().edit().remove(KEY_FORCED).apply()
        }
        return ok
    }

    fun restore() {
        val original = saved ?: return
        val windowManager = service()
        if (windowManager != null && setSize(windowManager, original.x, original.y)) {
            store().edit().remove(KEY_FORCED).apply()
        } else {
            // The mark stays, so the next engine start tries again
            Log.w(TAG, "Cannot restore the display size")
        }
        saved = null
        applied = false
        current = 1f
    }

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

    fun isApplied(): Boolean = applied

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
