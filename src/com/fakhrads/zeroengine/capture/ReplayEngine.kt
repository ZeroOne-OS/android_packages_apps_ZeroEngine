/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.capture

/**
 * The one running [ReplayBuffer], so the overlay can ask for a clip without holding a service
 * connection of its own.
 */
object ReplayEngine {

    @Volatile private var buffer: ReplayBuffer? = null

    fun attach(running: ReplayBuffer) {
        buffer?.release()
        buffer = running
    }

    fun detach() {
        buffer?.release()
        buffer = null
    }

    fun isRunning(): Boolean = buffer?.isRunning() == true

    fun save(onSaved: (String?) -> Unit) {
        val current = buffer
        if (current == null) {
            onSaved(null)
            return
        }
        current.save(onSaved)
    }
}
