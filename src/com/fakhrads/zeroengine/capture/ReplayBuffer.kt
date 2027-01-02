/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.capture

import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import java.io.File

/**
 * The last [WINDOW_SECONDS] of play, held in memory so the clip can be saved after the fact.
 *
 * The screen is encoded as it happens and only the encoded samples are kept, which is why a half
 * minute of it costs a few megabytes instead of a full recording. Saving muxes what is already
 * encoded, so it does not re-encode and does not stall the game.
 *
 * This needs a MediaProjection consent token from [ReplayActivity], and while it runs the app must
 * hold a foreground service of type mediaProjection, which [ReplayService] does.
 */
class ReplayBuffer(
    context: Context,
    resultCode: Int,
    token: Intent,
    /** Called on the codec thread once the buffer is down, however it ended. */
    private val onStopped: () -> Unit = {},
) {

    private val app = context.applicationContext
    private val thread = HandlerThread("ZeroEngineReplay").apply { start() }
    private val handler = Handler(thread.looper)

    private val projection: MediaProjection?
    /** Size and rate the encoder advertises it can hold; set before the encoder is built. */
    private val choice: CaptureProfile.Choice
    private val encoder: MediaCodec?
    private var display: VirtualDisplay? = null
    private var format: MediaFormat? = null

    private val frames = ArrayDeque<Frame>()
    private var bytes = 0L
    // Read by the drain and the overlay while release() sets it from any thread
    @Volatile private var released = false
    // Only touched on the codec thread: whether the teardown in release() already ran
    private var tornDown = false

    // Arrays of frames that fell out of the window, handed to new frames of about their size.
    // At the panel rate a frame a few milliseconds long was a fresh array, which kept the
    // collector busy under the game for nothing. Only the codec thread touches it.
    private val spare = ArrayDeque<ByteArray>()

    /** An encoded frame: the first [size] bytes of [data], which may be longer. */
    private class Frame(
        val data: ByteArray,
        val size: Int,
        val presentationTimeUs: Long,
        val keyFrame: Boolean,
    )

    fun isRunning(): Boolean = !released && encoder != null && projection != null

    /** Writes the kept window to a file and reports its path, or null when nothing could be saved. */
    fun save(onSaved: (String?) -> Unit) {
        if (!isRunning()) {
            onSaved(null)
            return
        }
        val posted = handler.post {
            val path = runCatching { mux() }.getOrNull()
            onSaved(path)
        }
        if (!posted) onSaved(null)
    }

    /**
     * Stops the capture. Callable from any thread: the teardown runs on the codec thread, after a
     * drain or a save already queued there, because a codec released while another thread
     * dequeues from it crashes in native code.
     */
    fun release() {
        released = true
        handler.post(::teardown)
    }

    private fun teardown() {
        if (tornDown) return
        tornDown = true
        handler.removeCallbacks(drain)
        runCatching { display?.release() }
        display = null
        runCatching { encoder?.stop() }
        runCatching { encoder?.release() }
        runCatching { projection?.stop() }
        synchronized(frames) {
            frames.clear()
            spare.clear()
            bytes = 0
        }
        thread.quitSafely()
        onStopped()
    }

    private val projectionCallback =
        object : MediaProjection.Callback() {
            override fun onStop() {
                Log.i(TAG, "Projection stopped by the system")
                release()
            }
        }

    /**
     * The encoder only admits its input surface on some sizes; the display is the real screen, so the
     * size has to be even and not above what the encoder advertises.
     */
    private fun createEncoder(width: Int, height: Int): MediaCodec {
        val codec = MediaCodec.createEncoderByType(MIME)
        val format =
            MediaFormat.createVideoFormat(MIME, width, height).apply {
                CaptureProfile.applyTo(this, choice, MIME, KEYFRAME_INTERVAL_S)
            }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        return codec
    }

    private val drain =
        object : Runnable {
            override fun run() {
                if (released) return
                val codec = encoder ?: return
                val info = MediaCodec.BufferInfo()
                while (true) {
                    val index = runCatching { codec.dequeueOutputBuffer(info, 0) }.getOrDefault(-1)
                    when {
                        index == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                        index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            format = codec.outputFormat
                        }
                        index >= 0 -> {
                            // A codec that went into an error state throws rather than returning null
                            val buffer = runCatching { codec.getOutputBuffer(index) }.getOrNull()
                            // The codec config is in the output format already; kept as a frame it
                            // went into the clip as a sample of its own
                            val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                            if (buffer != null && info.size > 0 && !config) {
                                buffer.position(info.offset)
                                buffer.limit(info.offset + info.size)
                                val data = obtain(info.size)
                                buffer.get(data, 0, info.size)
                                val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                                append(Frame(data, info.size, info.presentationTimeUs, key))
                            }
                            runCatching { codec.releaseOutputBuffer(index, false) }
                        }
                        else -> break
                    }
                }
                handler.postDelayed(this, DRAIN_DELAY_MS)
            }
        }

    init {
        val manager = app.getSystemService(MediaProjectionManager::class.java)
        projection = runCatching { manager?.getMediaProjection(resultCode, token) }.getOrNull()
        val metrics = CaptureProfile.displayMetrics(app)
        val panelRate = CaptureProfile.panelFps(app)
        choice = CaptureProfile.choose(MIME, metrics.widthPixels, metrics.heightPixels, panelRate)
        Log.i(TAG, "Replay ${choice.width}x${choice.height} at ${choice.fps} fps")
        val width = choice.width
        val height = choice.height
        encoder = runCatching { createEncoder(width, height) }.getOrNull()
        val active = projection
        val codec = encoder
        if (active == null || codec == null) {
            Log.w(TAG, "Replay is not available on this device")
            release()
        } else {
            // A projection without a callback is refused once the system wants it back
            active.registerCallback(projectionCallback, handler)
            // The input surface can only be created between configure() and start()
            val surface = codec.createInputSurface()
            codec.start()
            display =
                active.createVirtualDisplay(
                    "ZeroEngineReplay",
                    width,
                    height,
                    metrics.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    surface,
                    null,
                    handler,
                )
            handler.post(drain)
        }
    }

    private fun append(frame: Frame) {
        synchronized(frames) {
            frames.addLast(frame)
            bytes += frame.data.size
            trim()
        }
    }

    /** A spare array that holds [size] without wasting more than its size again, or a new one. */
    private fun obtain(size: Int): ByteArray {
        val iterator = spare.iterator()
        while (iterator.hasNext()) {
            val candidate = iterator.next()
            if (candidate.size >= size && candidate.size <= size * 2) {
                iterator.remove()
                return candidate
            }
        }
        return ByteArray(size)
    }

    private fun drop(frame: Frame) {
        bytes -= frame.data.size
        spare.addLast(frame.data)
        while (spare.size > MAX_SPARE) spare.removeFirst()
    }

    /**
     * Drops what fell out of the window, but never past the last key frame in it: a window that
     * starts mid frame cannot be muxed. So whole groups of pictures go at once, and only while the
     * next key frame still starts at or before the window's edge.
     *
     * The time loop used to compare against the newest frame and stopped after dropping a single
     * frame, so the window only grew until the byte cap cut it, mid group.
     */
    private fun trim() {
        val newest = frames.lastOrNull()?.presentationTimeUs ?: return
        val oldest = newest - WINDOW_US
        while (frames.first().presentationTimeUs < oldest) {
            var next = 1
            while (next < frames.size && !frames[next].keyFrame) next++
            if (next >= frames.size || frames[next].presentationTimeUs > oldest) break
            repeat(next) { drop(frames.removeFirst()) }
        }
        while (bytes > MAX_BYTES && frames.size > 1) drop(frames.removeFirst())
    }

    private fun mux(): String? {
        val outFormat = format ?: return null
        val snapshot: List<Frame>
        synchronized(frames) {
            if (frames.isEmpty()) return null
            snapshot = frames.toList()
        }
        val start = snapshot.indexOfFirst { it.keyFrame }
        if (start < 0) return null
        val directory = File(app.cacheDir, "replay").apply { mkdirs() }
        val file = File(directory, "replay-${System.currentTimeMillis()}.mp4")
        val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val writtenOk = runCatching {
                val track = muxer.addTrack(outFormat)
                muxer.start()
                val info = MediaCodec.BufferInfo()
                var written = 0
                val basePts = snapshot[start].presentationTimeUs
                // One buffer for the whole clip, as large as its largest frame
                val buffer = java.nio.ByteBuffer.allocateDirect(snapshot.maxOf { it.size })
                for (index in start until snapshot.size) {
                    val frame = snapshot[index]
                    buffer.clear()
                    buffer.put(frame.data, 0, frame.size)
                    buffer.flip()
                    info.set(
                        0,
                        frame.size,
                        (frame.presentationTimeUs - basePts).coerceAtLeast(0L),
                        if (frame.keyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0,
                    )
                    muxer.writeSampleData(track, buffer, info)
                    written++
                }
                muxer.stop()
                Log.i(TAG, "Muxed $written frames to ${file.absolutePath}")
                true
            }
            .onFailure {
                Log.w(TAG, "Cannot write the clip", it)
                runCatching { muxer.stop() }
                file.delete()
            }
            .also { runCatching { muxer.release() } }
            .getOrDefault(false)
        return if (writtenOk) CaptureMedia.publishToMovies(app, file, "ZeroEngine-replay") else null
    }

    private companion object {
        const val TAG = "ZeroEngineReplay"
        const val MIME = "video/avc"
        const val KEYFRAME_INTERVAL_S = 1
        const val WINDOW_SECONDS = 30
        const val WINDOW_US = WINDOW_SECONDS * 1_000_000L
        const val MAX_BYTES = 96L * 1024 * 1024
        // About one group of pictures at the panel rate: the trim drops a whole group at once,
        // and the next second of frames takes the arrays back
        const val MAX_SPARE = 160
        const val DRAIN_DELAY_MS = 20L
    }
}
