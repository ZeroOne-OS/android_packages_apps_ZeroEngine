/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.overlay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Handler
import android.os.PowerManager
import android.os.SystemClock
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
 * Overheat protection, as HyperOS has it: when the battery stays at [EnginePrefs.heatGuardTriggerC]
 * or more, everything stops. The app in front is sent home, so whatever was heating the phone stops
 * drawing, and a screen covers it until the battery cools down to [EnginePrefs.heatGuardReleaseC].
 *
 * The temperature comes directly from the battery sensor (BatteryManager.EXTRA_TEMPERATURE), so
 * transient SoC/skin spikes do not trigger false alarms while the battery is still cool. Nothing is
 * shown during a call, ringing included: the screen would cover the call, and a call is not
 * something to stop. An emergency button asks for confirmation before lifting the screen for
 * [SNOOZE_MS].
 *
 * The engine thread polls, and only while the screen is on. The window is added and removed on the
 * main thread.
 */
class HeatGuard(
    private val appContext: Context,
    private val context: Context,
    private val prefs: EnginePrefs,
    private val engine: Handler,
    private val main: Handler,
) {
    private val power = appContext.getSystemService(PowerManager::class.java)
    private val audio = appContext.getSystemService(AudioManager::class.java)
    private val windowManager = context.getSystemService(WindowManager::class.java)

    // Engine thread
    private var running = false
    private var receiverRegistered = false
    private var hotReads = 0
    private var hot = false
    private var snoozedUntil = 0L
    private var lastBroadcastTemp: Float? = null

    // Main thread
    private var screen: FrameLayout? = null
    private var tempText: TextView? = null
    private var coolingBarFill: View? = null
    private var confirmLayer: View? = null
    private var confirmBodyText: TextView? = null
    private var lastCelsius: Float = TRIGGER_C

    private val batteryReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                parseBatteryIntent(intent)?.let { lastBroadcastTemp = it }
                if (running) check()
            }
        }

    private val poll =
        object : Runnable {
            override fun run() {
                if (!running) return
                runCatching { check() }
                    .onFailure { Log.e(TAG, "HeatGuard check failed", it) }
                engine.postDelayed(this, POLL_MS)
            }
        }

    /** Starts, stops, or re-evaluates thresholds to follow preferences; on the engine thread. */
    fun sync() {
        val enabled = prefs.heatGuard
        if (enabled && !running) {
            running = true
            registerBatteryReceiver()
            engine.removeCallbacks(poll)
            engine.post(poll)
        } else if (!enabled && running) {
            running = false
            unregisterBatteryReceiver()
            engine.removeCallbacks(poll)
            cool()
        } else if (enabled && running) {
            // Thresholds may have been raised or lowered; clear snooze and re-evaluate at once
            snoozedUntil = 0L
            runCatching { check() }
                .onFailure { Log.e(TAG, "HeatGuard sync check failed", it) }
        }
    }

    /** Re-evaluates immediately when the screen turns on, or hides stale overlay when screen turns off. */
    fun onScreenChanged(interactive: Boolean) {
        if (!running) return
        if (!interactive) {
            main.post { hideScreen(animate = false) }
            return
        }
        runCatching { check() }
            .onFailure { Log.e(TAG, "HeatGuard screen-on check failed", it) }
    }

    fun stop() {
        running = false
        unregisterBatteryReceiver()
        engine.removeCallbacks(poll)
        main.post { hideScreen(animate = false) }
    }

    private fun registerBatteryReceiver() {
        if (receiverRegistered) return
        runCatching {
            val sticky =
                appContext.registerReceiver(
                    batteryReceiver,
                    IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                    null,
                    engine,
                    Context.RECEIVER_NOT_EXPORTED,
                )
            parseBatteryIntent(sticky)?.let { lastBroadcastTemp = it }
            receiverRegistered = true
        }.onFailure { Log.w(TAG, "Cannot register battery receiver", it) }
    }

    private fun unregisterBatteryReceiver() {
        if (!receiverRegistered) return
        receiverRegistered = false
        runCatching { appContext.unregisterReceiver(batteryReceiver) }
    }

    private fun triggerC(): Float = prefs.heatGuardTriggerC.toFloat()

    private fun releaseC(): Float = prefs.heatGuardReleaseC.toFloat()

    private fun check() {
        val celsius = readBatteryTemp() ?: return
        val trigger = triggerC()
        val release = releaseC()
        if (!power.isInteractive) {
            // Keep tracking cooldown while asleep; if already cool, release state cleanly
            if (hot && celsius <= release) cool()
            return
        }
        if (!hot) {
            hotReads = if (celsius >= trigger) hotReads + 1 else 0
            if (hotReads >= SUSTAINED_READS) overheat(celsius, trigger, release)
        } else if (celsius <= release) {
            cool()
        } else {
            showIfAllowed(celsius, trigger, release, sendHome = false)
        }
    }

    private fun overheat(celsius: Float, trigger: Float, release: Float) {
        hot = true
        Log.w(TAG, "Battery at $celsius C (>= $trigger C), stopping everything until <= $release C")
        showIfAllowed(celsius, trigger, release, sendHome = true)
    }

    private fun cool() {
        if (hot) Log.i(TAG, "Cooled down, the phone is free again")
        hot = false
        hotReads = 0
        snoozedUntil = 0L
        main.post { hideScreen() }
    }

    private fun showIfAllowed(celsius: Float, trigger: Float, release: Float, sendHome: Boolean) {
        val blocked = inCall() || SystemClock.elapsedRealtime() < snoozedUntil
        main.post {
            if (blocked) {
                hideScreen()
                return@post
            }
            if (sendHome || screen == null) goHome()
            showScreen(celsius, trigger, release)
        }
    }

    // Only pause during an actual phone call or ringing; do not let game voice chat (MODE_IN_COMMUNICATION)
    // silently disable overheat protection.
    private fun inCall(): Boolean {
        val mode = audio?.mode ?: AudioManager.MODE_NORMAL
        return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_RINGTONE
    }

    private fun goHome() {
        runCatching {
            appContext.startActivity(
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
            .onFailure { Log.w(TAG, "Cannot go home", it) }
    }

    /** Reads the battery temperature in Celsius from sticky/live broadcast, with direct sysfs fallback. */
    private fun readBatteryTemp(): Float? {
        val sticky =
            runCatching {
                appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            }.getOrNull()
        parseBatteryIntent(sticky)?.let {
            lastBroadcastTemp = it
            return it
        }
        readBatteryTempSysfs()?.let { return it }
        return lastBroadcastTemp
    }

    private fun parseBatteryIntent(intent: Intent?): Float? {
        intent ?: return null
        val tenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        if (tenths == Int.MIN_VALUE) return null
        val celsius = tenths / 10f
        return if (celsius > MIN_VALID_C && celsius < MAX_VALID_C) celsius else null
    }

    private fun readBatteryTempSysfs(): Float? =
        runCatching {
            val tenths = File(BATTERY_TEMP_SYSFS).readText().trim().toInt()
            val celsius = tenths / 10f
            if (celsius > MIN_VALID_C && celsius < MAX_VALID_C) celsius else null
        }.getOrNull()

    // Main thread from here

    private fun showScreen(celsius: Float, trigger: Float, release: Float) {
        lastCelsius = celsius
        val line = context.getString(R.string.heat_guard_temp, format(celsius), format(release))
        screen?.let {
            tempText?.text = line
            updateCoolingBar(celsius, trigger, release)
            confirmBodyText?.text = context.getString(R.string.heat_guard_confirm_body, format(celsius))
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
                addView(
                    fill,
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, coolingFraction(celsius, trigger, release)),
                )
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
                    it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    showEmergencyConfirm(palette)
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

        val flags =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                if (blurEnabled) WindowManager.LayoutParams.FLAG_BLUR_BEHIND else 0
        val params =
            WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    flags,
                    PixelFormat.TRANSLUCENT,
                )
                .apply {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    if (blurEnabled) blurBehindRadius = dp(BLUR_RADIUS_DP)
                    title = "ZeroEngine heat guard"
                    // Trusted system overlay so Settings/secure windows cannot hide overheat protection
                    setTrustedOverlay()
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

    /** Shows an in-overlay confirmation dialog before allowing the 2-minute emergency bypass. */
    private fun showEmergencyConfirm(palette: OverlayPalette) {
        val root = screen ?: return
        if (confirmLayer != null) return

        val dialogWidth = minOf(dp(304), context.resources.displayMetrics.widthPixels - dp(56))
        val dialogBg =
            GradientDrawable().apply {
                cornerRadius = dp(26).toFloat()
                setColor(palette.shaded(palette.surfaceContainerHigh, 0xFA))
                setStroke(dp(1), EMBER_PILL_STROKE)
            }

        val dialogCard =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(22), dp(24), dp(22), dp(20))
                background = dialogBg
                elevation = dp(32).toFloat()
                isClickable = true
                outlineProvider = ViewOutlineProvider.BACKGROUND
                clipToOutline = true
            }

        val confirmTitle =
            text(context.getString(R.string.heat_guard_confirm_title), 18f, palette.onSurface, bold = true)
        dialogCard.addView(confirmTitle)

        val confirmBody =
            text(
                    context.getString(R.string.heat_guard_confirm_body, format(lastCelsius)),
                    13.5f,
                    palette.onSurfaceVariant,
                )
                .apply { setLineSpacing(dp(3).toFloat(), 1f) }
        confirmBodyText = confirmBody
        dialogCard.addView(confirmBody, spaced(10))

        val cancelBg =
            GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(palette.shaded(palette.surface, 0xCC))
                setStroke(dp(1), CARD_STROKE)
            }
        val cancelBtn =
            text(context.getString(R.string.heat_guard_confirm_cancel), 13.5f, palette.onSurface, bold = true).apply {
                minHeight = dp(44)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background =
                    RippleDrawable(
                        ColorStateList.valueOf(palette.shaded(palette.onSurface, 0x26)),
                        cancelBg,
                        null,
                    )
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    dismissEmergencyConfirm()
                }
            }

        val proceedBg =
            GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(EMBER)
            }
        val proceedBtn =
            text(context.getString(R.string.heat_guard_confirm_proceed), 13.5f, 0xFFFFFFFF.toInt(), bold = true).apply {
                minHeight = dp(44)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background =
                    RippleDrawable(
                        ColorStateList.valueOf(0x44FFFFFF),
                        proceedBg,
                        null,
                    )
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    snooze()
                }
            }

        val actions =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(
                    cancelBtn,
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(8)
                    },
                )
                addView(
                    proceedBtn,
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = dp(8)
                    },
                )
            }
        dialogCard.addView(
            actions,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(20) },
        )

        val backdrop =
            FrameLayout(context).apply {
                setBackgroundColor(CONFIRM_SCRIM)
                isClickable = true
                // Lift entire confirm layer above the main card (elevation 24dp) so ViewGroup
                // Z-ordering draws the scrim and dialogCard cleanly in front of column.
                elevation = dp(40).toFloat()
                outlineProvider = null
                alpha = 0f
                setOnClickListener { dismissEmergencyConfirm() }
                addView(
                    dialogCard,
                    FrameLayout.LayoutParams(dialogWidth, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER),
                )
            }
        dialogCard.scaleX = 0.92f
        dialogCard.scaleY = 0.92f

        root.addView(
            backdrop,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        backdrop.bringToFront()
        confirmLayer = backdrop
        backdrop.animate().alpha(1f).setDuration(160L).start()
        dialogCard
            .animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(200L)
            .setInterpolator(DecelerateInterpolator(2f))
            .start()
    }

    private fun dismissEmergencyConfirm() {
        val layer = confirmLayer ?: return
        val root = screen
        confirmLayer = null
        confirmBodyText = null
        layer.animate().cancel()
        layer
            .animate()
            .alpha(0f)
            .setDuration(140L)
            .withEndAction { root?.removeView(layer) }
            .start()
    }

    private fun updateCoolingBar(celsius: Float, trigger: Float, release: Float) {
        val fill = coolingBarFill ?: return
        val lp = fill.layoutParams as? LinearLayout.LayoutParams ?: return
        lp.weight = coolingFraction(celsius, trigger, release)
        fill.layoutParams = lp
    }

    private fun coolingFraction(celsius: Float, trigger: Float, release: Float): Float {
        val span = (trigger - release).coerceAtLeast(1f)
        return ((trigger - celsius) / span).coerceIn(0.08f, 1f)
    }

    private fun hideScreen(animate: Boolean = true) {
        val view = screen ?: return
        screen = null
        tempText = null
        coolingBarFill = null
        confirmLayer = null
        confirmBodyText = null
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
        const val TRIGGER_C = EnginePrefs.HEAT_GUARD_TRIGGER_DEFAULT.toFloat()
        const val RELEASE_C = EnginePrefs.HEAT_GUARD_RELEASE_DEFAULT.toFloat()
        private const val MIN_VALID_C = 0f
        private const val MAX_VALID_C = 100f
        private const val BATTERY_TEMP_SYSFS = "/sys/class/power_supply/battery/temp"
        // Two consecutive reads confirm overheat within ~3–6 s without false single-sample spikes
        private const val SUSTAINED_READS = 2
        private const val POLL_MS = 3_000L
        private const val SNOOZE_MS = 2 * 60_000L

        // Frosted glass backdrop and warm thermal accents
        private const val BLUR_RADIUS_DP = 32
        private const val SCRIM_BLUR = 0x8C07090C.toInt()
        private const val SCRIM_SOLID = 0xDC07090C.toInt()
        private const val CONFIRM_SCRIM = 0x99000000.toInt()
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
