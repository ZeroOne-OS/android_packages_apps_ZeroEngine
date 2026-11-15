/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.touch

import android.os.Binder
import android.os.IBinder
import android.os.ServiceManager
import android.util.Log
import java.io.File
import vendor.xiaomi.hw.touchfeature.ITouchFeature

enum class Backend {
    HAL,
    SYSFS,
}

/** A mode's state as the backend reports it; null where it does not say. */
data class ModeQuery(
    val cur: Int?,
    val def: Int?,
    val min: Int?,
    val max: Int?,
    val values: List<Int>?,
)

interface TouchBackend {
    val id: Backend
    fun isAvailable(): Boolean
    fun setModeValue(mode: Int, value: Int)
    fun queryMode(mode: Int): ModeQuery
}

/** Xiaomi's touchfeature HAL, which the touch driver's game mode was made for. */
object HalBackend : TouchBackend {

    private const val TAG = "ZeroEngineTouchHal"
    private const val TOUCH_ID = 0

    override val id = Backend.HAL

    @Volatile private var service: ITouchFeature? = null

    private val deathRecipient =
        IBinder.DeathRecipient {
            Log.w(TAG, "touchfeature service died")
            service = null
            // The restarted HAL starts from its defaults: whatever a game had set is gone
            Touch.onHalDied?.invoke()
        }

    @Synchronized
    private fun service(): ITouchFeature? =
        service
            ?: runCatching {
                    val name = "${ITouchFeature.DESCRIPTOR}/default"
                    val binder = Binder.allowBlocking(ServiceManager.waitForDeclaredService(name))
                    ITouchFeature.Stub.asInterface(binder).apply {
                        asBinder().linkToDeath(deathRecipient, 0)
                    }
                }
                .onSuccess { service = it }
                .onFailure { e -> Log.e(TAG, "Cannot get the touchfeature service", e) }
                .getOrNull()

    override fun isAvailable() = service() != null

    override fun setModeValue(mode: Int, value: Int) {
        val hal = service() ?: return
        runCatching { hal.setModeValue(TOUCH_ID, mode, value) }
            .onFailure { e -> Log.e(TAG, "setModeValue($mode, $value) failed", e) }
    }

    override fun queryMode(mode: Int): ModeQuery {
        val hal = service()
        fun <T> ask(block: (ITouchFeature) -> T): T? =
            hal?.let { runCatching { block(it) }.getOrNull() }
        return ModeQuery(
            cur = ask { it.getModeCurValue(TOUCH_ID, mode) },
            def = ask { it.getModeDefaultValue(TOUCH_ID, mode) },
            min = ask { it.getModeMinValue(TOUCH_ID, mode) },
            max = ask { it.getModeMaxValue(TOUCH_ID, mode) },
            values = ask { it.getModeValue(TOUCH_ID, mode).toList() },
        )
    }
}

/** The touch driver's own nodes, for when the HAL is missing. */
object SysfsBackend : TouchBackend {

    private const val TAG = "ZeroEngineTouchSysfs"

    private const val BASE = "/sys/class/touch/touch_dev"
    private const val NODE_FILTERS = "$BASE/touch_filters"
    private const val NODE_GAME_MODE = "$BASE/game_mode"
    private const val NODE_SAMPLE_RATE = "$BASE/bump_sample_rate"

    // Mode -> filter index in touch_filters
    private val FILTERS =
        mapOf(
            Touch.UP_THRESHOLD to 0,
            Touch.TOLERANCE to 1,
            Touch.AIM_SENSITIVITY to 2,
            Touch.TAP_STABILITY to 3,
            Touch.EDGE_FILTER to 4,
            Touch.PANEL_ORIENTATION to 5,
            Touch.EXPERT_MODE to 6,
        )

    private val FILTER_ROW = Regex("""\[(\d+)]:\s*(-?\d+)""")

    override val id = Backend.SYSFS

    override fun isAvailable(): Boolean =
        runCatching { File(NODE_FILTERS).canWrite() && File(NODE_GAME_MODE).canWrite() }
            .getOrDefault(false)

    override fun setModeValue(mode: Int, value: Int) {
        when (mode) {
            Touch.GAME_MODE -> write(NODE_GAME_MODE, value.toString())
            Touch.SUPER_REPORT -> write(NODE_SAMPLE_RATE, value.toString())
            Touch.THP_REPORT_RATE -> write("/proc/xm_htc_report_rate", value.toString())
            else -> {
                val filter = FILTERS[mode]
                if (filter == null) {
                    Log.w(TAG, "No node for mode $mode")
                    return
                }
                write(NODE_FILTERS, "$filter $value")
            }
        }
    }

    override fun queryMode(mode: Int): ModeQuery {
        val cur =
            when (mode) {
                Touch.GAME_MODE -> read(NODE_GAME_MODE)?.trim()?.toIntOrNull()
                Touch.SUPER_REPORT -> read(NODE_SAMPLE_RATE)?.trim()?.toIntOrNull()
                else -> FILTERS[mode]?.let(::readFilter)
            }
        val range = Touch.TUNING[mode] ?: Touch.EXPERT_RANGE.takeIf { mode == Touch.EXPERT_MODE }
        return ModeQuery(cur = cur, def = range?.def, min = range?.min, max = range?.max, values = null)
    }

    private fun readFilter(filter: Int): Int? =
        read(NODE_FILTERS)
            ?.lineSequence()
            ?.mapNotNull { FILTER_ROW.find(it) }
            ?.firstOrNull { it.groupValues[1].toIntOrNull() == filter }
            ?.groupValues
            ?.get(2)
            ?.toIntOrNull()

    private fun read(path: String): String? =
        runCatching { File(path).readText() }
            .onFailure { e -> Log.e(TAG, "Cannot read $path", e) }
            .getOrNull()

    private fun write(path: String, value: String) {
        runCatching { File(path).writeText(value) }
            .onFailure { e -> Log.e(TAG, "Cannot write \"$value\" to $path", e) }
    }
}
