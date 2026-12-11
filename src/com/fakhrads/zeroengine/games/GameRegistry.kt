/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.games

import android.app.GameManager
import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.provider.Settings

/**
 * What a game runs with. [gameMode] is the GameManager mode the game is given; [listCode] is the
 * number stored for it in the game list, the GameManager mode itself except for [HEAVY], which
 * shares Performance's GameManager mode and needs a number of its own there. The framework only
 * checks that the number is digits.
 */
enum class Profile(val gameMode: Int, val listCode: Int = gameMode) {
    /** Xiaomi's scenario for the heaviest games: CPU and GPU free up to a 48 °C body. */
    HEAVY(GameManager.GAME_MODE_PERFORMANCE, listCode = 5),
    PERFORMANCE(GameManager.GAME_MODE_PERFORMANCE),
    BALANCED(GameManager.GAME_MODE_STANDARD),
    BATTERY(GameManager.GAME_MODE_BATTERY);

    companion object {
        /** New games start here, the ones the engine adds by itself too. */
        val DEFAULT = BALANCED

        fun fromListCode(code: Int) = entries.firstOrNull { it.listCode == code } ?: DEFAULT
    }
}

/**
 * The games and their profiles, kept in the settings GameSpace used. On ZeroOne OS the engine
 * itself adds new installs that look like games (EngineService) unless they are on the denied
 * list, and SystemUI reads the list to hold back heads-up notifications in games; the framework
 * has no GameSpaceService of its own.
 */
class GameRegistry(context: Context) {

    private val resolver: ContentResolver = context.contentResolver

    fun games(): Map<String, Profile> =
        parse(Settings.System.getString(resolver, KEY_GAME_LIST)).mapValues { (_, mode) ->
            Profile.fromListCode(mode)
        }

    fun isGame(pkg: String) = pkg in games()

    fun profile(pkg: String): Profile? = games()[pkg]

    fun isDenied(pkg: String) = pkg in denied()

    /** Adds [pkg] as a game, or changes its profile. */
    fun put(pkg: String, profile: Profile) {
        val list = parse(Settings.System.getString(resolver, KEY_GAME_LIST)).toMutableMap()
        if (list[pkg] == profile.listCode) return
        list[pkg] = profile.listCode
        write(KEY_GAME_LIST, list.entries.joinToString(";") { "${it.key}=${it.value}" })
        val denied = denied()
        if (pkg in denied) write(KEY_DENIED_LIST, (denied - pkg).joinToString(";"))
    }

    /** Removes [pkg]; it goes on the denied list so the framework does not add it back. */
    fun remove(pkg: String) {
        val list = parse(Settings.System.getString(resolver, KEY_GAME_LIST)).toMutableMap()
        if (list.remove(pkg) != null) {
            write(KEY_GAME_LIST, list.entries.joinToString(";") { "${it.key}=${it.value}" })
        }
        val denied = denied()
        if (pkg !in denied) write(KEY_DENIED_LIST, (denied + pkg).joinToString(";"))
    }

    /** Whether new installs that look like games are added (EngineService). */
    var autoDetect: Boolean
        get() = Settings.System.getInt(resolver, KEY_AUTO_DETECT, 1) != 0
        set(value) {
            Settings.System.putInt(resolver, KEY_AUTO_DETECT, if (value) 1 else 0)
        }

    fun observe(handler: Handler, onChange: () -> Unit): ContentObserver {
        val observer =
            object : ContentObserver(handler) {
                override fun onChange(selfChange: Boolean) = onChange()
            }
        resolver.registerContentObserver(Settings.System.getUriFor(KEY_GAME_LIST), false, observer)
        return observer
    }

    fun unobserve(observer: ContentObserver) = resolver.unregisterContentObserver(observer)

    private fun denied(): Set<String> =
        Settings.System.getString(resolver, KEY_DENIED_LIST)
            ?.split(";")
            ?.map { it.trim() }
            ?.filter { PACKAGE.matches(it) }
            ?.toSet() ?: emptySet()

    private fun write(key: String, value: String) {
        Settings.System.putString(resolver, key, value)
    }

    companion object {
        private const val KEY_GAME_LIST = "gamespace_game_list"
        private const val KEY_DENIED_LIST = "gamespace_denied_list"
        private const val KEY_AUTO_DETECT = "gamespace_auto_game_detect"

        private val PACKAGE = Regex("[a-zA-Z0-9_.]+")

        // Same format as GameSpace used and SystemUI parses: pkg=mode;pkg=mode
        private fun parse(raw: String?): Map<String, Int> {
            if (raw.isNullOrEmpty()) return emptyMap()
            return raw.split(";")
                .mapNotNull { entry ->
                    val parts = entry.split("=", limit = 2)
                    val mode = parts.getOrNull(1)?.trim()?.toIntOrNull()
                    val pkg = parts[0].trim()
                    if (mode != null && PACKAGE.matches(pkg)) pkg to mode else null
                }
                .toMap()
        }
    }
}
