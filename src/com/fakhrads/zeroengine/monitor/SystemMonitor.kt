/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.monitor

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.util.Log
import com.fakhrads.zeroengine.thermal.Temperatures
import java.io.File
import java.util.Locale

/**
 * Live CPU, GPU, memory and battery readings. CPU load comes from the difference between two
 * reads of /proc/stat, so one monitor is kept per screen or overlay and [sample] is called at a
 * steady rate; the first sample has no load yet.
 *
 * Every value is null when its node cannot be read, so a missing permission shows as a dash.
 */
class SystemMonitor(context: Context) {

    private val context = context.applicationContext
    private val activityManager = this.context.getSystemService(ActivityManager::class.java)
    private val batteryManager = this.context.getSystemService(BatteryManager::class.java)

    /** A CPU core: [load] is 0..1 since the last sample, null while it is offline. */
    data class Core(val cpu: Int, val online: Boolean, val curKhz: Int?, val load: Float?)

    /** A cpufreq policy: the cores that share a clock and the range the governor may use. */
    data class Cluster(
        val policy: Int,
        val cpus: List<Int>,
        val curKhz: Int?,
        val minKhz: Int?,
        val maxKhz: Int?,
        val hwMaxKhz: Int?,
    )

    data class Gpu(val curHz: Long?, val maxHz: Long?, val load: Float?)

    data class Memory(val totalBytes: Long, val availableBytes: Long, val swapTotalKb: Long?, val swapFreeKb: Long?) {
        val usedBytes get() = totalBytes - availableBytes
    }

    data class Battery(
        val level: Int?,
        val charging: Boolean,
        val volts: Double?,
        val amps: Double?,
        val celsius: Float?,
    ) {
        val watts: Double? get() = if (volts != null && amps != null) volts * amps else null
    }

    data class Snapshot(
        val cores: List<Core>,
        val clusters: List<Cluster>,
        /** All online cores together, 0..1. */
        val cpuLoad: Float?,
        val gpu: Gpu,
        val ddrKhz: Int?,
        val memory: Memory?,
        val battery: Battery,
        val temps: Temperatures.Summary,
    )

    private class Times(val busy: Long, val total: Long)

    private var lastTimes: Map<String, Times> = emptyMap()

    private val policies: List<Pair<Int, List<Int>>> by lazy { readPolicies() }
    private val gpuDevfreqDir: String? by lazy { findDevfreqDir(GPU_DEVFREQ_HINTS) }
    private val ddrFreqNode: String? by lazy { findDdrFreqNode() }

    @Synchronized
    fun sample(): Snapshot {
        val times = readStat()
        val loads = HashMap<String, Float>()
        if (times != null) {
            times.forEach { (name, now) ->
                val before = lastTimes[name] ?: return@forEach
                val total = now.total - before.total
                if (total > 0) loads[name] = ((now.busy - before.busy).toFloat() / total).coerceIn(0f, 1f)
            }
            lastTimes = times
        }

        val cores = possibleCpus().map { cpu ->
            val online = isOnline(cpu)
            Core(
                cpu = cpu,
                online = online,
                curKhz = if (online) readInt("$CPU_DIR/cpu$cpu/cpufreq/scaling_cur_freq") else null,
                load = if (online) loads["cpu$cpu"] else null,
            )
        }
        val clusters = policies.map { (policy, cpus) ->
            val dir = "$CPU_DIR/cpufreq/policy$policy"
            Cluster(
                policy = policy,
                cpus = cpus,
                curKhz = readInt("$dir/scaling_cur_freq"),
                minKhz = readInt("$dir/scaling_min_freq"),
                maxKhz = readInt("$dir/scaling_max_freq"),
                hwMaxKhz = readInt("$dir/cpuinfo_max_freq"),
            )
        }
        return Snapshot(
            cores = cores,
            clusters = clusters,
            cpuLoad = loads["cpu"],
            gpu = readGpu(),
            ddrKhz = readDdrKhz(),
            memory = readMemory(),
            battery = readBattery(),
            temps = Temperatures.summary(context),
        )
    }

    private fun readGpu(): Gpu {
        // 1. Qualcomm Adreno (kgsl)
        if (File(GPU_DIR).isDirectory) {
            // Busy and total time of the last sampling window the driver closed
            val busy = readText(GPU_BUSY)?.split(WHITESPACE)?.mapNotNull { it.toLongOrNull() }
            val load =
                if (busy != null && busy.size == 2 && busy[1] > 0) {
                    (busy[0].toFloat() / busy[1]).coerceIn(0f, 1f)
                } else {
                    // kgsl also publishes the figure it works out itself, as "NN %" or "NN". Without it
                    // the load line stayed empty on onyx, where the pair above never adds up.
                    readText(GPU_BUSY_PERCENT)?.trim()?.removeSuffix("%")?.trim()?.toFloatOrNull()
                        ?.div(100f)
                        ?.coerceIn(0f, 1f)
                }
            return Gpu(
                curHz = readText(GPU_CLK)?.toLongOrNull(),
                maxHz = readText(GPU_MAX_CLK)?.toLongOrNull(),
                load = load,
            )
        }

        // 2. MediaTek (GED / gpufreqv2) & generic Mali / PowerVR devfreq
        val devfreq = gpuDevfreqDir
        var curHz = devfreq?.let { readText("$it/cur_freq")?.toLongOrNull()?.let(::normalizeFreqHz) }
        var maxHz =
            devfreq?.let { dir ->
                readText("$dir/max_freq")?.toLongOrNull()?.let(::normalizeFreqHz)
                    ?: readText("$dir/available_frequencies")
                        ?.split(WHITESPACE)
                        ?.mapNotNull { it.toLongOrNull() }
                        ?.maxOrNull()
                        ?.let(::normalizeFreqHz)
            }

        if (curHz == null) {
            // Note: MediaTek's GED sysfs node is intentionally spelled "current_freqency" in kernel
            curHz = readIfReadable(MTK_GED_CUR_FREQ)?.toLongOrNull()?.let(::normalizeFreqHz)
        }
        if (curHz == null || maxHz == null) {
            val status = readIfReadable(MTK_GPUFREQ_V2_STATUS)
            if (status != null) {
                if (curHz == null) {
                    curHz = MTK_GPUFREQ_CUR_RE.find(status)?.groupValues?.get(1)?.toLongOrNull()
                        ?.let(::normalizeFreqHz)
                }
                if (maxHz == null) {
                    maxHz = MTK_GPUFREQ_MAX_RE.find(status)?.groupValues?.get(1)?.toLongOrNull()
                        ?.let(::normalizeFreqHz)
                }
            }
        }

        val load =
            readMtkGedLoad()
                ?: readMaliProcLoad()
                ?: devfreq?.let { dir ->
                    readIfReadable("$dir/gpu_busy_percentage")
                        ?: readIfReadable("$dir/utilization")
                }?.let(::parsePercentLoad)

        return Gpu(curHz = curHz, maxHz = maxHz, load = load)
    }

    private fun readMtkGedLoad(): Float? {
        // /sys/kernel/ged/hal/gpu_utilization format: "<loading> <block> <idle>" (0..100)
        val raw = readIfReadable(MTK_GED_UTIL) ?: return null
        val pct = raw.split(WHITESPACE).firstOrNull()?.toFloatOrNull() ?: return null
        return (pct / 100f).coerceIn(0f, 1f)
    }

    private fun readMaliProcLoad(): Float? {
        val raw = readIfReadable(MALI_PROC_UTIL) ?: return null
        val num = FIRST_INT_RE.find(raw)?.groupValues?.get(1)?.toFloatOrNull() ?: return null
        return (num / 100f).coerceIn(0f, 1f)
    }

    private fun readDdrKhz(): Int? {
        val node = ddrFreqNode ?: return null
        val raw = readText(node)?.toLongOrNull() ?: return null
        if (raw <= 0L) return null
        // Qualcomm bus_dcvs reports kHz; generic devfreq (e.g. MediaTek DVFSRC) reports Hz
        return (if (raw >= 10_000_000L) raw / 1000L else raw).toInt()
    }

    private fun findDevfreqDir(hints: List<String>): String? {
        val entries = File(DEVFREQ_DIR).listFiles() ?: return null
        return entries
            .sortedBy { it.name }
            .firstOrNull { dir ->
                val lower = dir.name.lowercase(Locale.ROOT)
                hints.any { lower.contains(it) } &&
                    !lower.contains("bus") &&
                    !lower.contains("llcc") &&
                    File(dir, "cur_freq").canRead()
            }
            ?.path
    }

    private fun findDdrFreqNode(): String? {
        if (File(DDR_FREQ).canRead()) return DDR_FREQ
        val entries = File(DEVFREQ_DIR).listFiles() ?: return null
        return entries
            .sortedBy { it.name }
            .firstOrNull { dir ->
                val lower = dir.name.lowercase(Locale.ROOT)
                (lower.contains("dvfsrc") || lower.contains("ddr") || lower.contains("emi")) &&
                    File(dir, "cur_freq").canRead()
            }
            ?.let { "${it.path}/cur_freq" }
    }

    private fun readIfReadable(path: String): String? {
        val file = File(path)
        if (!file.exists()) return null
        return readText(path)
    }

    private fun readMemory(): Memory? {
        val info = ActivityManager.MemoryInfo()
        try {
            activityManager?.getMemoryInfo(info) ?: return null
        } catch (e: RuntimeException) {
            return null
        }
        var swapTotal: Long? = null
        var swapFree: Long? = null
        readText(MEMINFO)?.lineSequence()?.forEach { line ->
            when {
                line.startsWith("SwapTotal:") -> swapTotal = kb(line)
                line.startsWith("SwapFree:") -> swapFree = kb(line)
            }
        }
        return Memory(info.totalMem, info.availMem, swapTotal, swapFree)
    }

    private fun readBattery(): Battery {
        val intent: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
        val millivolts = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        val tenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val microAmps = batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: Int.MIN_VALUE
        return Battery(
            level = if (level >= 0 && scale > 0) level * 100 / scale else null,
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING,
            volts = if (millivolts > 0) millivolts / 1e3 else null,
            // The sign of current_now differs between drivers
            amps = if (microAmps == Int.MIN_VALUE) null else Math.abs(microAmps) / 1e6,
            celsius = if (tenths == Int.MIN_VALUE) null else tenths / 10f,
        )
    }

    /** Busy and total jiffies of "cpu" (all cores) and every online "cpuN". */
    private fun readStat(): Map<String, Times>? {
        val text = readText(PROC_STAT) ?: return null
        val out = HashMap<String, Times>()
        for (line in text.lineSequence()) {
            if (!line.startsWith("cpu")) break
            val parts = line.split(WHITESPACE)
            // user nice system idle iowait irq softirq steal; guest time is already in user
            val values = parts.drop(1).take(8).map { it.toLongOrNull() ?: 0L }
            if (values.size < 4) continue
            val idle = values[3] + values.getOrElse(4) { 0L }
            val total = values.sum()
            out[parts[0]] = Times(total - idle, total)
        }
        return out
    }

    private fun readPolicies(): List<Pair<Int, List<Int>>> =
        File("$CPU_DIR/cpufreq").listFiles { f -> f.name.startsWith("policy") }
            ?.mapNotNull { dir ->
                val policy = dir.name.removePrefix("policy").toIntOrNull() ?: return@mapNotNull null
                val cpus = readText("${dir.path}/related_cpus")?.let(::parseCpuList)
                    ?: return@mapNotNull null
                policy to cpus
            }
            ?.sortedBy { it.first }
            .orEmpty()

    private fun possibleCpus(): List<Int> =
        readText("$CPU_DIR/possible")?.let(::parseCpuList)?.takeIf { it.isNotEmpty() }
            ?: (0 until Runtime.getRuntime().availableProcessors()).toList()

    // cpu0 usually has no online node: it cannot be taken offline
    private fun isOnline(cpu: Int): Boolean =
        readText("$CPU_DIR/cpu$cpu/online")?.let { it == "1" } ?: true

    private fun readInt(path: String): Int? = readText(path)?.toIntOrNull()

    private fun readText(path: String): String? =
        try {
            File(path).readText().trim()
        } catch (e: Exception) {
            logFailed(path, e)
            null
        }

    private fun logFailed(path: String, e: Exception) {
        // One line per path, not one per sample
        val first = synchronized(failed) { failed.add(path) }
        if (first) Log.w(TAG, "Cannot read $path: ${e.message}")
    }

    companion object {
        private const val TAG = "ZeroEngineMonitor"
        private const val CPU_DIR = "/sys/devices/system/cpu"
        private const val PROC_STAT = "/proc/stat"
        private const val MEMINFO = "/proc/meminfo"
        private const val GPU_DIR = "/sys/class/kgsl/kgsl-3d0"
        private const val GPU_CLK = "$GPU_DIR/gpuclk"
        private const val GPU_MAX_CLK = "$GPU_DIR/max_gpuclk"
        private const val GPU_BUSY = "$GPU_DIR/gpubusy"
        private const val GPU_BUSY_PERCENT = "$GPU_DIR/gpu_busy_percentage"
        private const val DEVFREQ_DIR = "/sys/class/devfreq"
        private const val MTK_GED_UTIL = "/sys/kernel/ged/hal/gpu_utilization"
        private const val MTK_GED_CUR_FREQ = "/sys/kernel/ged/hal/current_freqency"
        private const val MTK_GPUFREQ_V2_STATUS = "/proc/gpufreqv2/gpufreq_status"
        private const val MALI_PROC_UTIL = "/proc/mali/utilization"
        // In kHz, like cpufreq
        private const val DDR_FREQ = "$CPU_DIR/bus_dcvs/DDR/cur_freq"

        private val GPU_DEVFREQ_HINTS = listOf("mali", "gpufreq", "gpu", "rgx", "pvr")
        private val MTK_GPUFREQ_CUR_RE = Regex("""(?:cur_freq|freq)\s*[:=]\s*(\d+)""", RegexOption.IGNORE_CASE)
        private val MTK_GPUFREQ_MAX_RE = Regex("""max_freq\s*[:=]\s*(\d+)""", RegexOption.IGNORE_CASE)
        private val FIRST_INT_RE = Regex("""(\d+)""")

        private val WHITESPACE = Regex("\\s+")
        private val failed = HashSet<String>()

        private fun normalizeFreqHz(raw: Long): Long? =
            when {
                raw <= 0L -> null
                raw >= 10_000_000L -> raw
                raw >= 10_000L -> raw * 1000L
                else -> raw * 1_000_000L
            }

        private fun parsePercentLoad(text: String): Float? =
            text.trim().removeSuffix("%").trim().toFloatOrNull()?.div(100f)?.coerceIn(0f, 1f)

        /** "0-3,6,7" to [0, 1, 2, 3, 6, 7]; also takes the space separated form. */
        fun parseCpuList(text: String): List<Int> =
            text.split(',', ' ').filter { it.isNotBlank() }.flatMap { part ->
                val range = part.split('-')
                val from = range[0].trim().toIntOrNull() ?: return@flatMap emptyList()
                val to = range.getOrNull(1)?.trim()?.toIntOrNull() ?: from
                (from..to).toList()
            }

        private fun kb(line: String): Long? = line.split(WHITESPACE).getOrNull(1)?.toLongOrNull()

        /** "2.84 GHz" from 1 GHz up, "998 MHz" below it. */
        fun formatKhz(khz: Int?, fallback: String): String = formatHz(khz?.toLong()?.times(1000), fallback)

        fun formatHz(hz: Long?, fallback: String): String =
            when {
                hz == null || hz <= 0 -> fallback
                hz >= 1_000_000_000 -> String.format(Locale.getDefault(), "%.2f GHz", hz / 1e9)
                else -> String.format(Locale.getDefault(), "%d MHz", hz / 1_000_000)
            }

        fun formatPercent(load: Float?, fallback: String): String =
            if (load == null) fallback else String.format(Locale.getDefault(), "%d%%", (load * 100).toInt())

        fun formatBytes(bytes: Long): String =
            String.format(Locale.getDefault(), "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    }
}
