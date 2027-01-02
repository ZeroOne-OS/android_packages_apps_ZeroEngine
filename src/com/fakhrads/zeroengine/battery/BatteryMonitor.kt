/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.battery

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.android.internal.os.PowerProfile
import java.io.File

/**
 * One reading of the battery, built from the sticky battery broadcast plus the two properties the
 * fuel gauge exposes directly.
 *
 * The numbers are what the gauge reports, not a measurement of our own: capacity is the learned
 * full charge, and the drain rate is the current divided by that capacity. A gauge that has not
 * been through a full cycle recently can be off by several percent, so nothing here is presented as
 * more precise than the integer percent the system itself uses.
 */
object BatteryMonitor {

    private const val SYSFS = "/sys/class/power_supply/battery"

    @Volatile private var cachedProfileMah: Int? = null
    @Volatile private var profileLoaded: Boolean = false

    /**
     * Reads the device's design battery capacity from its framework power_profile.xml so battery
     * health stays accurate across both MediaTek and Qualcomm devices when sysfs is denied.
     */
    private fun profileDesignMah(context: Context): Int? {
        if (!profileLoaded) {
            cachedProfileMah =
                runCatching { PowerProfile(context.applicationContext).batteryCapacity.toInt() }
                    .getOrNull()
                    ?.takeIf { it in 1000..25000 }
            profileLoaded = true
        }
        return cachedProfileMah
    }

    data class Reading(
        val percent: Int?,
        val milliAmps: Int?,
        val milliVolts: Int?,
        val celsius: Float?,
        /** True while the charger is actually pushing current in. */
        val charging: Boolean,
        /** Plugged in, whether or not it is still taking current. */
        val plugged: Boolean,
        val statusLabel: Int,
        val chargeCounterMah: Int?,
        val learnedMah: Int?,
        val designMah: Int?,
        val cycleCount: Int?,
        /** True when [learnedMah] came from the gauge; false when it was worked out from the counter. */
        val learnedMeasured: Boolean,
        val healthLabel: Int,
    ) {
        /** Positive means the pack is taking charge, negative means it is giving it away. */
        val signedMilliAmps: Int? get() = milliAmps?.let { if (charging) it else -it }

        val watts: Float?
            get() {
                val mv = milliVolts ?: return null
                val ma = signedMilliAmps ?: return null
                return mv.toFloat() * ma / 1_000_000f
            }

        /** Percent per hour at the present current, positive while charging. */
        val percentPerHour: Float?
            get() {
                val ma = signedMilliAmps ?: return null
                val capacity = chargeCounterMah?.takeIf { it > 0 }
                    ?: learnedMah?.takeIf { it > 0 }
                    ?: return null
                return ma * 100f / capacity
            }

        /** Hours until empty or full at the present current. */
        val hoursRemaining: Float?
            get() {
                val ma = milliAmps?.takeIf { it != 0 } ?: return null
                val remaining = chargeCounterMah ?: return null
                val capacity = learnedMah ?: designMah ?: return null
                val move = if (charging) (capacity - remaining) else remaining
                if (move <= 0) return null
                return move * 1000f / kotlin.math.abs(ma) / 3600f
            }

        /**
         * Full charge as a share of the design capacity, which is how worn the pack is.
         *
         * The learned capacity is usually readable from the gauge; when it is not, it is worked out
         * from the charge counter divided by the level, which is the same arithmetic the gauge does
         * and lands within a few percent of its answer.
         */
        val healthPercent: Int?
            get() {
                val learned = learnedMah ?: return null
                val design = designMah?.takeIf { it > 0 } ?: return null
                return (learned * 100 / design).coerceIn(0, 100)
            }
    }

    fun read(context: Context): Reading {
        val sticky: Intent? =
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val manager = context.getSystemService(BatteryManager::class.java)

        val level = sticky?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = sticky?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = sticky?.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
            ?: BatteryManager.BATTERY_STATUS_UNKNOWN
        val health = sticky?.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN)
            ?: BatteryManager.BATTERY_HEALTH_UNKNOWN
        val plugged = (sticky?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val tenths = sticky?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        var milliVolts = sticky?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0

        // current_now is microamps; the sign convention differs between drivers, so the direction
        // comes from the status and only the magnitude is taken from the property
        val microAmps = manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            ?: Int.MIN_VALUE
        val counterMicroAh = manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
            ?: Int.MIN_VALUE

        if (milliVolts <= 0) milliVolts = readSysfs("voltage_now")?.let { it / 1000 } ?: 0

        val charging = when (status) {
            BatteryManager.BATTERY_STATUS_CHARGING -> true
            BatteryManager.BATTERY_STATUS_DISCHARGING, BatteryManager.BATTERY_STATUS_NOT_CHARGING -> false
            // "Full" means plugged in and holding, not taking current
            BatteryManager.BATTERY_STATUS_FULL -> false
            else -> false
        }

        val percent = if (level >= 0 && scale > 0) level * 100 / scale else null
        val counterMah = if (counterMicroAh == Int.MIN_VALUE) null else counterMicroAh / 1000
        val measuredFull = readSysfs("charge_full")?.let { it / 1000 }
        // charge_full is refused by SELinux on most builds; the counter over the level gives the
        // same figure, so the capacity line still has something real to show
        val levelPercent = percent?.takeIf { it in 5..99 }
        val estimatedFull = if (counterMah != null && levelPercent != null) {
            (counterMah * 100f / levelPercent).toInt()
        } else {
            null
        }

        return Reading(
            percent = percent,
            milliAmps = if (microAmps == Int.MIN_VALUE) null else kotlin.math.abs(microAmps) / 1000,
            milliVolts = milliVolts.takeIf { it > 0 },
            celsius = if (tenths == Int.MIN_VALUE) null else tenths / 10f,
            charging = charging,
            plugged = plugged,
            statusLabel = status,
            chargeCounterMah = counterMah,
            learnedMah = measuredFull ?: estimatedFull,
            designMah = readSysfs("charge_full_design")?.let { it / 1000 } ?: profileDesignMah(context),
            cycleCount = readSysfs("cycle_count")
                ?: sticky?.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT, -1)?.takeIf { it >= 0 },
            learnedMeasured = measuredFull != null,
            healthLabel = health,
        )
    }

    /**
     * Reads one node of the fuel gauge.
     *
     * On this device the whole node is labelled vendor_sysfs_xm_power and the only domains allowed
     * to open it are the vendor's own health HAL and batterysecret; system_app is not among them, so
     * every read here is expected to be refused and the estimates above carry the line instead. It
     * is still tried because a build with a plain sysfs_batteryinfo label would answer.
     */
    private fun readSysfs(name: String): Int? = try {
        val file = File(SYSFS, name)
        if (file.canRead()) file.readText().trim().toIntOrNull() else null
    } catch (_: Exception) {
        null
    }
}
