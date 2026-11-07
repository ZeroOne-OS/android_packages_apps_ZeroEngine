/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.battery

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.engine.EnginePrefs
import java.util.Locale

/**
 * Keeps one ongoing notification in the shade with the battery numbers that actually move: the
 * temperature, the current going in or out, the power it adds up to, and how fast the percentage
 * is moving.
 *
 * It runs as a foreground service of type specialUse because a notification that must stay accurate
 * after the screen goes off cannot be posted from anything else: a plain service is frozen, and a
 * posted notification stops being updated the moment the app is backgrounded.
 *
 * Every number shown comes from [BatteryMonitor], so the same reading is available to the overlay
 * and the monitor screen. Nothing here estimates what the gauge does not report.
 */
class BatteryWatchService : Service() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: EnginePrefs
    private var lastPercent: Int? = null
    private var lastPercentAt = 0L

    override fun onCreate() {
        super.onCreate()
        prefs = EnginePrefs(this)
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL,
                    getString(R.string.battery_watch_notif_channel),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    setShowBadge(false)
                    enableVibration(false)
                    enableLights(false)
                    setSound(null, null)
                }
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            prefs.batteryWatch = false
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(
            NOTIFICATION_ID,
            build(BatteryMonitor.read(this)),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
        )
        main.removeCallbacks(tick)
        main.post(tick)
        return START_STICKY
    }

    private val tick = object : Runnable {
        override fun run() {
            val reading = BatteryMonitor.read(this@BatteryWatchService)
            val manager = getSystemService(NotificationManager::class.java)
            manager?.notify(NOTIFICATION_ID, build(reading))
            main.postDelayed(this, REFRESH_MS)
        }
    }

    /**
     * The percentage the system reports only steps every few minutes, so the trend is taken from
     * two samples far enough apart that a single step is not noise.
     */
    private fun observeTrend(reading: BatteryMonitor.Reading): Float? {
        val percent = reading.percent ?: return null
        val now = SystemClock.elapsedRealtime()
        val previous = lastPercent
        val previousAt = lastPercentAt
        if (previous == null || percent != previous) {
            lastPercent = percent
            lastPercentAt = now
        }
        if (previous == null || previousAt == 0L || now - previousAt < 60_000L) return null
        return (percent - previous) * 3_600_000f / (now - previousAt)
    }

    private fun build(reading: BatteryMonitor.Reading): Notification {
        val unknown = getString(R.string.battery_watch_unknown)
        val temp = reading.celsius?.let { String.format(Locale.getDefault(), "%.1f", it) }
        val amps = reading.signedMilliAmps?.let { formatMilliAmps(it) }
        val watts = reading.watts?.let { String.format(Locale.getDefault(), "%+.2f W", it) }

        val head = listOfNotNull(
            reading.percent?.let { "$it%" },
            temp?.let { "$it°C" },
            watts,
        ).joinToString(" · ").ifEmpty { getString(R.string.battery_watch_notif_channel) }

        val line = listOfNotNull(
            amps,
            reading.milliVolts?.let { String.format(Locale.getDefault(), "%.2f V", it / 1000f) },
            reading.statusLabel.let { statusText(it) },
        ).joinToString(" · ")

        // The expanded view is where the complete picture lives
        val detail = buildString {
            append(getString(R.string.battery_watch_detail_status, statusText(reading.statusLabel)))
            append('\n')
            append(getString(R.string.battery_watch_detail_temp, temp ?: unknown))
            append('\n')
            append(getString(R.string.battery_watch_detail_current, amps ?: unknown))
            append('\n')
            append(getString(R.string.battery_watch_detail_power, watts ?: unknown))
            reading.percentPerHour?.let {
                append('\n')
                append(getString(R.string.battery_watch_detail_rate, String.format(Locale.getDefault(), "%+.1f", it)))
            }
            reading.hoursRemaining?.let {
                append('\n')
                append(getString(R.string.battery_watch_detail_eta, formatHours(it)))
            }
            reading.chargeCounterMah?.let {
                append('\n')
                append(getString(R.string.battery_watch_detail_counter, it))
            }
            val health = reading.healthPercent
            val learned = reading.learnedMah
            if (health != null && learned != null) {
                append('\n')
                append(getString(R.string.battery_watch_detail_health, health, learned, reading.designMah ?: 0))
            }
            reading.cycleCount?.let {
                append('\n')
                append(getString(R.string.battery_watch_detail_cycles, it))
            }
            append('\n')
            append(getString(R.string.battery_watch_detail_health_flag, healthText(reading.healthLabel)))
        }

        val open = PendingIntent.getActivity(
            this, 0,
            Intent().setClassName(packageName, "com.fakhrads.zeroengine.ui.MainActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, BatteryWatchService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_battery_watch)
            .setContentTitle(head)
            .setContentText(line)
            .setSubText(getString(R.string.battery_watch_notif_channel))
            .setStyle(Notification.BigTextStyle().bigText(detail))
            .setContentIntent(open)
            .addAction(
                Notification.Action.Builder(null, getString(R.string.battery_watch_stop), stop).build()
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            // The channel is already silent; the framework builder has no setSilent
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .build()
    }

    private fun formatMilliAmps(ma: Int): String =
        String.format(Locale.getDefault(), "%+d mA", ma)

    private fun formatHours(hours: Float): String {
        val minutes = (hours * 60).toInt().coerceAtLeast(0)
        return getString(R.string.battery_watch_eta_value, minutes / 60, minutes % 60)
    }

    private fun statusText(status: Int): String = getString(
        when (status) {
            BatteryManager.BATTERY_STATUS_CHARGING -> R.string.battery_watch_status_charging
            BatteryManager.BATTERY_STATUS_DISCHARGING -> R.string.battery_watch_status_discharging
            BatteryManager.BATTERY_STATUS_FULL -> R.string.battery_watch_status_full
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> R.string.battery_watch_status_held
            else -> R.string.battery_watch_status_unknown
        }
    )

    private fun healthText(health: Int): String = getString(
        when (health) {
            BatteryManager.BATTERY_HEALTH_GOOD -> R.string.battery_watch_health_good
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> R.string.battery_watch_health_overheat
            BatteryManager.BATTERY_HEALTH_DEAD -> R.string.battery_watch_health_dead
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> R.string.battery_watch_health_over_voltage
            BatteryManager.BATTERY_HEALTH_COLD -> R.string.battery_watch_health_cold
            else -> R.string.battery_watch_unknown
        }
    )

    override fun onDestroy() {
        main.removeCallbacks(tick)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?) = null

    companion object {
        private const val TAG = "ZeroEngineBattery"
        private const val CHANNEL = "battery_watch"
        private const val NOTIFICATION_ID = 0x2E0B
        private const val REFRESH_MS = 5_000L
        private const val ACTION_STOP = "com.fakhrads.zeroengine.action.STOP_BATTERY_WATCH"

        fun start(context: Context) {
            runCatching {
                context.startForegroundService(Intent(context, BatteryWatchService::class.java))
            }.onFailure { Log.w(TAG, "Cannot start the battery watch", it) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, BatteryWatchService::class.java))
        }
    }
}
