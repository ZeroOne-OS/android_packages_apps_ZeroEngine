/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.advisor

/** Every word the advisor says, in one language. Android reads these from resources. */
interface Fragments {
    fun appMinutes(app: String, minutes: Int): String
    fun appOnly(app: String): String
    fun minutesOnly(minutes: Int): String
    fun sessionOnly(): String
    fun profile(profile: TuneProfile): String
    fun skin(celsius: String): String
    fun skinUnknown(): String
    fun fps(fps: Int): String
    fun chargeWatts(watts: Int): String
    fun chargeOnly(): String
    fun battery(celsius: String): String
    fun advice(advice: Advice): String
    fun withAdvice(advice: String): String
    fun noChange(): String

    /** Words a model-written sentence must not contain (the advice is added by code). */
    val bannedWords: List<String>
}

/** The one-sentence template. It is also what the user sees when no model is on. */
class Template(private val words: Fragments) {
    fun sentence(f: SessionFacts): String {
        val parts = ArrayList<String>()
        val subject: String
        if (f.kind == Kind.CHARGING) {
            subject = f.chargeWatts?.let { words.chargeWatts(it) } ?: words.chargeOnly()
            f.batteryC?.let { parts += words.battery(SessionFacts.one(it)) }
        } else {
            subject =
                when {
                    f.app != null && f.minutes != null -> words.appMinutes(f.app, f.minutes)
                    f.app != null -> words.appOnly(f.app)
                    f.minutes != null -> words.minutesOnly(f.minutes)
                    else -> words.sessionOnly()
                }
            f.profile?.let { parts += words.profile(it) }
            parts += f.skinC?.let { words.skin(SessionFacts.one(it)) } ?: words.skinUnknown()
            f.fps?.let { parts += words.fps(it) }
        }
        return (listOf(subject) + parts).joinToString(", ") + "."
    }

    fun secondSentence(advice: Advice?): String =
        if (advice == null) words.noChange() else words.withAdvice(words.advice(advice))
}
