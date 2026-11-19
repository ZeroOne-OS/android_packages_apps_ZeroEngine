/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.overlay

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.AudioManager
import android.os.Handler
import android.os.PowerManager
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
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
    private var coolingBarFill: View? = null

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
        main.post { hideScreen(animate = false) }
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
            updateCoolingBar(celsius)
            return
        }
        val palette = OverlayPalette.of(context)
        val blurEnabled = runCatching { windowManager.isCrossWindowBlurEnabled }.getOrDefault(false)
        val messages = context.resources.getStringArray(R.array.heat_guard_messages)
        val cardWidth = minOf(dp(336), context.resources.displayMetrics.widthPixels - dp(40))

        val cardAlpha = if (blurEnabled) CARD_ALPHA_BLUR else CARD_ALPHA_SOLID
        val topSurface = palette.blendWith(palette.surfaceContainerHigh, EMBER, 0.10f)
        val cardBackground =
            GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    palette.shaded(topSurface, cardAlpha),
                    palette.shaded(palette.surface, cardAlpha),
                ),
            ).apply {
                cornerRadius = dp(32).toFloat()
                setStroke(dp(1), CARD_STROKE)
            }

        val column =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(26), dp(30), dp(26), dp(24))
                background = cardBackground
                elevation = dp(24).toFloat()
                outlineProvider = ViewOutlineProvider.BACKGROUND
                clipToOutline = true
            }

        // Glowing ember badge behind the flame icon
        val badge =
            FrameLayout(context).apply {
                background =
                    GradientDrawable().apply {
                        gradientType = GradientDrawable.RADIAL_GRADIENT
                        gradientRadius = dp(42).toFloat()
                        colors = intArrayOf(EMBER_GLOW_INNER, EMBER_GLOW_MID, 0x00000000)
                    }
                val ring =
                    View(context).apply {
                        background =
                            GradientDrawable().apply {
                                shape = GradientDrawable.OVAL
                                setColor(EMBER_RING_FILL)
                                setStroke(dp(1), EMBER_RING_STROKE)
                            }
                    }
                addView(ring, FrameLayout.LayoutParams(dp(60), dp(60), Gravity.CENTER))
                addView(
                    text("🔥", 34f, palette.onSurface),
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER,
                    ),
                )
            }
        column.addView(badge, LinearLayout.LayoutParams(dp(84), dp(84)))

        val titleView =
            text(context.getString(R.string.heat_guard_title), 22f, palette.onSurface, bold = true)
                .apply { letterSpacing = -0.02f }
        column.addView(titleView, spaced(12))

        val message =
            text(messages.random(), 14.5f, palette.onSurfaceVariant).apply {
                setLineSpacing(dp(3).toFloat(), 1f)
                setPadding(dp(6), 0, dp(6), 0)
            }
        column.addView(message, spaced(8))

        // Thermal readout pill + live cooling progress bar
        val temp = text(line, 13.5f, EMBER_TEXT, bold = true)
        val fill =
            View(context).apply {
                background =
                    GradientDrawable(
                        GradientDrawable.Orientation.LEFT_RIGHT,
                        intArrayOf(EMBER, EMBER_WARM),
                    ).apply { cornerRadius = dp(3).toFloat() }
            }
        val barTrack =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                weightSum = 1f
                background =
                    GradientDrawable().apply {
                        cornerRadius = dp(3).toFloat()
                        setColor(TRACK_BG)
                    }
                outlineProvider = ViewOutlineProvider.BACKGROUND
                clipToOutline = true
                addView(fill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, coolingFraction(celsius)))
            }
        val statusPill =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(16), dp(12), dp(16), dp(12))
                background =
                    GradientDrawable().apply {
                        cornerRadius = dp(18).toFloat()
                        setColor(palette.shaded(palette.surface, 0x99))
                        setStroke(dp(1), EMBER_PILL_STROKE)
                    }
                addView(temp)
                addView(
                    barTrack,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(5)).apply {
                        topMargin = dp(10)
                    },
                )
            }
        column.addView(
            statusPill,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(20) },
        )

        val buttonFill =
            GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(palette.shaded(palette.primaryContainer, 0xCC))
                setStroke(dp(1), palette.shaded(palette.primary, 0x4D))
            }
        val button =
            text(context.getString(R.string.heat_guard_emergency), 14.5f, palette.onPrimaryContainer, bold = true).apply {
                minHeight = dp(48)
                setPadding(dp(20), dp(12), dp(20), dp(12))
                background =
                    RippleDrawable(
                        ColorStateList.valueOf(palette.shaded(palette.onPrimaryContainer, 0x33)),
                        buttonFill,
                        null,
                    )
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    snooze()
                }
            }
        column.addView(
            button,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(18) },
        )

        val root =
            FrameLayout(context).apply {
                setBackgroundColor(if (blurEnabled) SCRIM_BLUR else SCRIM_SOLID)
                // Everything under it stays untouched while it shows
                isClickable = true
                alpha = 0f
                addView(
                    column,
                    FrameLayout.LayoutParams(cardWidth, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER),
                )
            }
        column.scaleX = 0.93f
        column.scaleY = 0.93f
        column.translationY = dp(14).toFloat()

        val params =
            WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                        WindowManager.LayoutParams.FLAG_BLUR_BEHIND,
                    PixelFormat.TRANSLUCENT,
                )
                .apply {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    blurBehindRadius = dp(BLUR_RADIUS_DP)
                    title = "ZeroEngine heat guard"
                }
        try {
            windowManager.addView(root, params)
            screen = root
            tempText = temp
            coolingBarFill = fill
            root.animate().alpha(1f).setDuration(220L).start()
            column
                .animate()
                .scaleX(1f)
                .scaleY(1f)
                .translationY(0f)
                .setDuration(280L)
                .setInterpolator(DecelerateInterpolator(2f))
                .start()
        } catch (e: RuntimeException) {
            Log.e(TAG, "Cannot show the overheat screen", e)
        }
    }

    private fun updateCoolingBar(celsius: Float) {
        val fill = coolingBarFill ?: return
        val lp = fill.layoutParams as? LinearLayout.LayoutParams ?: return
        lp.weight = coolingFraction(celsius)
        fill.layoutParams = lp
    }

    private fun coolingFraction(celsius: Float): Float =
        ((TRIGGER_C - celsius) / (TRIGGER_C - RELEASE_C)).coerceIn(0.08f, 1f)

    private fun hideScreen(animate: Boolean = true) {
        val view = screen ?: return
        screen = null
        tempText = null
        coolingBarFill = null
        view.animate().cancel()
        if (!animate || !view.isAttachedToWindow) {
            runCatching { windowManager.removeView(view) }
            return
        }
        view
            .animate()
            .alpha(0f)
            .setDuration(160L)
            .withEndAction { runCatching { windowManager.removeView(view) } }
            .start()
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

        // Frosted glass backdrop and warm thermal accents
        private const val BLUR_RADIUS_DP = 32
        private const val SCRIM_BLUR = 0x8C07090C.toInt()
        private const val SCRIM_SOLID = 0xDC07090C.toInt()
        private const val CARD_ALPHA_BLUR = 0xD8
        private const val CARD_ALPHA_SOLID = 0xF5
        private const val CARD_STROKE = 0x2EFFFFFF
        private const val EMBER = 0xFFFF5E3A.toInt()
        private const val EMBER_WARM = 0xFFFFB26B.toInt()
        private const val EMBER_TEXT = 0xFFFFA577.toInt()
        private const val EMBER_GLOW_INNER = 0x52FF6A33
        private const val EMBER_GLOW_MID = 0x20FF3B30
        private const val EMBER_RING_FILL = 0x22FF6A33
        private const val EMBER_RING_STROKE = 0x55FF8A5C
        private const val EMBER_PILL_STROKE = 0x38FF7A45
        private const val TRACK_BG = 0x24FFFFFF
    }
}
