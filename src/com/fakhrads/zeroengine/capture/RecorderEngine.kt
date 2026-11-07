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

    fun elapsedMs(): Long = recorder?.elapsedMs() ?: 0L

    /** Stops the recording and reports the finished file. */
    fun stop(): String? {
        val current = recorder ?: return null
        recorder = null
        return current.finish()
    }

    fun clear() {
        recorder?.release()
        recorder = null
    }
}
