/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.capture

/**
 * The one running [CaptureRecorder], reachable from the overlay.
 */
object RecorderEngine {

    @Volatile private var recorder: CaptureRecorder? = null

    fun attach(running: CaptureRecorder) {
        recorder?.release()
        recorder = running
    }

    fun isRecording(): Boolean = recorder?.isRunning() == true

    /**
     * Stops the recording and hands [onDone] the finished file, or null, on the recorder's own
     * thread once the encoders are down.
     */
    fun stop(onDone: (String?) -> Unit) {
        val current = recorder
        recorder = null
        if (current == null) onDone(null) else current.finish(onDone)
    }

    fun clear() {
        recorder?.release()
        recorder = null
    }
}
