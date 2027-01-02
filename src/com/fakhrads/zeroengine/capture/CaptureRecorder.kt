/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.capture

import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import java.io.File

/**
 * Records the screen to a file, with the game's own audio mixed in instead of the microphone.
 *
 * The audio comes from [AudioPlaybackCaptureConfiguration], which captures playback of the apps the
 * user allowed on the consent dialog: what the game plays is recorded, the voice around the phone is
 * not, and a game that opts out of capture stays silent.
 */
class CaptureRecorder(
    context: Context,
    resultCode: Int,
    token: Intent,
    private val withAudio: Boolean,
    /** Called on the codec thread once the recording is down, however it ended. */
    private val onStopped: () -> Unit = {},
) {

    private val app = context.applicationContext
    private val thread = HandlerThread("ZeroEngineCapture").apply { start() }
    private val handler = Handler(thread.looper)

    private val projection: MediaProjection?
    private var display: VirtualDisplay? = null
    private var videoEncoder: MediaCodec? = null
    private var videoFormat: MediaFormat? = null
    private var videoSurface: android.view.Surface? = null

    private var audioEncoder: MediaCodec? = null
    private var audioFormat: MediaFormat? = null
    private var audioRecord: AudioRecord? = null
    private var audioThread: Thread? = null

    private var muxer: MediaMuxer? = null
    private var videoTrack = -1
    private var audioTrack = -1
    private var muxing = false

    private val file: File
    // Read by the drains, the audio thread and the overlay while finish() sets it from any thread
    @Volatile private var released = false
    // Only touched on the codec thread: whether the teardown in finish() already ran
    private var tornDown = false
    private var startedAtUs = 0L

    /** Bytes written by the last [finish]; null while nothing has been recorded. */
    @Volatile var outputPath: String? = null
        private set

    init {
        val manager = app.getSystemService(MediaProjectionManager::class.java)
        projection = runCatching { manager?.getMediaProjection(resultCode, token) }.getOrNull()
        val metrics = CaptureProfile.displayMetrics(app)
        val width = (metrics.widthPixels / 2) * 2
        val height = (metrics.heightPixels / 2) * 2
        val directory = File(app.cacheDir, "recordings").apply { mkdirs() }
        file = File(directory, "record-${System.currentTimeMillis()}.mp4")
        if (projection == null) {
            Log.w(TAG, "No projection, cannot record")
            release()
        } else {
            runCatching { start(width, height, metrics.densityDpi) }
                .onFailure {
                    Log.e(TAG, "Cannot start the recorder", it)
                    release()
                }
        }
    }

    // Set once the encoders and the virtual display are up. The muxer only starts when the first
    // encoded frame brings its format, long after the constructor returned, so asking for muxing
    // here made the service take every new recording for a failed one and drop it at once.
    @Volatile private var started = false

    fun isRunning(): Boolean = !released && started

    private fun start(width: Int, height: Int, densityDpi: Int) {
        val projection = projection ?: return
        muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        // The panel rate is what we ask for; the encoder decides how much of it it can hold
        val choice = CaptureProfile.choose(VIDEO_MIME, width, height, CaptureProfile.panelFps(app))
        Log.i(TAG, "Recording ${choice.width}x${choice.height} at ${choice.fps} fps, ${choice.bitRate / 1000} kbps")
        val video =
            MediaCodec.createEncoderByType(VIDEO_MIME).apply {
                configure(
                    MediaFormat.createVideoFormat(VIDEO_MIME, choice.width, choice.height).apply {
                        CaptureProfile.applyTo(this, choice, VIDEO_MIME, 1)
                    },
                    null,
                    null,
                    MediaCodec.CONFIGURE_FLAG_ENCODE,
                )
            }
        videoEncoder = video
        // The input surface can only be created between configure() and start(); once the
        // codec is running it throws, and the recording never begins
        val surface = video.createInputSurface()
        videoSurface = surface
        video.start()
        startedAtUs = System.nanoTime() / 1000L

        projection.registerCallback(
            object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.i(TAG, "Projection stopped by the system")
                    finish(null)
                }
            },
            handler,
        )

        display =
            projection.createVirtualDisplay(
                "ZeroEngineRecord",
                choice.width,
                choice.height,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                surface,
                null,
                handler,
            )

        // Audio is a bonus: a build where the grant is missing, or a game that forbids capture,
        // must still produce a video rather than lose the whole recording
        if (withAudio) runCatching { startAudio(projection) }
            .onFailure { Log.w(TAG, "Cannot capture playback audio, recording video only", it) }
        handler.post(videoDrain)
        started = true
    }

    private fun startAudio(projection: MediaProjection) {
        if (app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "No RECORD_AUDIO grant, recording video only")
            return
        }
        val configuration =
            AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
        val format =
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(AUDIO_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()
        val minimum = AudioRecord.getMinBufferSize(AUDIO_RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val record =
            AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minimum * 2, AUDIO_RATE / 4))
                .setAudioPlaybackCaptureConfig(configuration)
                .build()
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            Log.w(TAG, "Cannot capture playback audio, recording video only")
            runCatching { record.release() }
            return
        }
        val encoder =
            MediaCodec.createEncoderByType(AUDIO_MIME).apply {
                configure(
                    MediaFormat.createAudioFormat(AUDIO_MIME, AUDIO_RATE, AUDIO_CHANNELS).apply {
                        setInteger(
                            MediaFormat.KEY_AAC_PROFILE,
                            MediaCodecInfo.CodecProfileLevel.AACObjectLC,
                        )
                        setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
                        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, AUDIO_CHUNK)
                    },
                    null,
                    null,
                    MediaCodec.CONFIGURE_FLAG_ENCODE,
                )
                start()
            }
        // Kept only once the record really runs: the muxer waits for an audio track while
        // audioEncoder is set, and a record that refused to start would never bring one
        try {
            record.startRecording()
        } catch (e: RuntimeException) {
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            runCatching { record.release() }
            throw e
        }
        audioRecord = record
        audioEncoder = encoder
        val worker =
            Thread {
                    val buffer = ByteArray(AUDIO_CHUNK)
                    while (!released) {
                        val read = runCatching { record.read(buffer, 0, buffer.size) }.getOrDefault(-1)
                        if (read <= 0) continue
                        feedAudio(buffer, read)
                    }
                }
                .apply {
                    name = "ZeroEngineCaptureAudio"
                    start()
                }
        audioThread = worker
        handler.post(audioDrain)
    }

    private fun feedAudio(data: ByteArray, size: Int) {
        val codec = audioEncoder ?: return
        val index = runCatching { codec.dequeueInputBuffer(10_000) }.getOrDefault(-1)
        if (index < 0) return
        // A codec that went into an error state throws here rather than returning null
        val input = runCatching { codec.getInputBuffer(index) }.getOrNull() ?: return
        input.clear()
        input.put(data, 0, size)
        val rawPts = System.nanoTime() / 1000L - audioDelayUs()
        val at = if (lastAudioPtsUs >= 0L && rawPts <= lastAudioPtsUs) lastAudioPtsUs + 1L else rawPts
        lastAudioPtsUs = at
        runCatching { codec.queueInputBuffer(index, 0, size, at, 0) }
    }

    /**
     * Audio is queued with its own clock while the video starts at the projection, so both tracks
     * have to be brought onto the same CLOCK_MONOTONIC origin or the clip drifts.
     */
    private var audioOriginUs = -1L
    private var lastAudioPtsUs = -1L

    private fun audioDelayUs(): Long {
        if (audioOriginUs < 0) audioOriginUs = System.nanoTime() / 1000L
        return audioOriginUs - startedAtUs
    }

    private val videoDrain =
        object : Runnable {
            override fun run() {
                if (released) return
                val codec = videoEncoder ?: return
                drain(codec, isVideo = true)
                handler.postDelayed(this, DRAIN_DELAY_MS)
            }
        }

    private val audioDrain =
        object : Runnable {
            override fun run() {
                if (released) return
                val codec = audioEncoder ?: return
                drain(codec, isVideo = false)
                handler.postDelayed(this, DRAIN_DELAY_MS)
            }
        }

    private fun drain(codec: MediaCodec, isVideo: Boolean) {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val index = runCatching { codec.dequeueOutputBuffer(info, 0) }.getOrDefault(-1)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (isVideo) videoFormat = codec.outputFormat else audioFormat = codec.outputFormat
                    maybeStartMuxer()
                }
                index >= 0 -> {
                    val buffer = runCatching { codec.getOutputBuffer(index) }.getOrNull()
                    val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (buffer != null && info.size > 0 && !config && muxing) {
                        val track = if (isVideo) videoTrack else audioTrack
                        if (track >= 0) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            runCatching { muxer?.writeSampleData(track, buffer, info) }
                        }
                    }
                    runCatching { codec.releaseOutputBuffer(index, false) }
                }
                else -> return
            }
        }
    }

    private fun maybeStartMuxer() {
        if (muxing) return
        val muxer = muxer ?: return
        val video = videoFormat ?: return
        // Only an audio track that is really running is waited for
        if (audioEncoder != null && audioFormat == null) return
        runCatching {
                videoTrack = muxer.addTrack(video)
                if (audioEncoder != null) audioFormat?.let { audioTrack = muxer.addTrack(it) }
                muxer.start()
                muxing = true
            }
            .onFailure { Log.e(TAG, "Cannot start the muxer", it) }
    }

    /**
     * Stops everything and hands [onDone] the finished file, or null when nothing usable was
     * written. Callable from any thread: the teardown runs on the codec thread, after any drain
     * already queued there, because a codec released while another thread dequeues from it
     * crashes in native code. [onDone] runs on that thread too.
     */
    fun finish(onDone: ((String?) -> Unit)?) {
        released = true
        val posted = handler.post {
            teardown()
            onDone?.invoke(outputPath)
        }
        // The thread is already gone, so the teardown already ran
        if (!posted) onDone?.invoke(outputPath)
    }

    private fun teardown() {
        if (tornDown) return
        tornDown = true
        handler.removeCallbacks(videoDrain)
        handler.removeCallbacks(audioDrain)

        // Stopping the record returns the blocked read, so the audio thread sees released and
        // ends; it is joined before the encoder it feeds is released under it
        runCatching { audioRecord?.stop() }
        runCatching { audioThread?.join(AUDIO_JOIN_MS) }
        runCatching { audioRecord?.release() }
        audioRecord = null
        audioThread = null

        runCatching { display?.release() }
        display = null

        runCatching { videoEncoder?.stop() }
        runCatching { videoEncoder?.release() }
        videoEncoder = null
        runCatching { audioEncoder?.stop() }
        runCatching { audioEncoder?.release() }
        audioEncoder = null
        runCatching { videoSurface?.release() }
        videoSurface = null

        val wrote = muxing
        runCatching { if (wrote) muxer?.stop() }
        runCatching { muxer?.release() }
        muxer = null
        muxing = false
        runCatching { projection?.stop() }

        val path =
            if (wrote && file.length() > 0) {
                CaptureMedia.publishToMovies(app, file, "ZeroEngine-record")
            } else {
                null
            }
        if (path == null) {
            file.delete()
            Log.w(TAG, "Nothing was recorded")
        } else {
            Log.i(TAG, "Saved recording to $path")
        }
        outputPath = path
        thread.quitSafely()
        onStopped()
    }

    fun release() {
        finish(null)
    }

    private companion object {
        const val TAG = "ZeroEngineCapture"
        const val VIDEO_MIME = "video/avc"
        const val AUDIO_MIME = "audio/mp4a-latm"
        const val AUDIO_RATE = 48_000
        const val AUDIO_CHANNELS = 2
        const val AUDIO_BITRATE = 160_000
        const val AUDIO_CHUNK = 8192
        const val DRAIN_DELAY_MS = 20L
        const val AUDIO_JOIN_MS = 1000L
    }
}
