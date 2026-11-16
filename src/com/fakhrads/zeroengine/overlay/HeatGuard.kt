/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.overlay

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Handler
import android.os.PowerManager
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.engine.EnginePrefs
import java.io.File
import java.util.Locale

/**
 * Overheat protection, as HyperOS has it: when the back of the phone stays at [TRIGGER_C] or
 * more, everything stops. The app in front is sent home, so whatever was heating the phone stops
 * drawing, and a screen covers it until the phone is back under [RELEASE_C].
 *
 * The temperature is the skin sensor (quiet_therm), the one mi_thermald's scenarios step on. The
 * battery temperature stands in on a phone without it. Nothing is shown during a call, ringing
 * included: the screen would cover the call, and a call is not something to stop. An emergency
 * button lifts the screen for [SNOOZE_MS].
 *
 * The engine thread polls, and only while the screen is on: a read is one sysfs file every
 * [POLL_MS]. The window is added and removed on the main thread.
 */
class HeatGuard(
    private val context: Context,
    private val prefs: EnginePrefs,
    private val engine: Handler,
    private val main: Handler,
) {
    private val power = context.getSystemService(PowerManager::class.java)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val skinPath: File? by lazy { findSkinZone() }

    // Engine thread
    private var running = false
    private var hotReads = 0
    private var hot = false
    private var snoozedUntil = 0L

    // Main thread
    private var screen: View? = null
    private var tempText: TextView? = null

    private val poll =
        object : Runnable {
            override fun run() {
                check()
                engine.postDelayed(this, POLL_MS)
            }
        }

    /** Starts or stops the watch to follow the switch; on the engine thread. */
    fun sync() {
        val enabled = prefs.heatGuard
        if (enabled && !running) {
            running = true
            engine.post(poll)
        } else if (!enabled && running) {
            running = false
            engine.removeCallbacks(poll)
            cool()
        }
    }

    fun stop() {
        running = false
        engine.removeCallbacks(poll)
        main.post { hideScreen() }
    }

    private fun check() {
        if (!power.isInteractive) return
        val celsius = read() ?: return
        if (!hot) {
            hotReads = if (celsius >= TRIGGER_C) hotReads + 1 else 0
            if (hotReads >= SUSTAINED_READS) overheat(celsius)
        } else if (celsius <= RELEASE_C) {
            cool()
        } else {
            showIfAllowed(celsius, sendHome = false)
        }
    }

    private fun overheat(celsius: Float) {
        hot = true
        Log.w(TAG, "Skin at $celsius C, stopping everything until it is under $RELEASE_C C")
        showIfAllowed(celsius, sendHome = true)
    }

    private fun cool() {
        if (hot) Log.i(TAG, "Cooled down, the phone is free again")
        hot = false
        hotReads = 0
        snoozedUntil = 0L
        main.post { hideScreen() }
    }

    private fun showIfAllowed(celsius: Float, sendHome: Boolean) {
        val blocked = inCall() || android.os.SystemClock.elapsedRealtime() < snoozedUntil
        main.post {
            if (blocked) {
                hideScreen()
                return@post
            }
            if (sendHome || screen == null) goHome()
            showScreen(celsius)
        }
    }

    // Any mode but normal is a call: ringing, a phone call, a VoIP or video call
    private fun inCall(): Boolean = audio.mode != AudioManager.MODE_NORMAL

    private fun goHome() {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
            .onFailure { Log.w(TAG, "Cannot go home", it) }
    }

    private fun read(): Float? {
        skinPath?.let { path ->
            runCatching { path.readText().trim().toInt() / 1000f }.getOrNull()?.let { return it }
        }
        val intent =
            context.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                ?: return null
        val tenths = intent.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        return if (tenths == Int.MIN_VALUE) null else tenths / 10f
    }

    private fun findSkinZone(): File? =
        File("/sys/class/thermal").listFiles { f -> f.name.startsWith("thermal_zone") }
            ?.firstOrNull { zone ->
                runCatching { File(zone, "type").readText().trim() == SKIN_ZONE }.getOrDefault(false)
            }
            ?.let { File(it, "temp") }

    // Main thread from here

    private fun showScreen(celsius: Float) {
        val line = context.getString(R.string.heat_guard_temp, format(celsius), format(RELEASE_C))
        screen?.let {
            tempText?.text = line
            return
        }
        val palette = OverlayPalette.of(context)
        val messages = context.resources.getStringArray(R.array.heat_guard_messages)
        val column =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(28), dp(28), dp(28), dp(24))
                background =
                    GradientDrawable().apply {
                        cornerRadius = dp(28).toFloat()
                        setColor(palette.surfaceContainerHigh)
                    }
            }
        column.addView(text("🔥", 48f, palette.onSurface))
        column.addView(
            text(context.getString(R.string.heat_guard_title), 22f, palette.onSurface, bold = true),
            spaced(12),
        )
        column.addView(text(messages.random(), 16f, palette.onSurfaceVariant), spaced(10))
        val temp = text(line, 14f, palette.primary, bold = true)
        column.addView(temp, spaced(16))
        val button =
            text(context.getString(R.string.heat_guard_emergency), 14f, palette.onPrimaryContainer, bold = true).apply {
                setPadding(dp(20), dp(12), dp(20), dp(12))
                background =
                    GradientDrawable().apply {
                        cornerRadius = dp(24).toFloat()
                        setColor(palette.primaryContainer)
                    }
                setOnClickListener { snooze() }
            }
        column.addView(button, spaced(20))

        val root =
            FrameLayout(context).apply {
                setBackgroundColor(SCRIM)
                // Everything under it stays untouched while it shows
                isClickable = true
                addView(
                    column,
                    FrameLayout.LayoutParams(dp(340), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER),
                )
            }
        val params =
            WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT,
                )
                .apply {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    title = "ZeroEngine heat guard"
                }
        try {
            windowManager.addView(root, params)
            screen = root
            tempText = temp
        } catch (e: RuntimeException) {
            Log.e(TAG, "Cannot show the overheat screen", e)
        }
    }

    private fun hideScreen() {
        val view = screen ?: return
        runCatching { windowManager.removeView(view) }
        screen = null
        tempText = null
    }

    private fun snooze() {
        hideScreen()
        Toast.makeText(context, R.string.heat_guard_snoozed, Toast.LENGTH_LONG).show()
        engine.post { snoozedUntil = android.os.SystemClock.elapsedRealtime() + SNOOZE_MS }
    }

    private fun text(value: String, sp: Float, color: Int, bold: Boolean = false) =
        TextView(context).apply {
            text = value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            setTextColor(color)
            gravity = Gravity.CENTER
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun spaced(top: Int) =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(top) }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private fun format(celsius: Float) = String.format(Locale.getDefault(), "%.1f °C", celsius)

    companion object {
        private const val TAG = "ZeroEngineHeatGuard"
        private const val SKIN_ZONE = "quiet_therm"
        // The back of the phone. A long Mobile Legends match on Balanced peaked at 45.9 C, so a
        // normal match stays just under it
        const val TRIGGER_C = 46f
        const val RELEASE_C = 43f
        // Three reads in a row, so a short spike from a launch does not stop the phone
        private const val SUSTAINED_READS = 3
        private const val POLL_MS = 5_000L
        private const val SNOOZE_MS = 2 * 60_000L
        private const val SCRIM = 0xE6000000.toInt()
    }
}
