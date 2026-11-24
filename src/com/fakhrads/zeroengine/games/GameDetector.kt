/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.games

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.util.Log
import java.io.File
import java.util.zip.ZipFile

/**
 * Tells games apart from other apps. Many games do not declare appCategory="game", so it also
 * looks for Play Games Services or a game engine's native library.
 */
class GameDetector(private val context: Context) {

    // Package -> (sourceDir, is a game); sourceDir changes on every update
    private val cache = HashMap<String, Pair<String, Boolean>>()

    fun isGame(pkg: String): Boolean {
        val info =
            try {
                context.packageManager.getApplicationInfo(
                    pkg,
                    PackageManager.ApplicationInfoFlags.of(PackageManager.GET_META_DATA.toLong()),
                )
            } catch (e: PackageManager.NameNotFoundException) {
                return false
            }
        return isGame(info)
    }

    fun isGame(info: ApplicationInfo): Boolean =
        when (info.category) {
            ApplicationInfo.CATEGORY_GAME -> true
            // Apps that declare another category are not games, even with an engine inside
            ApplicationInfo.CATEGORY_UNDEFINED -> looksLikeGame(info)
            else -> false
        }

    /** The launchable games among the installed apps. */
    fun installedGames(): List<String> {
        val pm = context.packageManager
        return pm.getInstalledApplications(
                PackageManager.ApplicationInfoFlags.of(PackageManager.GET_META_DATA.toLong())
            )
            .filter { pm.getLaunchIntentForPackage(it.packageName) != null && isGame(it) }
            .map { it.packageName }
    }

    /**
     * Games that need the Heavy thermal & CPU profile out of the box (Unreal Engine 4/5 titles
     * such as Wuthering Waves, plus known heavy open-world titles) so mi_thermald does not cap
     * Adreno GPU cooling level or CPU clocks during sustained combat.
     */
    fun isHeavyGame(pkg: String): Boolean {
        if (pkg in HEAVY_GAME_PACKAGES) return true
        val info =
            try {
                context.packageManager.getApplicationInfo(pkg, 0)
            } catch (e: PackageManager.NameNotFoundException) {
                return false
            }
        return hasAnyLib(info, UNREAL_ENGINE_LIBS)
    }

    private fun looksLikeGame(info: ApplicationInfo): Boolean {
        if (info.flags and ApplicationInfo.FLAG_SYSTEM != 0) return false
        val sourceDir = info.sourceDir ?: return false
        cache[info.packageName]?.let { (dir, isGame) -> if (dir == sourceDir) return isGame }
        val isGame = info.metaData?.containsKey(PLAY_GAMES_APP_ID) == true || hasEngineLib(info)
        cache[info.packageName] = sourceDir to isGame
        if (isGame) Log.i(TAG, "${info.packageName} looks like a game")
        return isGame
    }

    private fun hasEngineLib(info: ApplicationInfo): Boolean = hasAnyLib(info, null)

    private fun hasAnyLib(info: ApplicationInfo, exactLibs: Set<String>?): Boolean {
        val matcher: (String) -> Boolean =
            if (exactLibs != null) { name -> name in exactLibs } else ::isEngineLib
        // Extracted libraries, for apps installed with extractNativeLibs
        if (info.nativeLibraryDir?.let { File(it).list() }?.any(matcher) == true) {
            return true
        }
        // Otherwise they stay in the APKs (the ABI split for bundles); only the zip's central
        // directory is read
        val apks = listOf(info.sourceDir) + (info.splitSourceDirs ?: emptyArray())
        return apks.any { apk ->
            try {
                ZipFile(apk).use { zip ->
                    zip.entries().asSequence().any {
                        it.name.startsWith("lib/") && matcher(it.name.substringAfterLast('/'))
                    }
                }
            } catch (e: Exception) {
                // Cached as "not a game" like any other answer, so a bad APK is not retried
                Log.w(TAG, "Cannot read $apk", e)
                false
            }
        }
    }

    private fun isEngineLib(name: String) =
        name in ENGINE_LIBS || (name.startsWith(COCOS_LIB_PREFIX) && name.endsWith(".so"))

    companion object {
        private const val TAG = "ZeroEngineDetector"
        private const val PLAY_GAMES_APP_ID = "com.google.android.gms.games.APP_ID"
        private val UNREAL_ENGINE_LIBS = setOf("libUE4.so", "libUnreal.so")
        private val HEAVY_GAME_PACKAGES =
            setOf(
                "com.kurogame.wutheringwaves.global",
                "com.kurogame.mingchao",
                "com.miHoYo.GenshinImpact",
                "com.HoYoverse.Nap",
                "com.HoYoverse.hkrpgoversea",
            )
        private val ENGINE_LIBS =
            setOf(
                "libunity.so",
                "libil2cpp.so",
                "libUE4.so",
                "libUnreal.so",
                "libgodot_android.so",
            )
        private const val COCOS_LIB_PREFIX = "libcocos"
    }
}
