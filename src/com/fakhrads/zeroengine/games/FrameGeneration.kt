/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.games

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Handler
import android.os.PowerManager
import android.os.SystemClock
import android.os.SystemProperties
import android.provider.Settings
import android.system.OsConstants
import android.util.Log
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.platform.RomPlatform
import java.io.File

/**
 * ZeroFrame (native/zeroframe): a made frame between every two of a game, for games that draw with
 * OpenGL ES. The framework loads it into the games on this list when they start, so a change
 * closes the game. Off for every game until the user turns it on.
 *
 * It is not hidden from the game: a game that looks for changes to itself can find the library in
 * its own process and may take it for a cheat. So it is not offered for games played against
 * others, and for the rest the user is told before it is turned on.
 */
object FrameGeneration {
    private const val TAG = "ZeroEngineFrames"
    // Settings.Global.ZEROFRAME_GAMES, by name so that this builds on a ROM without it
    private const val KEY_GAMES = "zeroframe_games"
    private const val LIBRARY = "/system_ext/lib64/libzeroframe.so"

    // Only a device that asks for it has the library (IS_DEVICE_SUPPORT_ZEROFRAME, zeroengine.mk)
    private val present by lazy { RomPlatform.frameGeneration && File(LIBRARY).exists() }

    fun isAvailable(): Boolean = present

    private fun games(context: Context): List<String> =
        Settings.Global.getString(context.contentResolver, KEY_GAMES)
            ?.split(",")
            ?.filter { it.isNotEmpty() } ?: emptyList()

    fun isOn(context: Context, pkg: String): Boolean = present && pkg in games(context)

    fun isCompetitive(pkg: String): Boolean = pkg in COMPETITIVE

    /** Turns it on or off for [pkg]; the game is stopped, since it takes effect when it starts. */
    fun set(context: Context, pkg: String, on: Boolean, stop: Boolean = true): Boolean {
        if (on && (!present || isCompetitive(pkg))) return false
        val now = games(context)
        val next = if (on) (now + pkg).distinct().sorted() else now - pkg
        if (next == now) return true
        val written =
            runCatching {
                    Settings.Global.putString(context.contentResolver, KEY_GAMES, next.joinToString(","))
                }
                .onFailure { Log.e(TAG, "Cannot write $KEY_GAMES", it) }
                .getOrDefault(false)
        if (!written) return false
        // A clean start: crashes from before this say nothing about it
        EnginePrefs(context).apply {
            startFrameWatch(pkg)
            frameCrashes(pkg, 0)
        }
        Log.i(TAG, "$pkg: ${if (on) "on" else "off"}")
        if (stop) {
            runCatching { context.getSystemService(ActivityManager::class.java).forceStopPackage(pkg) }
                .onFailure { Log.w(TAG, "Cannot stop $pkg", it) }
        }
        return true
    }

    // Games of people against each other, where a layer in the process is likely to be taken for a
    // cheat and the added delay costs a fight
    private val COMPETITIVE =
        setOf(
            // PUBG
            "com.tencent.ig",
            "com.pubg.imobile",
            "com.pubg.krmobile",
            "com.pubg.newstate",
            "com.rekoo.pubgm",
            "com.vng.pubgmobile",
            "com.tencent.tmgp.pubgmhd",
            // Call of Duty
            "com.activision.callofduty.shooter",
            "com.activision.callofduty.warzone",
            "com.garena.game.codm",
            "com.tencent.tmgp.cod",
            "com.tencent.tmgp.kr.codm",
            "com.vng.codmvn",
            // Free Fire
            "com.dts.freefireth",
            "com.dts.freefiremax",
            // Mobile Legends, Honor of Kings, Arena of Valor, Wild Rift
            "com.mobile.legends",
            "com.vng.mlbbvn",
            "com.levelinfinite.sgameGlobal",
            "com.tencent.tmgp.sgame",
            "com.garena.game.kgid",
            "com.garena.game.kgth",
            "com.garena.game.kgtw",
            "com.garena.game.kgvn",
            "com.riotgames.league.wildrift",
            "com.riotgames.league.wildrifttw",
            "com.riotgames.league.wildriftvn",
            "com.riotgames.league.teamfighttactics",
            "jp.pokemon.pokemonunite",
            // Other shooters
            "com.tencent.tmgp.codev",
            "com.proximabeta.mf.uamo",
            "com.tencent.mf.uam",
            "com.proxima.dfm",
            "com.garena.game.df",
            "com.tencent.tmgp.dfm",
            "com.tencent.tmgp.cf",
            "com.netease.newspike",
            "com.miraclegames.farlight84",
            "com.epicgames.fortnite",
            "com.ea.gp.apexlegendsmobilefps",
            "com.axlebolt.standoff2",
            "com.criticalforceentertainment.criticalops",
            "com.AlfaBravo.CombatMaster",
            "com.ubisoft.rainbowsixmobile.r6.fps.pvp.shooter",
            // Supercell
            "com.supercell.brawlstars",
            "com.supercell.clashroyale",
        )
}

/**
 * ZeroFrame while a game is in front. The layer itself decides whether frames are worth making; this
 * tells it what it cannot see: the display's rate, that the phone is hot or low on power, that the
 * user paused it. Everything on the engine thread except [paused], which the panel flips.
 */
class FrameGenerationRun(
    context: Context,
    private val prefs: EnginePrefs,
    private val handler: Handler,
    private val tell: (Notice) -> Unit,
) {
    enum class Notice { HOT, SAVER, LOW_BATTERY, CRASHED }

    private val app = context.applicationContext
    private val power = app.getSystemService(PowerManager::class.java)
    private var game: String? = null
    private var hz = 0
    private var hold: Notice? = null
    private val told = HashSet<Notice>()
    private var entered = 0L

    /** Whether the game in front has it, working or held back. */
    val active: Boolean
        get() = game != null

    /** Nothing left on by an engine that died in a game. */
    fun reset() = write(ON, 0)

    fun enter(pkg: String, displayHz: Int) {
        // A game that crashed before it was ever seen in front counts too
        judgeExits(pkg)
        if (!FrameGeneration.isOn(app, pkg)) return
        game = pkg
        hz = displayHz
        hold = null
        paused = false
        told.clear()
        entered = SystemClock.elapsedRealtime()
        sync()
    }

    fun leave() {
        val pkg = game ?: return
        game = null
        reset()
        val played = SystemClock.elapsedRealtime() - entered
        // The exit is on record a little after the game is gone
        handler.postDelayed({
            if (!judgeExits(pkg) && played > SOUND_MS) prefs.frameCrashes(pkg, 0)
        }, EXIT_MS)
    }

    /** The display's rate changed, with the profile of the game. */
    fun display(displayHz: Int) {
        if (game == null || hz == displayHz) return
        hz = displayHz
        sync()
    }

    /** Every few seconds, with the skin temperature and the battery level. */
    fun check(skin: Float?, battery: Int, charging: Boolean) {
        if (game == null) return
        val was = hold
        hold =
            when {
                power?.isPowerSaveMode == true -> Notice.SAVER
                tooHot(skin, was == Notice.HOT) -> Notice.HOT
                !charging && battery in 1..(if (was == Notice.LOW_BATTERY) LOW_BATTERY + 3 else LOW_BATTERY) ->
                    Notice.LOW_BATTERY
                else -> null
            }
        if (hold == was) return
        Log.i(FRAMES, "Held back: ${hold ?: "no longer"}")
        sync()
        hold?.let { if (told.add(it)) tell(it) }
    }

    private fun tooHot(skin: Float?, already: Boolean): Boolean {
        val status = runCatching { power?.currentThermalStatus }.getOrNull() ?: 0
        if (status >= PowerManager.THERMAL_STATUS_SEVERE) return true
        return skin != null && skin >= if (already) COOL_C else HOT_C
    }

    /** Writes what the layer in the game reads, about twice a second there. */
    fun sync() {
        val pkg = game ?: return
        write(HZ, hz)
        write(APART, if (prefs.frameControlsApart(pkg)) 1 else 0)
        write(SIGN, if (prefs.frameSign(pkg)) 1 else 0)
        write(ON, if (hold == null && !paused) 1 else 0)
    }

    /**
     * Counts the crashes of [pkg] since the last look and turns it off for the game after
     * [CRASHES] of them, whoever is to blame: a game that keeps crashing has to be playable again
     * without the user finding this switch.
     */
    private fun judgeExits(pkg: String): Boolean {
        if (!FrameGeneration.isOn(app, pkg)) return false
        val since = prefs.frameWatchSince(pkg)
        val crashed =
            runCatching {
                    app.getSystemService(ActivityManager::class.java)
                        .getHistoricalProcessExitReasons(pkg, 0, EXITS)
                        .count { it.timestamp > since && it.isCrash() }
                }
                .onFailure { Log.w(FRAMES, "Cannot read how $pkg ended", it) }
                .getOrDefault(0)
        if (crashed == 0) return false
        val total = prefs.frameCrashes(pkg) + crashed
        prefs.startFrameWatch(pkg)
        if (total >= CRASHES) {
            Log.w(FRAMES, "$pkg crashed $total times, turned off")
            FrameGeneration.set(app, pkg, on = false, stop = false)
            tell(Notice.CRASHED)
        } else {
            prefs.frameCrashes(pkg, total)
        }
        return true
    }

    private fun ApplicationExitInfo.isCrash() =
        when (reason) {
            ApplicationExitInfo.REASON_CRASH,
            ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR -> true
            ApplicationExitInfo.REASON_SIGNALED ->
                status == OsConstants.SIGSEGV || status == OsConstants.SIGABRT || status == OsConstants.SIGBUS
            else -> false
        }

    private fun write(key: String, value: Int) {
        runCatching { SystemProperties.set(key, value.toString()) }
            .onFailure { Log.e(FRAMES, "Cannot write $key", it) }
    }

    companion object {
        private const val FRAMES = "ZeroEngineFrames"
        private const val ON = "debug.zeroframe.on"
        private const val HZ = "debug.zeroframe.hz"
        private const val APART = "debug.zeroframe.apart"
        private const val SIGN = "debug.zeroframe.sign"
        // Below the 46 °C where the heat guard stops everything
        private const val HOT_C = 44f
        private const val COOL_C = 41f
        private const val LOW_BATTERY = 15
        private const val CRASHES = 2
        private const val EXITS = 10
        private const val EXIT_MS = 3_000L
        // A game played this long without a crash starts counting anew
        private const val SOUND_MS = 10 * 60_000L

        /** Set aside from the game panel, until the game is left. */
        @Volatile var paused = false
    }
}
