/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.advisor

/** Turns the facts into one sentence, or says it cannot. A small on-device model plugs in here. */
fun interface Phraser {
    fun phrase(facts: SessionFacts): String?
}

/**
 * Two sentences: the first describes the facts, the second is the advice. The advice and every
 * number come from code. A [Phraser] may only reword the first sentence, and its wording is used
 * only if it passes [SentenceValidator]; otherwise the template is shown.
 */
class Advisor(private val words: Fragments, private val phraser: Phraser? = null) {
    private val template = Template(words)
    private val banned = words.bannedWords + PromptBuilder.EXAMPLE_LABELS

    data class Result(val text: String, val advice: Advice?, val reworded: Boolean)

    fun summarize(facts: SessionFacts): Result {
        val advice = Rulebook.pick(facts)
        val plain = template.sentence(facts)
        val modelText =
            phraser
                ?.runCatching { phrase(facts) }
                ?.getOrNull()
                ?.trim()
                ?.takeIf { SentenceValidator.problems(facts, it, banned).isEmpty() }
                ?.let { if (it.endsWith(".")) it else "$it." }
        return Result(
            text = (modelText ?: plain) + " " + template.secondSentence(advice),
            advice = advice,
            reworded = modelText != null,
        )
    }
}
