/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.fakhrads.zeroengine.R

/**
 * Holds a media projection while either the replay buffer or a recording runs.
 *
 * Android refuses a projection that is not held by a foreground service of type mediaProjection, so
 * neither of them can live inside EngineService.
 */
class CaptureService : Service() {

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
        when (intent?.action) {
            ACTION_STOP -> {
                ReplayEngine.detach()
                val saved = RecorderEngine.stop()
                Log.i(TAG, "Capture stopped, file: $saved")
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SAVE_REPLAY -> {
                ReplayEngine.save { path -> Log.i(TAG, "Clip saved: $path") }
                return START_STICKY
            }
        }

        val token = intent?.getParcelableExtra(EXTRA_TOKEN, Intent::class.java)
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val mode = intent?.getStringExtra(EXTRA_MODE) ?: MODE_REPLAY
        if (token == null) {
            Log.w(TAG, "Started without a projection token")
            stopSelf()
            return START_NOT_STICKY
        }

        val recording = mode == MODE_RECORD
        val notification =
            Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle(
                    getString(if (recording) R.string.overlay_record else R.string.overlay_replay)
                )
                .setContentText(getString(R.string.overlay_capture_running))
                .setOngoing(true)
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

        if (recording) {
            val recorder = CaptureRecorder(this, resultCode, token, withAudio = true)
            if (recorder.isRunning()) {
                RecorderEngine.attach(recorder)
            } else {
                recorder.release()
                stopSelf()
            }
        } else {
            val buffer = ReplayBuffer(this, resultCode, token)
            if (buffer.isRunning()) {
                ReplayEngine.attach(buffer)
            } else {
                buffer.release()
                stopSelf()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        ReplayEngine.detach()
        RecorderEngine.clear()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "ZeroEngineCapture"
        private const val CHANNEL = "capture"
        private const val NOTIFICATION_ID = 4211

        const val MODE_REPLAY = "replay"
        const val MODE_RECORD = "record"

        private const val ACTION_STOP = "com.fakhrads.zeroengine.action.CAPTURE_STOP"
        private const val ACTION_SAVE_REPLAY = "com.fakhrads.zeroengine.action.REPLAY_SAVE"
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

        fun stop(context: Context) {
            runCatching {
                context.startService(Intent(context, CaptureService::class.java).setAction(ACTION_STOP))
            }
        }

        fun requestReplaySave(context: Context) {
            runCatching {
                context.startService(
                    Intent(context, CaptureService::class.java).setAction(ACTION_SAVE_REPLAY)
                )
            }
        }
    }
}
