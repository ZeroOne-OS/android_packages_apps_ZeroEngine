/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.danmaku

import android.content.ComponentName
import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import com.fakhrads.zeroengine.engine.EnginePrefs

class DanmakuManager private constructor(private val context: Context) {

    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val prefs = EnginePrefs(context)

    private var danmakuView: DanmakuView? = null
    private var isGameActive = false
    private var activeGamePkg: String? = null
    private var headsUpBefore: Int? = null

    companion object {
        private const val TAG = "DanmakuManager"

        @Volatile
        private var instance: DanmakuManager? = null

        fun init(context: Context): DanmakuManager =
            instance ?: synchronized(this) {
                instance ?: DanmakuManager(context.applicationContext).also {
                    instance = it
                    it.ensureListenerEnabled()
                }
            }

        fun get(): DanmakuManager? = instance
    }

    /**
     * Ensures DanmakuListenerService is authorized in NotificationManager and enabled_notification_listeners.
     */
    fun ensureListenerEnabled() {
        try {
            val comp = ComponentName(context, DanmakuListenerService::class.java)
            val nm = context.getSystemService(android.app.NotificationManager::class.java)
            try {
                nm?.setNotificationListenerAccessGranted(comp, true)
            } catch (_: Throwable) {
                try {
                    val m = nm?.javaClass?.getMethod(
                        "setNotificationListenerAccessGranted",
                        ComponentName::class.java,
                        Boolean::class.javaPrimitiveType
                    )
                    m?.invoke(nm, comp, true)
                } catch (_: Throwable) {}
            }

            val cr = context.contentResolver
            val compStr = comp.flattenToString()
            val current = Settings.Secure.getString(cr, "enabled_notification_listeners") ?: ""
            if (!current.contains(compStr)) {
                val updated = if (current.isEmpty()) compStr else "$current:$compStr"
                Settings.Secure.putString(cr, "enabled_notification_listeners", updated)
                Log.i(TAG, "Added DanmakuListenerService to enabled_notification_listeners")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register notification listener in secure settings", e)
        }
    }

    fun onGameEntered(pkg: String) {
        main.post {
            isGameActive = true
            activeGamePkg = pkg
            NotificationRules.applyPrefs(prefs, pkg)

            if (prefs.blockHeadsUp || prefs.danmakuEnabled) {
                suppressHeadsUp(true)
            }

            if (prefs.danmakuEnabled) {
                attachOverlay()
            }
        }
    }

    fun onGameLeft() {
        main.post {
            isGameActive = false
            activeGamePkg = null
            NotificationRules.clear()
            suppressHeadsUp(false)
            detachOverlay()
        }
    }

    fun setDanmakuEnabled(enabled: Boolean) {
        prefs.danmakuEnabled = enabled
        main.post {
            if (isGameActive) {
                if (enabled) {
                    attachOverlay()
                } else {
                    detachOverlay()
                }
            }
        }
    }

    fun postNotification(pkg: String, title: String, text: String) {
        if (!isGameActive || !prefs.danmakuEnabled) return
        // The per game allowlist is applied here; Android only has one global heads-up switch
        if (!NotificationRules.permits(pkg)) return
        if (pkg == activeGamePkg) return // Don't show notifications from the running game itself

        main.post {
            danmakuView?.addDanmaku(pkg, title, text)
        }
    }

    private fun suppressHeadsUp(suppress: Boolean) {
        try {
            val cr = context.contentResolver
            if (suppress) {
                if (headsUpBefore == null) {
                    headsUpBefore = Settings.Global.getInt(cr, "heads_up_notifications_enabled", 1)
                }
                Settings.Global.putInt(cr, "heads_up_notifications_enabled", 0)
                Log.i(TAG, "Heads-up notifications suppressed (was $headsUpBefore)")
            } else {
                val before = headsUpBefore ?: 1
                headsUpBefore = null
                Settings.Global.putInt(cr, "heads_up_notifications_enabled", before)
                Log.i(TAG, "Heads-up notifications restored to $before")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to update heads_up_notifications_enabled", e)
        }
    }

    private fun attachOverlay() {
        if (danmakuView != null) return
        try {
            val view = DanmakuView(context)
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                title = "ZeroEngineDanmaku"
                setTrustedOverlay()
            }
            windowManager.addView(view, params)
            danmakuView = view
            Log.i(TAG, "Danmaku overlay attached")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to attach Danmaku overlay", e)
        }
    }

    private fun detachOverlay() {
        val view = danmakuView ?: return
        danmakuView = null
        try {
            view.clear()
            windowManager.removeView(view)
            Log.i(TAG, "Danmaku overlay detached")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to remove Danmaku overlay", e)
        }
    }
}
