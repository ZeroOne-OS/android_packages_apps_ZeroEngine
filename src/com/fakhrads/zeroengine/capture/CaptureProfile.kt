/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.capture

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.util.Log

/**
 * Picks a size and a frame rate the hardware encoder actually advertises.
 *
 * The panel runs at 120 Hz, but `KEY_FRAME_RATE` is a hint and the virtual display can hand over
 * frames faster than the encoder drains them: at 1280x2772 a frame is 3.5 megapixels, and the
 * Qualcomm AVC encoder is rated at 75-113 fps for 1080p, so asking for 120 at full size yields a
 * file with 120 in its header and roughly half the frames in it.
 *
 * So the rate is checked against [MediaCodecInfo.VideoCapabilities] first. When the encoder cannot
 * hold the panel's rate at the panel's size, the size is dropped a step at a time before the rate is
 * given up, because a smooth clip at 960x2079 shows motion better than a full size clip that drops
 * every other frame.
 */
object CaptureProfile {

    private const val TAG = "ZeroEngineCapture"

    /**
     * Bits per pixel per second. At 1280x2772 and 120 fps this lands around 24 Mbps, which is the
     * rate the system recorder uses for the same panel; higher only buys file size on screen content.
     */
    private const val BITS_PER_PIXEL = 0.06

    /** Below this the clip is not worth recording at full size; the size gives way instead. */
    private const val MIN_GOOD_FPS = 90

    /** Used only when the encoder will not answer at all. */
    private const val DEFAULT_FPS = 60

    private const val MIN_BITRATE = 8_000_000
    private const val MAX_BITRATE = 48_000_000

    /** Steps tried when the full size cannot hold the requested rate. */
    private val SCALES = floatArrayOf(1f, 0.75f, 0.5f)

    data class Choice(
        val width: Int,
        val height: Int,
        val fps: Int,
        val bitRate: Int,
        /** True when neither the full size nor a smaller one could reach the requested rate. */
        val rateCapped: Boolean,
    )

    /**
     * @param wantFps the panel's current refresh rate, rounded.
     * @param wantWidth display width; it is made even and stepped down only if needed.
     */
    fun choose(mime: String, wantWidth: Int, wantHeight: Int, wantFps: Int): Choice {
        val capabilities = videoCapabilities(mime)
        val fps = wantFps.coerceIn(24, 240)

        if (capabilities == null) {
            // No encoder to ask, so keep the old behaviour rather than refuse to record
            val w = even(wantWidth)
            val h = even(wantHeight)
            Log.w(TAG, "No encoder capabilities for $mime, assuming ${DEFAULT_FPS}fps at ${w}x$h")
            return Choice(w, h, DEFAULT_FPS, bitRate(w, h, DEFAULT_FPS), rateCapped = fps > DEFAULT_FPS)
        }

        val fullWidth = even(wantWidth)
        val fullHeight = even(wantHeight)

        if (supports(capabilities, fullWidth, fullHeight, fps)) {
            return Choice(fullWidth, fullHeight, fps, bitRate(fullWidth, fullHeight, fps), rateCapped = false)
        }

        // Instead of shrinking the picture straight away, find out how fast the full size can go.
        // Full resolution at 90 is a better clip than a softer one at 120, and the encoder's own
        // upper bound is the honest number to compare against.
        val fastestFull = fastest(capabilities, fullWidth, fullHeight)
        if (fastestFull >= MIN_GOOD_FPS) {
            val held = minOf(fps, fastestFull)
            Log.i(TAG, "$mime holds ${held}fps at ${fullWidth}x$fullHeight, panel asked for $fps")
            return Choice(
                fullWidth,
                fullHeight,
                held,
                bitRate(fullWidth, fullHeight, held),
                rateCapped = held < fps,
            )
        }

        // The full size cannot even hold a usable rate, so trade pixels for frames
        for (scale in SCALES) {
            val w = even((wantWidth * scale).toInt())
            val h = even((wantHeight * scale).toInt())
            if (w < 320 || h < 320) continue
            if (supports(capabilities, w, h, fps)) {
                Log.i(TAG, "$mime cannot hold $fps at full size, using ${w}x$h")
                return Choice(w, h, fps, bitRate(w, h, fps), rateCapped = false)
            }
        }

        // Nothing reached the wanted rate at any size. Take the best rate any of them holds, and if
        // the encoder refuses to answer at all keep the old 60 at full size rather than fail to
        // record, which would be a worse outcome than a slow clip.
        var bestWidth = fullWidth
        var bestHeight = fullHeight
        var bestFps = 0
        for (scale in SCALES) {
            val w = even((wantWidth * scale).toInt())
            val h = even((wantHeight * scale).toInt())
            if (w < 320 || h < 320) continue
            val held = fastest(capabilities, w, h)
            if (held > bestFps) {
                bestFps = held
                bestWidth = w
                bestHeight = h
            }
        }
        val rate = if (bestFps > 0) bestFps else DEFAULT_FPS
        Log.w(TAG, "$mime caps at ${rate}fps for ${bestWidth}x$bestHeight, asked for $fps")
        return Choice(
            bestWidth,
            bestHeight,
            rate,
            bitRate(bestWidth, bestHeight, rate),
            rateCapped = rate < fps,
        )
    }

    /** Applies the choice to a video format, so both recorders configure the encoder the same way. */
    fun applyTo(format: MediaFormat, choice: Choice, mime: String, keyFrameSeconds: Int) {
        format.setInteger(
            MediaFormat.KEY_COLOR_FORMAT,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface,
        )
        format.setInteger(MediaFormat.KEY_BIT_RATE, choice.bitRate)
        format.setInteger(MediaFormat.KEY_FRAME_RATE, choice.fps)
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, keyFrameSeconds)
    }

    /**
     * Real physical display metrics (width, height, density) in the current rotation, including
     * system bars and display cutouts. Reading [android.content.res.Resources.getDisplayMetrics]
     * from a service context can return portrait or cropped dimensions during a landscape game.
     */
    @Suppress("DEPRECATION")
    fun displayMetrics(context: android.content.Context): android.util.DisplayMetrics {
        val metrics = android.util.DisplayMetrics()
        val manager = context.getSystemService(android.hardware.display.DisplayManager::class.java)
        val display = manager?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
        if (display != null) {
            display.getRealMetrics(metrics)
            if (metrics.widthPixels > 0 && metrics.heightPixels > 0) return metrics
        }
        return context.resources.displayMetrics
    }

    /**
     * The current panel rate, which is what the recorder should try to keep up with.
     *
     * [android.content.Context.getDisplay] only answers for a context that is showing a window; the
     * recorder runs in a service, so the default display is asked directly instead of falling back
     * to 60 and quietly reintroducing the cap this class exists to remove.
     */
    fun panelFps(context: android.content.Context): Int {
        val manager = context.getSystemService(android.hardware.display.DisplayManager::class.java)
        val display = manager?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
        val rate = display?.refreshRate ?: 0f
        if (rate <= 0f) return 60
        return Math.round(rate).coerceIn(24, 240)
    }

    /**
     * The first hardware encoder for the type. The list is ordered with the vendor codecs first, so
     * the software fallback is only reached on a device that has no hardware one.
     */
    private fun videoCapabilities(mime: String): MediaCodecInfo.VideoCapabilities? = runCatching {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        for (info in list.codecInfos) {
            if (!info.isEncoder) continue
            if (info.supportedTypes.none { it.equals(mime, ignoreCase = true) }) continue
            return@runCatching info.getCapabilitiesForType(mime).videoCapabilities
        }
        null
    }.getOrNull()

    private fun supports(
        capabilities: MediaCodecInfo.VideoCapabilities,
        width: Int,
        height: Int,
        fps: Int,
    ): Boolean = runCatching {
        capabilities.areSizeAndRateSupported(width, height, fps.toDouble())
    }.getOrDefault(false)

    /** The fastest rate the encoder advertises for a size, in whole frames. */
    private fun fastest(
        capabilities: MediaCodecInfo.VideoCapabilities,
        width: Int,
        height: Int,
    ): Int = runCatching {
        capabilities.getSupportedFrameRatesFor(width, height).upper.toInt()
    }.getOrDefault(0)

    private fun even(value: Int): Int = (value / 2) * 2

    private fun bitRate(width: Int, height: Int, fps: Int): Int =
        (width.toLong() * height * fps * BITS_PER_PIXEL).toInt()
            .coerceIn(MIN_BITRATE, MAX_BITRATE)
}
