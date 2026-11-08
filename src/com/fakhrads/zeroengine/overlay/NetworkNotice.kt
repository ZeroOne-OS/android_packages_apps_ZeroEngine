/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.SystemClock
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.metrics.GameMetrics

/**
 * The connection figures - ping, jitter, lost packets - as a notification rather than a row in the
 * panel.
 *
 * They are worth a glance when something feels off, and worth nothing the rest of the time: a panel
 * the user opened to change a setting should not spend a line on them, and a game session should not
 * need the panel open to know the link is bad. Low importance, silent, no badge, and it is cancelled
 * the moment the game goes away.
 */
object NetworkNotice {
    private const val CHANNEL = "network"
    private const val ID = 0x4E45
    // Five seconds is the fastest a person reads a number, and slow enough that the update itself
    // never costs anything
    private const val EVERY_MS = 5_000L

    private var lastAt = 0L
    private var shown = false

    /** Called from the panel's tick: cheap, and does nothing until the interval has passed. */
    fun update(context: Context, label: String) {
        val now = SystemClock.elapsedRealtime()
        if (shown && now - lastAt < EVERY_MS) return
        val ping = GameMetrics.ping.latest() ?: return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL,
                    context.getString(R.string.notice_network_channel),
                    NotificationManager.IMPORTANCE_LOW,
                )
                    .apply {
                        setShowBadge(false)
                        enableVibration(false)
                        setSound(null, null)
                    }
            )
        }
        val text =
            context.getString(
                R.string.notice_network_text,
                ping.rttMs,
                ping.jitterMs,
                ping.lossPercent,
                ping.host,
            )
        val notification =
            Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_overlay_network)
                .setContentTitle(label)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .build()
        runCatching { manager.notify(ID, notification) }
            .onSuccess {
                shown = true
                lastAt = now
            }
    }

    /** The game is gone, so the figures are too. */
    fun hide(context: Context) {
        if (!shown) return
        shown = false
        lastAt = 0L
        runCatching {
            context.getSystemService(NotificationManager::class.java)?.cancel(ID)
        }
    }
}
