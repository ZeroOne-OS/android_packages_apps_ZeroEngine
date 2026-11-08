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
    @Volatile private var isGameActive = false
    private var activeGamePkg: String? = null

    companion object {
        private const val TAG = "DanmakuManager"
        private const val HEADS_UP = "heads_up_notifications_enabled"

        @Volatile
        private var instance: DanmakuManager? = null

        fun init(context: Context): DanmakuManager =
            instance ?: synchronized(this) {
                instance ?: DanmakuManager(context.applicationContext).also {
                    instance = it
                    it.grantAccessOnce()
                }
            }

        fun get(): DanmakuManager? = instance
    }

    /**
     * Binds or unbinds the notification listener, and keeps it in step with what is actually needed.
     *
     * The listener wakes for every notification posted by every app, pulls the title and the message
     * out of each one, and then throws it away unless a game is on screen and danmaku is on. Left
     * bound it is the biggest thing this app does all day; the last dropbox put it above the engine
     * itself. So it is bound only while it has something to deliver, and released the moment the
     * game ends or danmaku is switched off.
     */
    fun syncListener() {
        val wanted = isGameActive && prefs.danmakuEnabled
        setListenerEnabled(wanted)
    }

    /**
     * Puts this service on the notification listener list, once, and never takes it off.
     *
     * Whether the listener is granted access belongs to the feature, not to the moment: the list
     * survives reboots, so revoking it when a game ends would leave nothing to grant back on the
     * next launch, and the setting would be rewritten on every game. Revoking it would also blind
     * the free form reply, which reads the active notifications through this service. Going quiet is
     * [setListenerEnabled]'s job, and that is done by leaving the list.
     */
    private fun grantAccessOnce() {
        val comp = ComponentName(context, DanmakuListenerService::class.java)
        val compStr = comp.flattenToString()
        try {
            val cr = context.contentResolver
            val current = Settings.Secure.getString(cr, "enabled_notification_listeners") ?: ""
            val names = current.split(':').filter { it.isNotEmpty() }
            if (names.none { it.equals(compStr, ignoreCase = true) }) {
                Settings.Secure.putString(
                    cr,
                    "enabled_notification_listeners",
                    (names + compStr).joinToString(":"),
                )
                Log.i(TAG, "Listener listed")
            }
            runCatching {
                context.getSystemService(android.app.NotificationManager::class.java)
                    ?.setNotificationListenerAccessGranted(comp, true)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Cannot grant notification listener access", e)
        }
    }

    private fun setListenerEnabled(enabled: Boolean) {
        val comp = ComponentName(context, DanmakuListenerService::class.java)
        val compStr = comp.flattenToString()
        val cr = context.contentResolver
        try {
            val current = Settings.Secure.getString(cr, "enabled_notification_listeners") ?: ""
            val names = current.split(':').filter { it.isNotEmpty() }
            val listed = names.any { it.equals(compStr, ignoreCase = true) }
            if (listed == enabled) return
            val updated = if (enabled) names + compStr else names.filterNot { it.equals(compStr, true) }
            Settings.Secure.putString(cr, "enabled_notification_listeners", updated.joinToString(":"))
            Log.i(TAG, if (enabled) "Listener bound" else "Listener released")
        } catch (e: Exception) {
            Log.e(TAG, "Cannot change enabled_notification_listeners", e)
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
            syncListener()
        }
    }

    fun onGameLeft() {
        main.post {
            isGameActive = false
            activeGamePkg = null
            NotificationRules.clear()
            suppressHeadsUp(false)
            detachOverlay()
            syncListener()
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
            syncListener()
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
                // Only the first suppression records the value: a second one would record our own 0
                if (prefs.headsUpBefore == null) {
                    prefs.headsUpBefore = Settings.Global.getInt(cr, HEADS_UP, 1)
                }
                Settings.Global.putInt(cr, HEADS_UP, 0)
                Log.i(TAG, "Heads-up notifications suppressed (was ${prefs.headsUpBefore})")
            } else {
                // Nothing recorded means nothing was suppressed, so there is nothing to put back:
                // writing a default here used to turn heads-up on for someone who had it off
                val before = prefs.headsUpBefore ?: return
                Settings.Global.putInt(cr, HEADS_UP, before)
                prefs.headsUpBefore = null
                Log.i(TAG, "Heads-up notifications restored to $before")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to update $HEADS_UP", e)
        }
    }

    /**
     * Puts back a heads-up setting that an earlier run suppressed and never restored. The engine
     * has just started, so no game is in front and whatever is recorded is left over; a game that
     * is in front is picked up again by the engine and suppresses it again.
     */
    fun restoreStaleHeadsUp() {
        main.post { if (!isGameActive) suppressHeadsUp(false) }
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
