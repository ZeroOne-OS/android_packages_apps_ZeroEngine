/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.danmaku

import android.app.Notification
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log

class DanmakuListenerService : NotificationListenerService() {

    companion object {
        @Volatile private var instance: DanmakuListenerService? = null

        /** The notifications the service is bound to; empty until it is connected. */
        fun notifications(): List<StatusBarNotification> =
            runCatching { instance?.activeNotifications?.toList() }.getOrNull() ?: emptyList()

        fun isConnected(): Boolean = instance != null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.isOngoing) return

        val notif = sbn.notification ?: return
        val extras = notif.extras ?: return

        // 1. Extract title (conversation title, big title, standard title)
        var title = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim()
        if (title.isNullOrEmpty()) {
            title = extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()?.trim()
        }
        if (title.isNullOrEmpty()) {
            title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
        }

        // 2. Extract body text (big text, standard text)
        var text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
        if (text.isNullOrEmpty()) {
            text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
        }

        // 3. Extract from MessagingStyle messages if still empty (WhatsApp, Telegram, etc.)
        if (text.isNullOrEmpty()) {
            val messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
            if (!messages.isNullOrEmpty()) {
                val lastMsg = messages.lastOrNull()
                if (lastMsg is Bundle) {
                    val msgText = lastMsg.getCharSequence("text")?.toString()?.trim()
                    val msgSender = lastMsg.getCharSequence("sender")?.toString()?.trim()
                        ?: lastMsg.getBundle("sender_person")?.getCharSequence("name")?.toString()?.trim()
                    if (!msgText.isNullOrEmpty()) {
                        text = msgText
                        if (title.isNullOrEmpty() && !msgSender.isNullOrEmpty()) {
                            title = msgSender
                        }
                    }
                }
            }
        }

        // 4. Extract from InboxStyle lines if still empty
        if (text.isNullOrEmpty()) {
            val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            if (!lines.isNullOrEmpty()) {
                text = lines.lastOrNull()?.toString()?.trim()
            }
        }

        // 5. Fallback to tickerText if still empty
        if (text.isNullOrEmpty()) {
            text = notif.tickerText?.toString()?.trim()
        }

        val finalTitle = title ?: ""
        val finalText = text ?: ""

        if (finalTitle.isEmpty() && finalText.isEmpty()) return

        DanmakuManager.get()?.postNotification(sbn.packageName, finalTitle, finalText)

        // A chat notification carries a free form reply action; those are the ones worth answering
        if (notif.actions?.any { action -> action.remoteInputs?.any { it.allowFreeFormInput } == true } == true) {
            ReplyStore.put(
                ReplyStore.Target(
                    key = sbn.key,
                    packageName = sbn.packageName,
                    appLabel =
                        runCatching {
                                packageManager.getApplicationLabel(
                                    packageManager.getApplicationInfo(sbn.packageName, 0)
                                )
                                .toString()
                            }
                            .getOrDefault(sbn.packageName),
                    title = finalTitle,
                    text = finalText,
                    at = System.currentTimeMillis(),
                )
            )
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        Log.i("DanmakuListenerService", "Notification listener connected")
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        instance = null
        Log.i("DanmakuListenerService", "Notification listener disconnected")
    }
}
