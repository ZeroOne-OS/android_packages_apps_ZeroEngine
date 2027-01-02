/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.tuning

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemProperties
import android.provider.Settings
import android.util.Log
import com.fakhrads.zeroengine.device.DeviceConfig
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.engine.NativeEngine
import com.fakhrads.zeroengine.thermal.ThermalScenario
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Expert mode: kernel knobs ZeroEngine writes itself as system_app, no root. Every choice comes
 * from the kernel (available governors, frequencies, schedulers), so nothing here is a guess.
 *
 * The device tree hands the nodes to the system user at boot (init.onyx.rc) and the sepolicy in
 * sepolicy/ lets system_app write them. TCP congestion control is a net sysctl that only root may
 * write, so ZeroEngine sets sys.zeroengine.tcp_cc and init.zeroengine.rc writes it.
 *
 * These are limits next to the others, not replacements: thermal, the power HAL (msm_performance,
 * kgsl min_clock_mhz) and KProfiles keep their own requests, and the kernel uses the tightest one.
 * cpufreq takes a new limit over from a work item, so a node read right after a write can still
 * have the old one.
 * KProfiles caps inside the walt governor, so another governor also drops those caps.
 *
 * A choice holds until reboot. With "apply at boot" it is written again on every boot, otherwise
 * the boot forgets it, so the screen never shows a value the kernel does not have.
 *
 * Safe limits, from what this ROM already runs: a CPU maximum no lower than the KProfiles Cool
 * Battery cap and a CPU minimum no higher than the Battery cap of that cluster; a GPU maximum no
 * lower and a minimum no higher than the 644 MHz floor the power HAL sets for blur
 * (EXPENSIVE_RENDERING); a minimum never above the chosen maximum. Governors that pin one
 * frequency (performance, powersave, userspace) can be picked after a warning, for this boot only.
 *
 * Full range lifts the frequency limits. It needs the thermal mode at Bypass, which also takes
 * KProfiles to Ultra High Performance (no caps; KProfiles has no off), and it ends with Bypass or
 * at reboot, when the values outside the safe limits go back to the kernel. Bypass is the loosest
 * mi_thermald scenario; the hardware limits (LMH, TSENS trips) stay, nothing can lift those.
 *
 * Only safe values are ever applied at boot. If the phone restarts within BOOT_GUARD_MS of
 * applying at boot, the next boot applies nothing and turns "apply at boot" off. A ZeroEngine that
 * dies in that time is not the phone restarting: the one that takes over finishes the wait.
 */
object KernelTweaks {

    private const val TAG = "ZeroEngineTweaks"

    // One wait per process for the trial, whoever asks first
    private val waiting = AtomicBoolean(false)

    private const val KEY_PREFIX = "kt_"
    private const val KEY_APPLY_AT_BOOT = "kt_apply_at_boot"
    // The boot (Settings.Global.BOOT_COUNT) whose choices are on trial, see restore()
    private const val KEY_BOOT_PENDING = "kt_boot_trial"
    // Full range was turned on; it holds only while the thermal mode is Bypass
    private const val KEY_FULL_RANGE = "kt_full_range"
    // Set when the boot guard turned apply at boot off, until the Expert screen has said so
    private const val KEY_GUARD_TRIPPED = "kt_guard_tripped"
    // The thermal mode Full range replaced with Bypass, put back when Full range is turned off
    private const val KEY_THERMAL_BEFORE = "kt_thermal_before"
    // The boot in which a perf lock was last taken: only then it is taken again, see resumeHolds()
    private const val KEY_HOLDS_BOOT = "kt_holds_boot"
    private const val BOOT_GUARD_MS = 120_000L
    // The value a knob had before Expert mode first changed it, for the reset
    private const val ORIG_PREFIX = "kt_orig_"

    private const val CPUFREQ = "/sys/devices/system/cpu/cpufreq"
    private const val KGSL_DEVFREQ = "/sys/class/kgsl/kgsl-3d0/devfreq"
    private const val DEVFREQ_DIR = "/sys/class/devfreq"
    private val GPU_DEVFREQ_HINTS = listOf("mali", "gpufreq", "gpu", "rgx", "pvr")
    // The POCO F7 has no kgsl devfreq class: the GPU takes its limits as clock levels in MHz instead, and a
    // level has to be one of the power levels exactly. Neither MHz node is Expert mode's alone: perfd
    // writes min_clock_mhz (see GpuFloor), and the game skin loop max_clock_mhz (see maxLimits).
    // max_clock_mhz is a PM QoS request next to thermal's own limit, which is why the ceiling goes
    // there and not to max_pwrlevel: that one perfd writes for its hints and puts back after them.
    private const val GPU_CLOCK = "/sys/class/kgsl/kgsl-3d0"
    private const val GPU_LEVELS_HZ = "$GPU_CLOCK/gpu_available_frequencies"

    /**
     * Resolves the GPU devfreq directory: Qualcomm kgsl devfreq first, then generic Mali / GPU
     * devfreq (e.g. MediaTek Dimensity / Helio) exposing available_frequencies.
     */
    private fun findGpuDevfreqDir(): String? {
        if (words(read("$KGSL_DEVFREQ/available_frequencies")).isNotEmpty()) return KGSL_DEVFREQ
        val entries = File(DEVFREQ_DIR).listFiles() ?: return null
        return entries
            .sortedBy { it.name }
            .firstOrNull { dir ->
                val lower = dir.name.lowercase()
                GPU_DEVFREQ_HINTS.any { lower.contains(it) } &&
                    !lower.contains("bus") &&
                    !lower.contains("llcc") &&
                    words(read("${dir.path}/available_frequencies")).isNotEmpty()
            }
            ?.path
    }
    /**
     * The queue of the block device Expert mode tunes: storage.block in device.json, else the first
     * UFS, eMMC or NVMe disk the kernel lists (sda before sdb).
     */
    private val BLOCK: String by lazy {
        val disk = Regex("sd[a-z]+|mmcblk\\d+|nvme\\d+n\\d+")
        val name =
            DeviceConfig.block
                ?: File("/sys/block").list()?.filter { disk.matches(it) }?.sorted()?.firstOrNull()
                ?: "sda"
        "/sys/block/$name/queue"
    }
    private const val TCP_AVAILABLE = "/proc/sys/net/ipv4/tcp_available_congestion_control"
    private const val TCP_CURRENT = "/proc/sys/net/ipv4/tcp_congestion_control"
    private const val PROP_TCP = "sys.zeroengine.tcp_cc"

    private const val KHZ = 1_000L
    private const val MHZ = 1_000_000L

    val READ_AHEAD_KB = listOf("128", "256", "512", "1024", "2048")

    // Governors that hold one frequency whatever the load
    val PINNING_GOVERNORS = setOf("performance", "powersave", "userspace")

    /**
     * The highest CPU minimum Expert mode offers for the cluster starting at [cpu]: limits.cpu in
     * device.json (on the POCO F7 the KProfiles Battery cap of kernel/sched/walt/cpufreq_walt.c),
     * else 60 % of the cluster's top frequency [topKhz].
     */
    private fun minFreqAtMost(cpu: Int, topKhz: Long?): Long =
        DeviceConfig.cpuLimit(cpu)?.minFreqAtMostKhz ?: topKhz?.let { it * 6 / 10 } ?: Long.MAX_VALUE

    /**
     * The lowest CPU maximum Expert mode offers: limits.cpu in device.json (on the POCO F7 the
     * KProfiles Cool Battery cap), else half the cluster's top frequency.
     */
    private fun maxFreqAtLeast(cpu: Int, topKhz: Long?): Long =
        DeviceConfig.cpuLimit(cpu)?.maxFreqAtLeastKhz ?: topKhz?.let { it / 2 } ?: 0L

    /**
     * The GPU floor in MHz that no GPU maximum may go under: limits.gpu_floor_mhz in device.json
     * (on the POCO F7 the kgsl floor the power HAL holds while SurfaceFlinger blurs), else the
     * middle one of the GPU's [levelsMhz].
     */
    private fun gpuFloorMhz(levelsMhz: List<Long>): Long =
        DeviceConfig.gpuFloorMhz ?: levelsMhz.sorted().getOrNull(levelsMhz.size / 2) ?: 0L

    enum class Group { CPU, SCHEDULER, GPU, STORAGE, NETWORK }

    enum class Kind { GOVERNOR, MIN_FREQ, MAX_FREQ, SCHED_BOOST, SCHEDULER, READ_AHEAD, TCP }

    /**
     * One knob. [choices] are what the kernel offers and [safe] tells the ones inside the safe
     * limits; [reset] is what the reset writes when the kernel has a neutral value (a full
     * frequency range), otherwise the saved original is used.
     */
    class Knob(
        val key: String,
        val group: Group,
        val kind: Kind,
        /** The CPU cluster ("0-1"), only for the CPU group. */
        val cpus: String?,
        val choices: List<String>,
        private val safe: (String) -> Boolean,
        /** null when the kernel value cannot be read: a HAL knob, shown by what ZeroEngine holds. */
        private val readPath: String?,
        private val writePath: String?,
        private val parse: (String) -> String?,
        val reset: String?,
        /** For a knob that goes through a HAL instead of a node: the write and whether it works. */
        private val halWrite: ((String) -> Boolean)? = null,
        private val halAvailable: (() -> Boolean)? = null,
        /** How many Hz one unit of a frequency choice is (kHz for cpufreq, MHz for kgsl levels). */
        val unitHz: Long = 1,
        /** The clock this limit is for, as it runs now, in Hz. */
        private val clockNow: (() -> Long?)? = null,
        /** Held by this process (a perf lock) and not by the kernel, so it ends with the process. */
        internal val heldHere: Boolean = false,
    ) {
        /** Inside the safe limits: what may be applied at boot and outside Full range. */
        fun isSafe(value: String): Boolean = safe(value) && !isPinning(value)

        /** A governor that holds one frequency whatever the load. */
        fun isPinning(value: String): Boolean = kind == Kind.GOVERNOR && value in PINNING_GOVERNORS

        /** What the kernel reports now (for limits, that already includes the other requests). */
        fun current(): String? = readPath?.let(::read)?.let(parse)

        val readable: Boolean get() = readPath != null

        /** The node [write] writes, null for a knob that has none. */
        internal val node: String? get() = writePath

        /** What the CPU cluster or GPU runs at now, in Hz; null for every other knob. */
        fun clockHz(): Long? = clockNow?.invoke()

        fun writable(): Boolean =
            when {
                halAvailable != null -> halAvailable.invoke()
                writePath == null -> true
                else -> runCatching { File(writePath).canWrite() }.getOrDefault(false)
            }

        internal fun write(value: String): Boolean =
            if (halWrite != null) {
                halWrite.invoke(value)
            } else if (writePath == null) {
                runCatching { SystemProperties.set(PROP_TCP, value) }
                    .onFailure { e -> Log.e(TAG, "Cannot set $PROP_TCP to $value", e) }
                    .isSuccess
            } else {
                writeFile(writePath, value)
            }

        internal fun resetValue(prefs: SharedPreferences): String? =
            reset ?: prefs.getString(ORIG_PREFIX + key, null)
    }

    /** The knobs this kernel has, that ZeroEngine can read. TCP lives on the main Device tab. */
    fun knobs(): List<Knob> = cpuKnobs() + schedulerKnobs() + gpuKnobs() + storageKnobs()

    // WALT sched_boost through perfd, see SchedBoost: 0 hands it back to perfd's own hints.
    // system_app cannot read /proc/sys/walt, and the value there mixes in perfd's own boosts.
    private fun schedulerKnobs(): List<Knob> =
        listOf(
            Knob("sched_boost", Group.SCHEDULER, Kind.SCHED_BOOST, null, listOf("0", "1"), { true },
                null, null, { it.trim() }, "0",
                halWrite = { SchedBoost.set(it == "1") }, halAvailable = SchedBoost::isSupported,
                heldHere = true)
        )

    private fun cpuKnobs(): List<Knob> {
        val policies =
            File(CPUFREQ).listFiles { f -> f.name.startsWith("policy") }
                ?.sortedBy { it.name.removePrefix("policy").toIntOrNull() ?: 0 }
                .orEmpty()
        return policies.flatMap { dir ->
            val id = dir.name
            val related = words(read("$dir/related_cpus"))
            val cpus = cpuRange(related)
            val first = related.firstOrNull()?.toIntOrNull() ?: 0
            val governors = words(read("$dir/scaling_available_governors"))
            // The prime cluster lists its top steps (boost is on) in scaling_boost_frequencies
            val freqs = (words(read("$dir/scaling_available_frequencies")) +
                    words(read("$dir/scaling_boost_frequencies")))
                .distinct()
                .sortedBy { it.toLongOrNull() }
            val min = read("$dir/cpuinfo_min_freq")?.trim()
            val max = read("$dir/cpuinfo_max_freq")?.trim()
            val top = freqs.mapNotNull { it.toLongOrNull() }.maxOrNull() ?: max?.toLongOrNull()
            val clock = { read("$dir/scaling_cur_freq")?.trim()?.toLongOrNull()?.times(KHZ) }
            listOfNotNull(
                knob("${id}_governor", Group.CPU, Kind.GOVERNOR, cpus, governors,
                    "$dir/scaling_governor", null),
                knob("${id}_min", Group.CPU, Kind.MIN_FREQ, cpus, freqs, "$dir/scaling_min_freq", min,
                    atMost(minFreqAtMost(first, top)), KHZ),
                knob("${id}_max", Group.CPU, Kind.MAX_FREQ, cpus, freqs, "$dir/scaling_max_freq", max,
                    atLeast(maxFreqAtLeast(first, top)), KHZ, clock),
            )
        }
    }

    private fun gpuKnobs(): List<Knob> {
        val devfreqDir = findGpuDevfreqDir() ?: return gpuClockKnobs()
        val devfreq = words(read("$devfreqDir/available_frequencies"))
        if (devfreq.isEmpty()) return gpuClockKnobs()
        val freqs = devfreq.distinct().sortedBy { it.toLongOrNull() }
        val rawValues = freqs.mapNotNull { it.toLongOrNull() }
        // Devfreq nodes usually report Hz, while some MediaTek/vendor drivers report kHz
        val unitHz = if ((rawValues.maxOrNull() ?: 0L) >= 10_000_000L) 1L else KHZ
        val toMhzDiv = MHZ / unitHz
        val floorRaw = gpuFloorMhz(rawValues.map { it / toMhzDiv }) * toMhzDiv
        val clockReader: () -> Long? = {
            read("$devfreqDir/cur_freq")?.trim()?.toLongOrNull()?.times(unitHz) ?: gpuClockHz()
        }
        return listOfNotNull(
            knob("gpu_governor", Group.GPU, Kind.GOVERNOR, null,
                words(read("$devfreqDir/available_governors")), "$devfreqDir/governor", null),
            // 0 drops ZeroEngine's request: devfreq goes back to the full range
            knob("gpu_min", Group.GPU, Kind.MIN_FREQ, null, freqs, "$devfreqDir/min_freq", "0",
                atMost(floorRaw), unitHz),
            knob("gpu_max", Group.GPU, Kind.MAX_FREQ, null, freqs, "$devfreqDir/max_freq", "0",
                atLeast(floorRaw), unitHz, clockNow = clockReader),
        )
    }

    private fun gpuClockHz(): Long? = read("$GPU_CLOCK/gpuclk")?.trim()?.toLongOrNull()

    /**
     * The GPU limits for a GPU without a devfreq class, which is what onyx has: the levels come from
     * gpu_available_frequencies in Hz, highest first, and are offered as whole MHz, because the MHz
     * nodes only accept a level that exists in the current speed bin.
     */
    private fun gpuClockKnobs(): List<Knob> {
        // The position is kgsl's power level: 0 is the highest clock
        val table = words(read(GPU_LEVELS_HZ)).mapNotNull { it.toLongOrNull()?.div(MHZ) }
        val levels = table.distinct().sorted().map { it.toString() }
        if (levels.isEmpty()) return emptyList()
        val floorMhz = gpuFloorMhz(table)
        val lowest = levels.first()
        val min =
            if (GpuFloor.isSupported()) {
                Knob("gpu_min", Group.GPU, Kind.MIN_FREQ, null, levels, atMost(floorMhz),
                    "$GPU_CLOCK/min_clock_mhz", null, { it.trim() }, lowest,
                    halWrite = { GpuFloor.set(if (it == lowest) null else it.toInt()) },
                    halAvailable = { true }, unitHz = MHZ, heldHere = true)
            } else {
                knob("gpu_min", Group.GPU, Kind.MIN_FREQ, null, levels, "$GPU_CLOCK/min_clock_mhz",
                    null, atMost(floorMhz), MHZ)
            }
        val max =
            knob("gpu_max", Group.GPU, Kind.MAX_FREQ, null, levels, "$GPU_CLOCK/max_clock_mhz",
                // Not the value it had: reading it gives the thermal limit of that moment
                levels.last(), atLeast(floorMhz), MHZ, ::gpuClockHz)
        return listOfNotNull(min, max)
    }

    private fun storageKnobs(): List<Knob> {
        // "mq-deadline kyber [none]": the selected one is in brackets
        val schedulers = words(read("$BLOCK/scheduler")?.replace("[", "")?.replace("]", ""))
        return listOfNotNull(
            Knob("io_scheduler", Group.STORAGE, Kind.SCHEDULER, null, schedulers, { true },
                "$BLOCK/scheduler", "$BLOCK/scheduler",
                { s -> Regex("""\[([^\]]+)]""").find(s)?.groupValues?.get(1) }, null)
                .takeIf { schedulers.size > 1 },
            knob("io_read_ahead", Group.STORAGE, Kind.READ_AHEAD, null, READ_AHEAD_KB,
                "$BLOCK/read_ahead_kb", null),
        )
    }

    private fun networkKnobs(): List<Knob> {
        val algorithms = words(read(TCP_AVAILABLE))
        if (algorithms.size < 2) return emptyList()
        return listOf(
            Knob("tcp_cc", Group.NETWORK, Kind.TCP, null, algorithms, { true }, TCP_CURRENT, null,
                { it.trim() }, null)
        )
    }

    private fun knob(
        key: String,
        group: Group,
        kind: Kind,
        cpus: String?,
        choices: List<String>,
        path: String,
        reset: String?,
        safe: (String) -> Boolean = { true },
        unitHz: Long = 1,
        clockNow: (() -> Long?)? = null,
    ): Knob? {
        // A governor list of one has nothing to choose
        val least = if (kind == Kind.GOVERNOR) 2 else 1
        if (choices.size < least || read(path) == null) return null
        return Knob(key, group, kind, cpus, choices, safe, path, path, { it.trim() }, reset,
            unitHz = unitHz, clockNow = clockNow)
    }

    private fun atMost(limit: Long): (String) -> Boolean = { (it.toLongOrNull() ?: Long.MAX_VALUE) <= limit }

    private fun atLeast(limit: Long): (String) -> Boolean = { (it.toLongOrNull() ?: 0) >= limit }

    /** Full range is on and still allowed (the thermal mode is Bypass). */
    fun fullRange(context: Context): Boolean =
        prefs(context).getBoolean(KEY_FULL_RANGE, false) && isBypass(EnginePrefs(context).thermalMode)

    /**
     * Turns Full range on (with the thermal mode at Bypass, which takes KProfiles along) or off
     * (the values outside the safe limits go back to the kernel and so does the thermal mode).
     */
    fun setFullRange(context: Context, enabled: Boolean) {
        val prefs = prefs(context)
        val engine = EnginePrefs(context)
        if (enabled) {
            if (!isBypass(engine.thermalMode)) {
                prefs.edit().putString(KEY_THERMAL_BEFORE, engine.thermalMode).apply()
            }
            prefs.edit().putBoolean(KEY_FULL_RANGE, true).apply()
            engine.thermalMode = ThermalScenario.MODE_BYPASS
            Log.w(TAG, "Full range on: thermal Bypass, KProfiles uncapped")
        } else {
            prefs.edit().remove(KEY_FULL_RANGE).apply()
            enforceSafe(context)
            restoreThermal(context)
        }
    }

    /** Puts back the thermal mode Full range replaced, if Full range set Bypass. */
    private fun restoreThermal(context: Context) {
        val prefs = prefs(context)
        val before = prefs.getString(KEY_THERMAL_BEFORE, null) ?: return
        prefs.edit().remove(KEY_THERMAL_BEFORE).apply()
        val engine = EnginePrefs(context)
        // A thermal mode picked after Full range is the user's, keep it
        if (isBypass(engine.thermalMode)) {
            engine.thermalMode = before
            Log.i(TAG, "Thermal mode back to $before")
        }
    }

    /** Outside Full range, gives every value outside the safe limits back to the kernel. */
    fun enforceSafe(context: Context) {
        if (fullRange(context)) return
        val prefs = prefs(context)
        prefs.edit().remove(KEY_FULL_RANGE).apply()
        // Bypass left from the Performance tab: the thermal mode there is the user's now
        if (!isBypass(EnginePrefs(context).thermalMode)) {
            prefs.edit().remove(KEY_THERMAL_BEFORE).apply()
        }
        knobs().forEach { knob ->
            val value = chosen(context, knob) ?: return@forEach
            // Pinning governors are allowed outside Full range, after their warning
            if (knob.isSafe(value) || knob.isPinning(value)) return@forEach
            knob.resetValue(prefs)?.let { knob.write(it) }
            prefs.edit().remove(KEY_PREFIX + knob.key).apply()
            Log.i(TAG, "${knob.key} = $value is outside the safe limits, back to the kernel")
        }
    }

    private fun isBypass(mode: String) =
        mode == ThermalScenario.MODE_BYPASS || mode == ThermalScenario.MODE_NO_LIMITS

    fun applyAtBoot(context: Context): Boolean = prefs(context).getBoolean(KEY_APPLY_AT_BOOT, false)

    /** True after the boot guard turned apply at boot off, until [clearGuardTripped]. */
    fun guardTripped(context: Context): Boolean = prefs(context).getBoolean(KEY_GUARD_TRIPPED, false)

    fun clearGuardTripped(context: Context) {
        prefs(context).edit().remove(KEY_GUARD_TRIPPED).apply()
    }

    fun setApplyAtBoot(context: Context, enabled: Boolean) =
        prefs(context).edit().putBoolean(KEY_APPLY_AT_BOOT, enabled).apply()

    /**
     * [knob]'s choices now: inside the safe limits unless Full range is on, and a minimum at or
     * below the chosen maximum, and the other way. Governors list everything; pinning ones warn.
     */
    fun choices(context: Context, knob: Knob, all: List<Knob>): List<String> {
        val pair = when (knob.kind) {
            Kind.MIN_FREQ -> Kind.MAX_FREQ
            Kind.MAX_FREQ -> Kind.MIN_FREQ
            else -> return knob.choices
        }
        val base = if (fullRange(context)) knob.choices else knob.choices.filter(knob::isSafe)
        val other = all.firstOrNull { it.group == knob.group && it.cpus == knob.cpus && it.kind == pair }
        val bound = other?.let { chosen(context, it) }?.toLongOrNull() ?: return base
        return base.filter {
            val f = it.toLongOrNull() ?: return@filter false
            if (knob.kind == Kind.MIN_FREQ) f <= bound else f >= bound
        }
    }

    /** The value Expert mode set for [knob], or null if it was left to the kernel. */
    fun chosen(context: Context, knob: Knob): String? =
        prefs(context).getString(KEY_PREFIX + knob.key, null)

    /** Writes [value] now and remembers it; @return false if the kernel refused it. */
    fun set(context: Context, knob: Knob, value: String): Boolean {
        val prefs = prefs(context)
        val origKey = ORIG_PREFIX + knob.key
        if (!prefs.contains(origKey)) {
            knob.current()?.let { prefs.edit().putString(origKey, it).apply() }
        }
        val ok = knob.write(value)
        Log.i(TAG, "${knob.key} = $value" + if (ok) "" else " failed")
        if (ok) prefs.edit().putString(KEY_PREFIX + knob.key, value).apply()
        if (ok && knob.heldHere) prefs.edit().putInt(KEY_HOLDS_BOOT, bootCount(context)).apply()
        return ok
    }

    /**
     * Takes the perf locks again that a ZeroEngine that died in this boot held: unlike a node, they
     * end with the process. Off the main thread.
     */
    fun resumeHolds(context: Context) {
        if (prefs(context).getInt(KEY_HOLDS_BOOT, -1) != bootCount(context)) return
        knobs().filter { it.heldHere }.forEach { knob ->
            val value = chosen(context, knob) ?: return@forEach
            if (!knob.write(value)) Log.w(TAG, "Cannot hold ${knob.key} = $value again")
        }
    }

    /**
     * The chosen maximums by node. The game skin loop writes the same nodes and has to stay at or
     * below these: a node holds one request, so its cap takes the place of the one chosen here.
     */
    fun maxLimits(context: Context): Map<String, Long> {
        if (!hasMaxLimits(context)) return emptyMap()
        return knobs().filter { it.kind == Kind.MAX_FREQ }.mapNotNull { knob ->
            val node = knob.node ?: return@mapNotNull null
            chosen(context, knob)?.toLongOrNull()?.let { node to it }
        }.toMap()
    }

    private fun hasMaxLimits(context: Context): Boolean =
        prefs(context).all.keys.any {
            it.startsWith(KEY_PREFIX) && it.endsWith("_max") && !it.startsWith(ORIG_PREFIX)
        }

    /**
     * Writes the chosen maximums again: after the game skin loop let go of the nodes it shares with
     * them, and before zeroengined starts its loop, which keeps to what was last written through it.
     */
    fun reapplyLimits(context: Context) {
        if (!hasMaxLimits(context)) return
        knobs().filter { it.kind == Kind.MAX_FREQ }.forEach { knob ->
            val value = chosen(context, knob) ?: return@forEach
            if (!knob.write(value)) Log.w(TAG, "Cannot write ${knob.key} = $value again")
        }
    }

    /**
     * Puts [knob] back to [previous], the value Expert mode had set before, or to the kernel's own
     * value when it had set none. For the timed undo of a new CPU or GPU limit.
     */
    fun revert(context: Context, knob: Knob, previous: String?): Boolean {
        if (previous != null) return set(context, knob, previous)
        val prefs = prefs(context)
        val original = knob.reset ?: prefs.getString(ORIG_PREFIX + knob.key, null) ?: return false
        val ok = knob.write(original)
        Log.i(TAG, "${knob.key} back to $original" + if (ok) "" else " failed")
        if (ok) prefs.edit().remove(KEY_PREFIX + knob.key).apply()
        return ok
    }

    /**
     * Gives every knob back to the kernel: neutral range, or the value it had before. Ends Full
     * range too, with the thermal mode it replaced.
     */
    fun resetAll(context: Context) {
        val prefs = prefs(context)
        // Governors first: a frequency limit written under one governor holds under the next
        knobs().sortedBy { it.kind != Kind.GOVERNOR }.forEach { knob ->
            if (chosen(context, knob) == null) return@forEach
            knob.resetValue(prefs)?.let { knob.write(it) }
        }
        val thermalBefore = prefs.getString(KEY_THERMAL_BEFORE, null)
        forget(prefs)
        // forget() dropped KEY_THERMAL_BEFORE with the rest; put it back for restoreThermal()
        thermalBefore?.let { prefs.edit().putString(KEY_THERMAL_BEFORE, it).apply() }
        restoreThermal(context)
        Log.i(TAG, "Reset every knob")
    }

    /**
     * At boot: write the saved choices again, or forget them (a boot already reset the kernel).
     * Blocks for BOOT_GUARD_MS, so call it off the main thread: a boot that does not get that far
     * after applying leaves KEY_BOOT_PENDING behind, and the next boot gives up on the choices.
     * A process that dies in between does not: see resumeTrial().
     */
    fun restore(context: Context) {
        val prefs = prefs(context)
        // Full range and the Bypass it needs never survive a reboot (BootReceiver drops Bypass)
        prefs.edit().remove(KEY_FULL_RANGE).remove(KEY_THERMAL_BEFORE).commit()
        if (prefs.contains(KEY_BOOT_PENDING)) {
            Log.w(TAG, "The last boot restarted after applying; apply at boot is off now")
            prefs.edit()
                .putBoolean(KEY_APPLY_AT_BOOT, false)
                .putBoolean(KEY_GUARD_TRIPPED, true)
                .remove(KEY_BOOT_PENDING)
                .commit()
        }
        if (!prefs.getBoolean(KEY_APPLY_AT_BOOT, false)) {
            forget(prefs)
            return
        }
        prefs.edit().putInt(KEY_BOOT_PENDING, bootCount(context)).commit()
        knobs().sortedBy { it.kind != Kind.GOVERNOR }.forEach { knob ->
            val value = chosen(context, knob) ?: return@forEach
            when {
                // Pinning governors and Full range values hold for one boot
                !knob.isSafe(value) -> prefs.edit().remove(KEY_PREFIX + knob.key).commit()
                !knob.write(value) -> Log.w(TAG, "Cannot restore ${knob.key} = $value")
                knob.heldHere -> prefs.edit().putInt(KEY_HOLDS_BOOT, bootCount(context)).commit()
            }
        }
        Log.i(TAG, "Restored the saved knobs")
        waitOutTrial(prefs)
    }

    /**
     * For a ZeroEngine that starts in the middle of a boot: a trial that restore() began in this
     * same boot was left by a process that died, with the phone still up. It is finished here, so
     * it is not held against the next boot.
     */
    fun resumeTrial(context: Context) {
        val prefs = prefs(context)
        if (!prefs.contains(KEY_BOOT_PENDING)) return
        if (prefs.getInt(KEY_BOOT_PENDING, -1) != bootCount(context)) return
        Thread { waitOutTrial(prefs) }.start()
    }

    private fun waitOutTrial(prefs: SharedPreferences) {
        if (!waiting.compareAndSet(false, true)) return
        Thread.sleep(BOOT_GUARD_MS)
        prefs.edit().remove(KEY_BOOT_PENDING).commit()
    }

    private fun bootCount(context: Context): Int =
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)

    private fun forget(prefs: SharedPreferences) {
        val editor = prefs.edit()
        prefs.all.keys
            .filter {
                it.startsWith(KEY_PREFIX) && it != KEY_APPLY_AT_BOOT && it != KEY_BOOT_PENDING &&
                    it != KEY_GUARD_TRIPPED
            }
            .forEach(editor::remove)
        editor.apply()
    }

    private fun prefs(context: Context) = EnginePrefs.store(context)

    private fun words(text: String?): List<String> =
        text?.trim()?.split(Regex("\\s+"))?.filter { it.isNotEmpty() }.orEmpty()

    private fun cpuRange(cpus: List<String>): String =
        if (cpus.size > 1) "${cpus.first()}-${cpus.last()}" else cpus.firstOrNull().orEmpty()

    private fun read(path: String): String? = runCatching { File(path).readText() }.getOrNull()

    private fun writeFile(path: String, value: String): Boolean =
        runCatching { NativeEngine.writeNode(path, value) }
            .onFailure { e -> Log.e(TAG, "Cannot write \"$value\" to $path", e) }
            .isSuccess
}
