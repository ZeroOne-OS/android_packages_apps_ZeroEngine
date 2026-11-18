/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.advisor

import android.content.Context
import android.net.ConnectivityManager
import com.fakhrads.zeroengine.engine.EnginePrefs
import java.io.File
import java.util.concurrent.Executors

/** The AI summary as the rest of the app sees it: is it on, is the model there, a phraser to use. */
object AiSummary {
    private const val MODELS_DIR = "models"

    fun store(context: Context) = ModelStore(File(context.applicationContext.filesDir, MODELS_DIR))

    /** The model file when the switch is on and the file is whole, else null. */
    fun modelFile(context: Context, prefs: EnginePrefs): File? {
        if (!prefs.aiSummary) return null
        val id = prefs.aiModelId ?: return null
        val file = File(File(context.applicationContext.filesDir, MODELS_DIR), "$id.litertlm")
        return file.takeIf { it.isFile && it.length() == prefs.aiModelSize && prefs.aiModelSize > 0 }
    }

    /** Removes the downloaded model and forgets it. */
    fun deleteInstalled(context: Context, prefs: EnginePrefs) {
        val id = prefs.aiModelId
        if (id != null) {
            val dir = File(context.applicationContext.filesDir, MODELS_DIR)
            File(dir, "$id.litertlm").delete()
            File(dir, "$id.part").delete()
        }
        prefs.aiModelId = null
        prefs.aiModelSize = 0L
    }

    /** True on mobile data or any other metered connection. */
    fun isMetered(context: Context): Boolean =
        context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered ?: true

    /**
     * One model run at a time, off the main thread. A reader (the session report) takes a [Session],
     * asks for sentences and releases it; the engine is closed with the last release.
     */
    class Session internal constructor(private val chat: LiteRtChat) {
        private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "ZeroEngineAiSummary") }

        @Volatile private var released = false

        /** Runs [work] with the phraser on the model thread, one at a time. */
        fun submit(work: (Phraser) -> Unit) {
            runCatching { executor.execute { if (!released) runCatching { work(chat) } } }
        }

        /** Runs a custom prompt on the model thread, reusing the same loaded LiteRT-LM engine. */
        fun submitPrompt(systemPrompt: String, userPrompt: String, onResult: (String?) -> Unit) {
            runCatching {
                executor.execute {
                    if (!released) {
                        val reply = runCatching { chat.complete(systemPrompt, userPrompt) }.getOrNull()
                        if (!released) onResult(reply)
                    }
                }
            }
        }

        fun release() {
            // Work still queued is skipped; the engine is dropped after the one that is running
            released = true
            runCatching { executor.execute { chat.close() } }
            executor.shutdown()
        }
    }

    /** A session if the summary is on and the model is ready, else null (the template is used). */
    fun open(context: Context, prefs: EnginePrefs, words: Fragments): Session? {
        val file = modelFile(context, prefs) ?: return null
        val cache = context.applicationContext.cacheDir.path
        return Session(LiteRtChat(file.path, cache, PromptBuilder(words)))
    }
}
