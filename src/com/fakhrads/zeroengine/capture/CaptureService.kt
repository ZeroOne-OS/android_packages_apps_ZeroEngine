/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.fakhrads.zeroengine.R

/**
 * Holds a media projection while either the replay buffer or a recording runs.
 *
 * Android refuses a projection that is not held by a foreground service of type mediaProjection, so
 * neither of them can live inside EngineService.
 *
 * Each of the two has a projection of its own, from a consent of its own, and is stopped on its
 * own through [ReplayEngine] or [RecorderEngine]: one stop action for both used to end the replay
 * buffer with every recording. The system keeps one projection at a time, so starting one of
 * them stops the other's projection, and that one then ends as if the system had stopped it.
 * This service follows them and leaves the foreground once neither runs, also when the system
 * took the projection back.
 */
class CaptureService : Service() {

    private val main = Handler(Looper.getMainLooper())

    // Posted by the recorder and the buffer from their codec threads when they stop
    private val stopIfIdle = Runnable {
        if (RecorderEngine.isRecording() || ReplayEngine.isRunning()) return@Runnable
        Log.i(TAG, "Nothing captures any more")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun onCaptureStopped() {
        main.post(stopIfIdle)
    }

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL,
                    getString(R.string.overlay_capture),
                    NotificationManager.IMPORTANCE_LOW,
                )
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            if (RecorderEngine.isRecording()) {
                RecorderEngine.stop { path ->
                    main.post {
                        Toast.makeText(
                            this,
                            getString(if (path == null) R.string.overlay_record_failed else R.string.overlay_record_saved),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
            if (ReplayEngine.isRunning()) {
                ReplayEngine.detach()
            }
            main.post(stopIfIdle)
            return START_NOT_STICKY
        }

        val token = intent?.getParcelableExtra(EXTRA_TOKEN, Intent::class.java)
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val mode = intent?.getStringExtra(EXTRA_MODE) ?: MODE_REPLAY
        if (token == null) {
            Log.w(TAG, "Started without a projection token")
            main.post(stopIfIdle)
            return START_NOT_STICKY
        }

        val recording = mode == MODE_RECORD
        val stopIntent = PendingIntent.getService(
            this,
            0,
            Intent(this, CaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification =
            Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle(
                    getString(if (recording) R.string.overlay_record else R.string.overlay_replay)
                )
                .setContentText(getString(R.string.overlay_capture_running))
                .setOngoing(true)
                .addAction(
                    Notification.Action.Builder(
                        null,
                        getString(R.string.battery_watch_stop),
                        stopIntent,
                    ).build()
                )
                .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        // A failed start releases itself, and its stop callback then lets the service go unless
        // the other capture is still running
        if (recording) {
            val recorder = CaptureRecorder(this, resultCode, token, withAudio = true, ::onCaptureStopped)
            if (recorder.isRunning()) {
                RecorderEngine.attach(recorder)
                main.post {
                    Toast.makeText(this, getString(R.string.overlay_capture_running), Toast.LENGTH_SHORT).show()
                }
            } else {
                recorder.release()
                main.post {
                    Toast.makeText(this, getString(R.string.overlay_record_failed), Toast.LENGTH_SHORT).show()
                }
            }
        } else {
            val buffer = ReplayBuffer(this, resultCode, token, ::onCaptureStopped)
            if (buffer.isRunning()) {
                ReplayEngine.attach(buffer)
                main.post {
                    Toast.makeText(this, getString(R.string.overlay_capture_running), Toast.LENGTH_SHORT).show()
                }
            } else {
                buffer.release()
                main.post {
                    Toast.makeText(this, getString(R.string.overlay_capture_unavailable), Toast.LENGTH_SHORT).show()
                }
            }
        }
        // A projection does not survive the process, so there is nothing to restart with
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        main.removeCallbacks(stopIfIdle)
        ReplayEngine.detach()
        RecorderEngine.clear()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "ZeroEngineCapture"
        private const val CHANNEL = "capture"
        private const val NOTIFICATION_ID = 4211
        private const val ACTION_STOP = "com.fakhrads.zeroengine.capture.STOP"

        const val MODE_REPLAY = "replay"
        const val MODE_RECORD = "record"

        private const val EXTRA_TOKEN = "token"
        private const val EXTRA_RESULT_CODE = "result_code"
        private const val EXTRA_MODE = "mode"

        fun start(context: Context, resultCode: Int, token: Intent, mode: String) {
            val intent =
                Intent(context, CaptureService::class.java).apply {
                    putExtra(EXTRA_RESULT_CODE, resultCode)
                    putExtra(EXTRA_TOKEN, token)
                    putExtra(EXTRA_MODE, mode)
                }
            context.startForegroundService(intent)
        }
    }
}
