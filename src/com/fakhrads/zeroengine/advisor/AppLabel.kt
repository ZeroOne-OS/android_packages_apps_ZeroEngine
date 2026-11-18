/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.advisor

/** App labels are data from other apps. Anything long or odd is not shown to a model at all. */
object AppLabel {
    private val SAFE = Regex("[\\p{L}\\p{N} .:+&'-]{1,24}")

    /** The label if it is short and plain, else null (the sentence then says "this session"). */
    fun clean(label: String?): String? = label?.trim()?.takeIf { SAFE.matches(it) }
}
