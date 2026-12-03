/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.thermal

import android.content.Context
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.Handler
import android.util.Log
import java.util.concurrent.Executor

/**
 * Whether a video call is going on: a camera is open while an app holds the audio mode for a
 * call (MODE_IN_COMMUNICATION for VoIP such as WhatsApp, MODE_IN_CALL for a carrier video call).
 *
 * Recorded on onyx during a WhatsApp video call: the front camera opened by WhatsApp, which also
 * held MODE_IN_COMMUNICATION, the back at 45.2 °C and the camera at 52.1 °C while the CPU was
 * already held at 1.8 GHz, under the Normal scenario every non-camera app gets. Xiaomi has a
 * scenario of its own for it (videochat, 14), see [ThermalScenario.VIDEOCHAT].
 *
 * The camera may belong to an app that is not in front (a call in picture in picture), so the
 * foreground is not asked. Callbacks arrive on the engine thread, where [onChange] is called.
 */
class VideoCallWatcher(
    context: Context,
    private val handler: Handler,
    private val onChange: () -> Unit,
) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val cameras = context.getSystemService(CameraManager::class.java)
    private val executor = Executor { handler.post(it) }

    // Engine thread
    private val camerasInUse = mutableSetOf<String>()
    private var started = false

    /** Read on the engine thread by the engine's update. */
    @Volatile
    var active = false
        private set

    private val cameraCallback =
        object : CameraManager.AvailabilityCallback() {
            override fun onCameraAvailable(cameraId: String) {
                camerasInUse.remove(cameraId)
                refresh()
            }

            override fun onCameraUnavailable(cameraId: String) {
                camerasInUse.add(cameraId)
                refresh()
            }
        }

    private val modeListener = AudioManager.OnModeChangedListener { refresh() }

    fun start() {
        if (started) return
        started = true
        runCatching { cameras?.registerAvailabilityCallback(executor, cameraCallback) }
            .onFailure { Log.w(TAG, "Cannot follow the cameras", it) }
        runCatching { audio?.addOnModeChangedListener(executor, modeListener) }
            .onFailure { Log.w(TAG, "Cannot follow the audio mode", it) }
        handler.post { refresh() }
    }

    fun stop() {
        if (!started) return
        started = false
        runCatching { cameras?.unregisterAvailabilityCallback(cameraCallback) }
        runCatching { audio?.removeOnModeChangedListener(modeListener) }
        camerasInUse.clear()
        active = false
    }

    private fun refresh() {
        if (!started) return
        val mode = audio?.mode ?: AudioManager.MODE_NORMAL
        val now =
            camerasInUse.isNotEmpty() &&
                (mode == AudioManager.MODE_IN_COMMUNICATION || mode == AudioManager.MODE_IN_CALL)
        if (now == active) return
        active = now
        Log.i(TAG, if (now) "Video call started" else "Video call ended")
        onChange()
    }

    private companion object {
        const val TAG = "VideoCallWatcher"
    }
}
