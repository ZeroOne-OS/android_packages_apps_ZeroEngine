/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.touch

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException
import android.os.ServiceManager
import android.util.Log
import com.fakhrads.zeroengine.device.DeviceConfig
import java.io.File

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

    @Volatile private var service: TouchFeatureProxy? = null

    private val deathRecipient =
        IBinder.DeathRecipient {
            Log.w(TAG, "touchfeature service died")
            service = null
            // The restarted HAL starts from its defaults: whatever a game had set is gone
            Touch.onHalDied?.invoke()
        }

    @Synchronized
    private fun service(): TouchFeatureProxy? =
        service
            ?: runCatching {
                    val name = "${TouchFeatureProxy.DESCRIPTOR}/default"
                    // Not declared on a phone without the HAL: no service, quietly
                    val declared = ServiceManager.waitForDeclaredService(name)
                        ?: return@runCatching null
                    val binder = Binder.allowBlocking(declared)
                    binder.linkToDeath(deathRecipient, 0)
                    TouchFeatureProxy(binder)
                }
                .onSuccess { service = it }
                .onFailure { e -> Log.e(TAG, "Cannot get the touchfeature service", e) }
                .getOrNull()

    override fun isAvailable() = service() != null

    /** Whether the device declares the HAL at all (its VINTF manifest), running or not. */
    fun isDeclared(): Boolean =
        runCatching { ServiceManager.isDeclared("${TouchFeatureProxy.DESCRIPTOR}/default") }
            .getOrDefault(false)

    override fun setModeValue(mode: Int, value: Int) {
        val hal = service() ?: return
        runCatching { hal.setModeValue(TOUCH_ID, mode, value) }
            .onFailure { e -> Log.e(TAG, "setModeValue($mode, $value) failed", e) }
    }

    override fun queryMode(mode: Int): ModeQuery {
        val hal = service()
        fun <T> ask(block: (TouchFeatureProxy) -> T): T? =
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

/**
 * A client of Xiaomi's touchfeature HAL (vendor.xiaomi.hw.touchfeature.ITouchFeature, V1, VINTF
 * stable), written out instead of the generated Java stub: that stub came from the onyx device
 * tree, so ZeroEngine did not build in any other device's tree. Only the calls the engine makes.
 * The transaction codes are the method order of the frozen V1 interface
 * (aidl_api/vendor.xiaomi.hw.touchfeature/1/vendor/xiaomi/hw/touchfeature/ITouchFeature.aidl);
 * V1 is frozen, so they do not move.
 */
class TouchFeatureProxy(private val remote: IBinder) {

    fun getModeCurValue(type: Int, mode: Int): Int = callInt(TX_GET_MODE_CUR_VALUE, type, mode)

    fun getModeDefaultValue(type: Int, mode: Int): Int = callInt(TX_GET_MODE_DEFAULT_VALUE, type, mode)

    fun getModeMaxValue(type: Int, mode: Int): Int = callInt(TX_GET_MODE_MAX_VALUE, type, mode)

    fun getModeMinValue(type: Int, mode: Int): Int = callInt(TX_GET_MODE_MIN_VALUE, type, mode)

    fun getModeValue(type: Int, mode: Int): IntArray =
        call(TX_GET_MODE_VALUE, intArrayOf(type, mode)) { it.createIntArray() ?: IntArray(0) }

    fun setModeValue(type: Int, mode: Int, value: Int): Int =
        callInt(TX_SET_MODE_VALUE, type, mode, value)

    private fun callInt(code: Int, vararg args: Int): Int = call(code, args) { it.readInt() }

    private fun <T> call(code: Int, args: IntArray, read: (Parcel) -> T): T {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(DESCRIPTOR)
            args.forEach(data::writeInt)
            if (!remote.transact(code, data, reply, 0)) {
                throw RemoteException("$DESCRIPTOR did not take transaction $code")
            }
            reply.readException()
            return read(reply)
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    companion object {
        const val DESCRIPTOR = "vendor.xiaomi.hw.touchfeature.ITouchFeature"
        private const val TX_GET_MODE_CUR_VALUE = IBinder.FIRST_CALL_TRANSACTION + 0
        private const val TX_GET_MODE_DEFAULT_VALUE = IBinder.FIRST_CALL_TRANSACTION + 1
        private const val TX_GET_MODE_MAX_VALUE = IBinder.FIRST_CALL_TRANSACTION + 2
        private const val TX_GET_MODE_MIN_VALUE = IBinder.FIRST_CALL_TRANSACTION + 3
        private const val TX_GET_MODE_VALUE = IBinder.FIRST_CALL_TRANSACTION + 4
        private const val TX_SET_MODE_VALUE = IBinder.FIRST_CALL_TRANSACTION + 8
    }
}

/**
 * The touch driver's own nodes, for when the HAL is missing: Xiaomi's touch class, or the
 * directory and report rate node touch.sysfs_dir and touch.report_rate_node in device.json name.
 */
object SysfsBackend : TouchBackend {

    private const val TAG = "ZeroEngineTouchSysfs"

    private val BASE = DeviceConfig.touch?.sysfsDir ?: "/sys/class/touch/touch_dev"
    private val NODE_FILTERS = "$BASE/touch_filters"
    private val NODE_GAME_MODE = "$BASE/game_mode"
    private val NODE_SAMPLE_RATE = "$BASE/bump_sample_rate"
    private val NODE_REPORT_RATE = DeviceConfig.touch?.reportRateNode ?: "/proc/xm_htc_report_rate"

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
            Touch.THP_REPORT_RATE -> write(NODE_REPORT_RATE, value.toString())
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
