/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.advisor

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig

/**
 * A [Phraser] on LiteRT-LM, on the CPU: no GPU or vendor library, so nothing for SELinux to deny.
 *
 * The engine takes seconds to load and a few hundred MB, so it is loaded on the first sentence and
 * dropped with [close]. Calls are serialized; call from a background thread.
 */
class LiteRtChat(
    private val modelPath: String,
    private val cacheDir: String?,
    private val prompts: PromptBuilder,
) : Phraser, AutoCloseable {
    private var engine: Engine? = null

    @Synchronized
    override fun phrase(facts: SessionFacts): String? {
        val loaded = engine ?: load().also { engine = it }
        val shots = prompts.shots().flatMap { (facts, sentence) ->
            listOf(Message.user(facts), Message.model(sentence))
        }
        val config =
            ConversationConfig(
                systemInstruction = Contents.of(prompts.system),
                initialMessages = shots,
                samplerConfig = SamplerConfig(topK = 20, topP = 0.9, temperature = 0.2, seed = 1),
                // Qwen3 thinks first by default; the sentence is all that is wanted
                thinkingConfig = ThinkingConfig(enableThinking = false, thinkingTokenBudget = 0),
            )
        val reply =
            loaded.createConversation(config).use { it.sendMessage(prompts.factsText(facts)).toString() }
        return reply.replace(THINK, "").trim().lineSequence().firstOrNull { it.isNotBlank() }?.trim()
    }

    /** General single-turn completion on the same loaded model (used by the Device AI tab). */
    @Synchronized
    fun complete(systemPrompt: String, userPrompt: String): String? {
        val loaded = engine ?: load().also { engine = it }
        val config =
            ConversationConfig(
                systemInstruction = Contents.of(systemPrompt),
                initialMessages = emptyList(),
                samplerConfig = SamplerConfig(topK = 20, topP = 0.9, temperature = 0.25, seed = 1),
                thinkingConfig = ThinkingConfig(enableThinking = false, thinkingTokenBudget = 0),
            )
        val reply =
            loaded.createConversation(config).use { it.sendMessage(userPrompt).toString() }
        return reply.replace(THINK, "").trim().lineSequence().firstOrNull { it.isNotBlank() }?.trim()
    }

    private fun load(): Engine =
        Engine(
                EngineConfig(
                    modelPath = modelPath,
                    backend = Backend.CPU(),
                    maxNumTokens = MAX_TOKENS,
                    cacheDir = cacheDir,
                )
            )
            .also { it.initialize() }

    @Synchronized
    override fun close() {
        engine?.close()
        engine = null
    }

    private companion object {
        // Examples, the facts and one sentence fit well inside this
        const val MAX_TOKENS = 1536
        val THINK = Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL)
    }
}
