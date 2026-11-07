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
 * always restored: a crash while it is applied leaves every app at that size. Some games detect it
 * and some letterbox instead of upscaling.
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
        val ok = runCatching { setSize(windowManager, target.x, target.y) }.getOrDefault(false)
        if (ok) {
            applied = true
            current = scale
            Log.i(TAG, "Display forced to ${target.x}x${target.y} for scale $scale")
        }
        return ok
    }

    fun restore() {
        val original = saved ?: return
        val windowManager = service()
        if (windowManager != null) {
            runCatching { setSize(windowManager, original.x, original.y) }
                .onFailure { Log.w(TAG, "Cannot restore the display size", it) }
        }
        saved = null
        applied = false
        current = 1f
    }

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
            .getOrDefault(false)

    private companion object {
        const val TAG = "ZeroEngineResolution"
    }
}
