/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.thermal

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.IThermalService
import android.os.ServiceManager
import android.util.Log
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.device.DeviceConfig
import java.io.File
import java.util.Locale

/**
 * Every temperature the app can read: the kernel thermal zones, the power supplies, the thermal
 * HAL and the board sensor the thermal engine goes by. A source the app is not allowed to read
 * is counted, not hidden, so the screen can say so.
 */
object Temperatures {

    private const val TAG = "ZeroEngineTemps"
    private const val THERMAL_DIR = "/sys/class/thermal"
    private const val POWER_SUPPLY_DIR = "/sys/class/power_supply"

    // Values outside this range are an unplugged or disabled sensor, not a temperature
    private const val MIN_CELSIUS = 0f
    private const val MAX_CELSIUS = 150f

    enum class Group(val title: Int) {
        CPU(R.string.temp_group_cpu),
        GPU(R.string.temp_group_gpu),
        BATTERY(R.string.temp_group_battery),
        BOARD(R.string.temp_group_board),
        SKIN(R.string.temp_group_skin),
        MODEM(R.string.temp_group_modem),
        OTHER(R.string.temp_group_other),
    }

    data class Reading(val group: Group, val name: String, val celsius: Float)

    /** [denied] counts the sources SELinux refused, not the ones that have no value. */
    data class Snapshot(val readings: List<Reading>, val denied: Int) {
        fun hottest(group: Group): Float? =
            readings.filter { it.group == group }.maxOfOrNull { it.celsius }
    }

    /** The temperatures the hero card and the monitor show. */
    data class Summary(val battery: Float?, val board: Float?, val cpu: Float?, val gpu: Float? = null)

    private val deniedLogged = HashSet<String>()

    fun read(context: Context): Snapshot {
        val readings = ArrayList<Reading>()
        var denied = 0
        denied += readZones(readings)
        denied += readPowerSupplies(readings)
        board(onDenied = { denied++ })?.let { readings += Reading(Group.BOARD, "board_sensor_temp", it) }
        battery(context)?.let { readings += Reading(Group.BATTERY, "battery", it) }
        readings += readHal()
        return Snapshot(readings, denied)
    }

    /** Cheaper than [read]: the hero card needs a few numbers, not the thermal HAL as well. */
    fun summary(context: Context): Summary {
        val zones = ArrayList<Reading>()
        readZones(zones)
        return Summary(
            battery = battery(context),
            board = board(onDenied = {}),
            cpu = zones.filter { it.group == Group.CPU }.maxOfOrNull { it.celsius },
            gpu = zones.filter { it.group == Group.GPU }.maxOfOrNull { it.celsius },
        )
    }

    fun format(celsius: Float?, fallback: String): String =
        if (celsius == null) fallback else String.format(Locale.getDefault(), "%.1f °C", celsius)

    private fun battery(context: Context): Float? {
        val intent: Intent =
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val tenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        return if (tenths == Int.MIN_VALUE) null else valid(tenths / 10f)
    }

    /**
     * The skin sensor zone (thermal.skin_zone in device.json, quiet_therm on the POCO F7), the back
     * of the phone. Without one in the config the skin temperature is unknown.
     */
    private val skinNode: File? by lazy {
        val skinZone = DeviceConfig.skinZone ?: return@lazy null
        File(THERMAL_DIR)
            .listFiles { f -> f.name.startsWith("thermal_zone") }
            ?.firstOrNull { zone ->
                runCatching { File(zone, "type").readText().trim() == skinZone }.getOrDefault(false)
            }
            ?.let { File(it, "temp") }
    }

    /** The back of the phone in degrees, or null when the sensor cannot be read. */
    fun skin(): Float? =
        skinNode?.let { node ->
            runCatching { node.readText().trim().toInt() / 1000f }.getOrNull()?.let { valid(it) }
        }

    private fun board(onDenied: () -> Unit): Float? =
        readInt(DeviceConfig.boardTempPath, onDenied)?.let { valid(it / 1000f) }

    /** Millidegrees in nearly every zone; a zone that already reports degrees is kept as it is. */
    private fun readZones(out: MutableList<Reading>): Int {
        var denied = 0
        val zones = File(THERMAL_DIR).listFiles { f -> f.name.startsWith("thermal_zone") }
        if (zones == null) {
            logDenied(THERMAL_DIR)
            return 1
        }
        for (zone in zones.sortedBy { it.name.removePrefix("thermal_zone").toIntOrNull() ?: 0 }) {
            val onDenied: () -> Unit = { denied++ }
            val type = readText(File(zone, "type"), onDenied) ?: continue
            val raw = readInt(File(zone, "temp").path, onDenied) ?: continue
            val celsius = valid(if (Math.abs(raw) >= 1000) raw / 1000f else raw.toFloat()) ?: continue
            out += Reading(groupOf(type), type, celsius)
        }
        return denied
    }

    /** The `temp` of a power supply is in tenths of a degree. */
    private fun readPowerSupplies(out: MutableList<Reading>): Int {
        var denied = 0
        val supplies = File(POWER_SUPPLY_DIR).listFiles()
        if (supplies == null) {
            logDenied(POWER_SUPPLY_DIR)
            return 1
        }
        for (supply in supplies.sortedBy { it.name }) {
            // The battery comes from its broadcast, which needs no access to the file
            if (supply.name == "battery") continue
            val tenths = readInt(File(supply, "temp").path) { denied++ } ?: continue
            val celsius = valid(tenths / 10f) ?: continue
            out += Reading(groupOf(supply.name), supply.name, celsius)
        }
        return denied
    }

    private fun readHal(): List<Reading> =
        try {
            val service = IThermalService.Stub.asInterface(ServiceManager.getService("thermalservice"))
            service.getCurrentTemperatures().orEmpty().mapNotNull { t ->
                val celsius = valid(t.getValue()) ?: return@mapNotNull null
                val group =
                    when (t.getType()) {
                        0 -> Group.CPU
                        1 -> Group.GPU
                        2 -> Group.BATTERY
                        3 -> Group.SKIN
                        12 -> Group.MODEM
                        else -> Group.OTHER
                    }
                Reading(group, "${t.getName()} (HAL)", celsius)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Cannot read the thermal HAL temperatures: ${e.message}")
            emptyList()
        }

    private fun groupOf(name: String): Group {
        val n = name.lowercase(Locale.ROOT)
        return when {
            n.contains("cpu") -> Group.CPU
            n.contains("gpu") -> Group.GPU
            n.contains("batt") -> Group.BATTERY
            n.contains("board") -> Group.BOARD
            n.contains("skin") || n.contains("quiet") -> Group.SKIN
            n.contains("modem") || n.contains("mdm") -> Group.MODEM
            else -> Group.OTHER
        }
    }

    private fun valid(celsius: Float): Float? =
        if (celsius > MIN_CELSIUS && celsius < MAX_CELSIUS) celsius else null

    private fun readInt(path: String, onDenied: () -> Unit): Int? =
        readText(File(path), onDenied)?.toIntOrNull()

    /** A file that cannot be read is told apart: "Permission denied" is SELinux, the rest is not. */
    private fun readText(file: File, onDenied: () -> Unit): String? =
        try {
            file.readText().trim()
        } catch (e: Exception) {
            if (e.message?.contains("Permission denied") == true) {
                onDenied()
                logDenied(file.path)
            }
            null
        }

    private fun logDenied(path: String) {
        // One line per path, not one per refresh
        val first = synchronized(deniedLogged) { deniedLogged.add(path) }
        if (first) Log.w(TAG, "Not allowed to read $path")
    }
}
