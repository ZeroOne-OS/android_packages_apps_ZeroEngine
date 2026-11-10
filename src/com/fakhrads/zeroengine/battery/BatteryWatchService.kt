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
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
 * It runs as a foreground service of type specialUse because a notification whose totals must keep
 * counting after the screen goes off cannot be posted from anything else: a plain service is frozen,
 * and a posted notification stops being updated the moment the app is backgrounded. With the screen
 * off the readings still go into the totals; the notification itself is posted again when it is on.
 *
 * Every number shown comes from [BatteryMonitor], so the same reading is available to the overlay
 * and the monitor screen. Nothing here estimates what the gauge does not report.
 */
class BatteryWatchService : Service() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: EnginePrefs
    private var lastPercent: Int? = null
    private var lastPercentAt = 0L
    private val session = BatterySession()
    private lateinit var power: android.os.PowerManager

    // The notification is left as it is while the screen is off, so it is brought up to date the
    // moment the screen turns on instead of at the next tick
    private val screenOn = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            main.removeCallbacks(tick)
            main.post(tick)
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = EnginePrefs(this)
        power = getSystemService(android.os.PowerManager::class.java)
        registerReceiver(screenOn, IntentFilter(Intent.ACTION_SCREEN_ON), RECEIVER_NOT_EXPORTED)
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
            // The totals follow the screen state, which is what separates active from idle drain
            val interactive = power?.isInteractive ?: true
            session.update(reading, interactive, reading.learnedMah ?: reading.designMah)
            // The totals need every reading, the shade only the ones somebody can see
            if (interactive) {
                val manager = getSystemService(NotificationManager::class.java)
                manager?.notify(NOTIFICATION_ID, build(reading))
            }
            main.postDelayed(this, REFRESH_MS)
        }
    }

    /**
     * The notification, laid out the way a battery app does it: one live line at the top and the
     * session totals underneath, so the answer to "is it the screen or the standby" is visible
     * without opening anything.
     */
    private fun build(reading: BatteryMonitor.Reading): Notification {
        val unknown = getString(R.string.battery_watch_unknown)
        val totals = session.totals()

        val temp = reading.celsius?.let { String.format(Locale.getDefault(), "%.1f", it) }
        val amps = reading.signedMilliAmps?.let { formatMilliAmps(it) }
        val watts = reading.watts?.let { String.format(Locale.getDefault(), "%+.2f W", it) }

        // Title: temperature and how long this watch has been running, like a session header
        val title = listOfNotNull(
            getString(R.string.battery_watch_notif_channel),
            reading.celsius?.let { String.format(Locale.getDefault(), "%.0f°C", it) },
            duration(totals.durationMs),
        ).joinToString(" • ")

        val now = listOfNotNull(
            amps,
            watts?.let { "($it)" },
            reading.celsius?.let { String.format(Locale.getDefault(), "%.1f°", it) },
            reading.hoursRemaining?.let { getString(R.string.battery_watch_left, duration((it * 3_600_000).toLong())) },
        ).joinToString(" • ")

        val detail = buildString {
            append(getString(R.string.battery_watch_line_now, now))
            if (totals.activePerHour != null || totals.idlePerHour != null) {
                append('\n')
                append(
                    getString(
                        R.string.battery_watch_line_drain,
                        totals.activePerHour?.let { String.format(Locale.getDefault(), "%.1f", it) } ?: unknown,
                        totals.idlePerHour?.let { String.format(Locale.getDefault(), "%.1f", it) } ?: unknown,
                    )
                )
            }
            append('\n')
            append(
                getString(
                    R.string.battery_watch_line_screen_on,
                    duration(totals.screenOnMs),
                    share(totals.onPercent, totals.screenOnMah, unknown),
                )
            )
            append('\n')
            append(
                getString(
                    R.string.battery_watch_line_screen_off,
                    duration(totals.screenOffMs),
                    share(totals.offPercent, totals.screenOffMah, unknown),
                )
            )
            append('\n')
            append(
                getString(
                    R.string.battery_watch_line_sleep,
                    duration(totals.deepSleepMs),
                    totals.sleepShare?.let { String.format(Locale.getDefault(), "%.1f%%", it) } ?: unknown,
                )
            )
            append('\n')
            append(
                getString(
                    R.string.battery_watch_line_awake,
                    duration(totals.awakeMs),
                    totals.sleepShare?.let {
                        String.format(Locale.getDefault(), "%.1f%%", (100f - it).coerceAtLeast(0f))
                    } ?: unknown,
                )
            )
            // The pack's own numbers go last, they change once a month at most
            val health = reading.healthPercent
            if (health != null) {
                append('\n')
                append(
                    getString(
                        if (reading.learnedMeasured) {
                            R.string.battery_watch_detail_health
                        } else {
                            // the gauge node is closed to us, so this figure came from the counter
                            R.string.battery_watch_detail_health_estimated
                        },
                        health,
                        reading.learnedMah ?: 0,
                        reading.designMah ?: 0,
                    )
                )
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
            .setContentTitle(title)
            .setContentText(now)
            .setSubText(statusText(reading.statusLabel))
            .setStyle(Notification.BigTextStyle().bigText(detail))
            .setContentIntent(open)
            .addAction(
                Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_battery_watch),
                    getString(R.string.battery_watch_stop),
                    stop,
                ).build()
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            // The channel is already silent; the framework builder has no setSilent
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .build()
    }

    private fun share(percent: Float?, mah: Float?, unknown: String): String =
        if (percent == null) unknown
        else getString(R.string.battery_watch_share, String.format(Locale.getDefault(), "%.1f", percent), mah?.toInt() ?: 0)

    /** "2h 39m 53s", the shape a battery app uses for elapsed time. */
    private fun duration(millis: Long): String {
        val seconds = (millis / 1000).coerceAtLeast(0)
        return getString(
            R.string.battery_watch_duration,
            seconds / 3600,
            (seconds % 3600) / 60,
            seconds % 60,
        )
    }

    private fun formatMilliAmps(ma: Int): String =
        String.format(Locale.getDefault(), "%+d mA", ma)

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
        unregisterReceiver(screenOn)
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
