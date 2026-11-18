/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.advisor

/**
 * Checks a sentence a model wrote against the facts it was given. A model this small copies its
 * examples, drops numbers and invents others, so nothing it writes is shown unless it passes.
 */
object SentenceValidator {
    private val NUMBER = Regex("\\d+(?:\\.\\d+)?")
    private val SENTENCE_END = Regex("(?<=[.!?])\\s+")
    private const val MAX_CHARS = 240

    /** A whole word, so "tip" does not match inside "tipe". */
    private fun word(w: String) =
        Regex("(?<!\\p{L})" + Regex.escape(w) + "(?!\\p{L})", RegexOption.IGNORE_CASE)

    /** What is wrong with [sentence], empty when it can be shown. */
    fun problems(f: SessionFacts, sentence: String, bannedWords: List<String>): List<String> {
        val out = sentence.trim()
        val bad = ArrayList<String>()
        // The app label is data and may hold digits; it is not part of the check
        val body = if (f.app != null) out.replace(f.app, " ") else out
        val found = NUMBER.findAll(body.replace(',', '.')).map { it.value }.toSet()
        val allowed = f.numbers()
        if ((found - allowed).isNotEmpty()) bad += "extra number"
        if ((allowed - found).isNotEmpty()) bad += "missing number"
        if (out.isEmpty() || out.length > MAX_CHARS) bad += "length"
        if (out.split(SENTENCE_END).count { it.isNotBlank() } != 1 || out.contains('\n')) {
            bad += "not one sentence"
        }
        if (out.any { it == '{' || it == '}' || it == '`' || it == '%' }) bad += "format"
        if (bannedWords.any { word(it).containsMatchIn(body) }) bad += "banned word"
        return bad
    }
}
