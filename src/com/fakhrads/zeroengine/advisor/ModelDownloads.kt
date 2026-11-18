/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.advisor

/**
 * The one download that may run at a time. ZeroEngine is a persistent app, so a plain thread keeps
 * going when the screen is left; the screen only polls [state].
 */
object ModelDownloads {
    sealed interface State {
        data object Idle : State

        data class Running(val bytes: Long, val total: Long) : State

        data class Failed(val reason: String) : State
    }

    @Volatile var state: State = State.Idle
        private set

    @Volatile private var cancel = false

    @Synchronized
    fun start(store: ModelStore, entry: ModelStore.Entry, onDone: (ModelStore.Outcome) -> Unit) {
        if (state is State.Running) return
        cancel = false
        state = State.Running(store.partialBytes(entry), entry.size)
        Thread({
                val outcome =
                    store.download(entry, { cancel }) { bytes -> state = State.Running(bytes, entry.size) }
                state =
                    when (outcome) {
                        is ModelStore.Outcome.Failed -> State.Failed(outcome.reason)
                        else -> State.Idle
                    }
                onDone(outcome)
            }, "ZeroEngineModelDownload")
            .apply { isDaemon = true }
            .start()
    }

    fun cancel() {
        cancel = true
    }

    /** Forget a failure the user has seen. */
    fun clearFailure() {
        if (state is State.Failed) state = State.Idle
    }
}
