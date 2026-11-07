/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.danmaku

/**
 * Which apps are allowed to interrupt a session.
 *
 * Android has one global heads-up switch, so per app control cannot come from Settings. What this
 * does instead is decide what reaches the player: during a game, a notification only becomes a
 * danmaku when its package is allowed. Calls and alarms always pass, because muting them is not a
 * gaming feature.
 */
object NotificationRules {

    private val ALWAYS = setOf("com.android.dialer", "com.google.android.dialer", "com.android.deskclock")

    @Volatile private var allowed: Set<String>? = null

    /** Loads the allowlist stored for [pkg]; an empty stored set means every app may pass. */
    fun applyPrefs(prefs: com.fakhrads.zeroengine.engine.EnginePrefs, pkg: String) {
        setAllowed(prefs.notificationAllow(pkg))
    }

    fun clear() {
        allowed = null
    }

    fun setAllowed(packages: Set<String>) {
        allowed = if (packages.isEmpty()) null else packages
    }

    fun allowed(): Set<String> = allowed ?: emptySet()

    fun isFiltering(): Boolean = allowed != null

    fun permits(pkg: String): Boolean {
        val list = allowed ?: return true
        return pkg in list || pkg in ALWAYS
    }
}
