/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.danmaku

/**
 * The notifications the overlay can answer, newest first.
 *
 * Only notifications that carry a free form reply action end up here: a message from a chat app, not
 * a download that finished. Entries age out, because replying to a chat from two hours ago from the
 * overlay is worse than not replying at all.
 */
object ReplyStore {

    data class Target(
        val key: String,
        val packageName: String,
        val appLabel: String,
        val title: String,
        val text: String,
        val at: Long,
    )

    private const val MAX = 6
    private const val TTL_MS = 15 * 60 * 1000L

    private val targets = ArrayDeque<Target>()

    fun put(target: Target) =
        synchronized(targets) {
            targets.removeAll { it.key == target.key }
            targets.addFirst(target)
            while (targets.size > MAX) targets.removeLast()
        }

    fun all(): List<Target> =
        synchronized(targets) {
            val now = System.currentTimeMillis()
            targets.removeAll { now - it.at > TTL_MS }
            targets.toList()
        }

    fun remove(key: String) = synchronized(targets) { targets.removeAll { it.key == key } }

    fun clear() = synchronized(targets) { targets.clear() }
}
