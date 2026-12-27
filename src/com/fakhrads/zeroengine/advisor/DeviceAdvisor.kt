/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.advisor

import android.content.Context
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.engine.EnginePrefs
import com.fakhrads.zeroengine.kprofiles.KProfiles
import com.fakhrads.zeroengine.monitor.SystemMonitor
import com.fakhrads.zeroengine.thermal.ThermalScenario
import java.util.Locale
import kotlin.math.roundToInt

enum class DeviceStatus {
    OPTIMAL,
    WARM,
    LAGGY,
    HOT,
}

enum class DeviceIssue {
    OVERHEAT_CHARGING,
    OVERHEAT_THERMAL,
    THERMAL_THROTTLING,
    PROFILE_CAPPED,
    HIGH_CPU_LOAD,
    HIGH_GPU_LOAD,
    HIGH_RAM_PRESSURE,
    WARM_CHARGING,
    WARM_USAGE,
    NONE,
}

/** Live device telemetry snapshot normalized for rule-based diagnosis and on-device AI rewording. */
data class DeviceFacts(
    val boardC: Float?,
    val cpuC: Float?,
    val batteryC: Float?,
    val cpuLoadPct: Int?,
    val gpuLoadPct: Int?,
    val cpuCurMhz: Int?,
    val cpuMaxMhz: Int?,
    val cpuHwMaxMhz: Int?,
    val cpuCapPct: Int?,
    val gpuCurMhz: Int?,
    val ramUsedPct: Int?,
    val ramAvailMb: Int?,
    val batteryLevel: Int?,
    val charging: Boolean,
    val chargeWatts: Int?,
    val kprofilesMode: String,
    val thermalMode: String,
) {
    fun numbers(): Set<String> = buildSet {
        boardC?.let { add(one(it)) }
        cpuC?.let { add(one(it)) }
        batteryC?.let { add(one(it)) }
        cpuLoadPct?.let { add(it.toString()) }
        gpuLoadPct?.let { add(it.toString()) }
        cpuMaxMhz?.let { add(it.toString()) }
        cpuHwMaxMhz?.let { add(it.toString()) }
        cpuCapPct?.let { add(it.toString()) }
        ramUsedPct?.let { add(it.toString()) }
        ramAvailMb?.let { add(it.toString()) }
        chargeWatts?.let { add(it.toString()) }
    }

    companion object {
        fun one(value: Float): String = String.format(Locale.ROOT, "%.1f", value)

        fun from(snapshot: SystemMonitor.Snapshot, prefs: EnginePrefs): DeviceFacts {
            val prime =
                snapshot.clusters.maxByOrNull { it.hwMaxKhz ?: it.maxKhz ?: it.curKhz ?: 0 }
            val curMhz = prime?.curKhz?.let { it / 1000 }
            val maxMhz = prime?.maxKhz?.let { it / 1000 }
            val hwMaxMhz = prime?.hwMaxKhz?.let { it / 1000 }
            val capPct =
                if (maxMhz != null && hwMaxMhz != null && hwMaxMhz > 0) {
                    ((maxMhz.toFloat() / hwMaxMhz.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
                } else {
                    null
                }
            val mem = snapshot.memory
            val ramUsedPct =
                if (mem != null && mem.totalBytes > 0L) {
                    ((mem.usedBytes.toDouble() / mem.totalBytes.toDouble()) * 100.0)
                        .roundToInt()
                        .coerceIn(0, 100)
                } else {
                    null
                }
            val ramAvailMb = mem?.availableBytes?.let { (it / (1024L * 1024L)).toInt() }
            val watts = snapshot.battery.watts?.let { kotlin.math.abs(it).roundToInt() }

            return DeviceFacts(
                boardC = snapshot.temps.board,
                cpuC = snapshot.temps.cpu,
                batteryC = snapshot.battery.celsius ?: snapshot.temps.battery,
                cpuLoadPct = snapshot.cpuLoad?.let { (it * 100f).roundToInt().coerceIn(0, 100) },
                gpuLoadPct = snapshot.gpu.load?.let { (it * 100f).roundToInt().coerceIn(0, 100) },
                cpuCurMhz = curMhz,
                cpuMaxMhz = maxMhz,
                cpuHwMaxMhz = hwMaxMhz,
                cpuCapPct = capPct,
                gpuCurMhz = snapshot.gpu.curHz?.let { (it / 1_000_000L).toInt() },
                ramUsedPct = ramUsedPct,
                ramAvailMb = ramAvailMb,
                batteryLevel = snapshot.battery.level,
                charging = snapshot.battery.charging,
                chargeWatts = watts,
                kprofilesMode = prefs.kprofilesMode,
                thermalMode = prefs.thermalMode,
            )
        }
    }
}

data class DeviceDiagnosis(
    val status: DeviceStatus,
    val issue: DeviceIssue,
    val summary: String,
    val advice: String,
    val rewordedByAi: Boolean = false,
)

/**
 * Diagnoses current device health (normal, warm, laggy/throttled, or hot) from live telemetry.
 * The classification and advice are deterministic so small on-device models never misread numbers;
 * when the LiteRT-LM model is enabled, it rewords the summary naturally in the user's language.
 */
object DeviceAdvisor {
    internal const val BOARD_HOT_C = 43f
    private const val BATTERY_HOT_C = 41f
    private const val CPU_HOT_C = 75f

    internal const val BOARD_WARM_C = 38f
    private const val BATTERY_WARM_C = 38f
    private const val CPU_WARM_C = 62f

    private const val THROTTLE_CAP_PCT = 82
    private const val PROFILE_CAP_PCT = 86
    private const val HIGH_CPU_PCT = 80
    private const val HIGH_GPU_PCT = 85
    private const val HIGH_RAM_PCT = 88

    private val NUMBER_REGEX = Regex("\\d+(?:\\.\\d+)?")
    private const val MAX_AI_CHARS = 260

    fun diagnose(context: Context, f: DeviceFacts): DeviceDiagnosis {
        val board = f.boardC
        val cpu = f.cpuC
        val bat = f.batteryC
        val hot =
            (board != null && board >= BOARD_HOT_C) ||
                (bat != null && bat >= BATTERY_HOT_C) ||
                (cpu != null && cpu >= CPU_HOT_C)
        val warm =
            (board != null && board >= BOARD_WARM_C) ||
                (bat != null && bat >= BATTERY_WARM_C) ||
                (cpu != null && cpu >= CPU_WARM_C)
        val lowPowerProfile =
            f.kprofilesMode == KProfiles.MODE_COOL_BATTERY ||
                f.kprofilesMode == KProfiles.MODE_BATTERY ||
                f.thermalMode == ThermalScenario.MODE_ULTRA_COOL

        val (status, issue) =
            when {
                hot && f.charging && (f.chargeWatts ?: 0) >= 8 ->
                    DeviceStatus.HOT to DeviceIssue.OVERHEAT_CHARGING
                hot ->
                    DeviceStatus.HOT to DeviceIssue.OVERHEAT_THERMAL
                f.cpuCapPct != null && f.cpuCapPct < THROTTLE_CAP_PCT && warm ->
                    DeviceStatus.LAGGY to DeviceIssue.THERMAL_THROTTLING
                lowPowerProfile && (f.cpuCapPct == null || f.cpuCapPct < PROFILE_CAP_PCT) ->
                    DeviceStatus.LAGGY to DeviceIssue.PROFILE_CAPPED
                (f.cpuLoadPct ?: 0) >= HIGH_CPU_PCT ->
                    DeviceStatus.LAGGY to DeviceIssue.HIGH_CPU_LOAD
                (f.gpuLoadPct ?: 0) >= HIGH_GPU_PCT ->
                    DeviceStatus.LAGGY to DeviceIssue.HIGH_GPU_LOAD
                (f.ramUsedPct ?: 0) >= HIGH_RAM_PCT ->
                    DeviceStatus.LAGGY to DeviceIssue.HIGH_RAM_PRESSURE
                warm && f.charging ->
                    DeviceStatus.WARM to DeviceIssue.WARM_CHARGING
                warm ->
                    DeviceStatus.WARM to DeviceIssue.WARM_USAGE
                else ->
                    DeviceStatus.OPTIMAL to DeviceIssue.NONE
            }

        val summary = buildTemplateSummary(context, f, issue)
        val advice = buildAdvice(context, issue)
        return DeviceDiagnosis(status = status, issue = issue, summary = summary, advice = advice)
    }

    private fun buildTemplateSummary(context: Context, f: DeviceFacts, issue: DeviceIssue): String {
        val mainTemp = f.boardC ?: f.batteryC ?: f.cpuC
        val tempStr = mainTemp?.let(DeviceFacts::one) ?: "--"
        val cpuLoad = f.cpuLoadPct ?: 0
        val capPct = f.cpuCapPct ?: 100
        val maxMhz = f.cpuMaxMhz ?: 0
        val hwMaxMhz = f.cpuHwMaxMhz ?: 0
        val gpuLoad = f.gpuLoadPct ?: 0
        val ramPct = f.ramUsedPct ?: 0
        val ramAvail = f.ramAvailMb ?: 0
        val watts = f.chargeWatts ?: 0

        return when (issue) {
            DeviceIssue.OVERHEAT_CHARGING ->
                context.getString(R.string.device_ai_sum_overheat_charging, tempStr, watts)
            DeviceIssue.OVERHEAT_THERMAL ->
                context.getString(R.string.device_ai_sum_overheat_thermal, tempStr, cpuLoad)
            DeviceIssue.THERMAL_THROTTLING ->
                context.getString(R.string.device_ai_sum_throttling, capPct, maxMhz, hwMaxMhz, tempStr)
            DeviceIssue.PROFILE_CAPPED ->
                context.getString(R.string.device_ai_sum_profile_capped, capPct, maxMhz)
            DeviceIssue.HIGH_CPU_LOAD ->
                context.getString(R.string.device_ai_sum_high_cpu, cpuLoad, tempStr)
            DeviceIssue.HIGH_GPU_LOAD ->
                context.getString(R.string.device_ai_sum_high_gpu, gpuLoad, tempStr)
            DeviceIssue.HIGH_RAM_PRESSURE ->
                context.getString(R.string.device_ai_sum_high_ram, ramPct, ramAvail)
            DeviceIssue.WARM_CHARGING ->
                context.getString(R.string.device_ai_sum_warm_charging, tempStr, watts)
            DeviceIssue.WARM_USAGE ->
                context.getString(R.string.device_ai_sum_warm_usage, tempStr, cpuLoad)
            DeviceIssue.NONE ->
                context.getString(R.string.device_ai_sum_optimal, tempStr, cpuLoad, capPct)
        }
    }

    private fun buildAdvice(context: Context, issue: DeviceIssue): String =
        context.getString(
            when (issue) {
                DeviceIssue.OVERHEAT_CHARGING -> R.string.device_ai_adv_overheat_charging
                DeviceIssue.OVERHEAT_THERMAL -> R.string.device_ai_adv_overheat_thermal
                DeviceIssue.THERMAL_THROTTLING -> R.string.device_ai_adv_throttling
                DeviceIssue.PROFILE_CAPPED -> R.string.device_ai_adv_profile_capped
                DeviceIssue.HIGH_CPU_LOAD -> R.string.device_ai_adv_high_cpu
                DeviceIssue.HIGH_GPU_LOAD -> R.string.device_ai_adv_high_gpu
                DeviceIssue.HIGH_RAM_PRESSURE -> R.string.device_ai_adv_high_ram
                DeviceIssue.WARM_CHARGING -> R.string.device_ai_adv_warm_charging
                DeviceIssue.WARM_USAGE -> R.string.device_ai_adv_warm_usage
                DeviceIssue.NONE -> R.string.device_ai_adv_optimal
            }
        )

    /** Builds the system + user prompts for LiteRT-LM to naturally reword the deterministic summary. */
    fun buildPrompts(f: DeviceFacts, base: DeviceDiagnosis): Pair<String, String> {
        val system =
            """Rewrite the device health summary as ONE natural sentence for a smartphone user, in the exact same language as the Draft sentence.
Rules:
1. Write exactly one concise sentence ending with a period. No bullet points, no markdown, no braces.
2. Keep the exact numbers from the Draft sentence unchanged. Do not invent new numbers or change units.
3. Do not add extra advice (advice is shown separately)."""

        val user =
            buildString {
                appendLine("status: ${base.status.name.lowercase(Locale.ROOT)}")
                f.boardC?.let { appendLine("board_c: ${DeviceFacts.one(it)}") }
                f.cpuC?.let { appendLine("cpu_c: ${DeviceFacts.one(it)}") }
                f.batteryC?.let { appendLine("battery_c: ${DeviceFacts.one(it)}") }
                f.cpuLoadPct?.let { appendLine("cpu_load_pct: $it") }
                f.cpuCapPct?.let { appendLine("cpu_max_cap_pct: $it") }
                f.cpuMaxMhz?.let { appendLine("cpu_max_mhz: $it") }
                f.gpuLoadPct?.let { appendLine("gpu_load_pct: $it") }
                f.ramUsedPct?.let { appendLine("ram_used_pct: $it") }
                appendLine("Draft: ${base.summary}")
            }
        return system to user
    }

    /** Accepts the model's reworded sentence only if it is clean and invents no new numbers. */
    fun validateReword(f: DeviceFacts, reply: String?): String? {
        val text = reply?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_AI_CHARS } ?: return null
        if (text.contains('\n') || text.any { it == '{' || it == '}' || it == '`' || it == '*' }) {
            return null
        }
        val allowed = f.numbers()
        val found = NUMBER_REGEX.findAll(text.replace(',', '.')).map { it.value }.toSet()
        if ((found - allowed).isNotEmpty()) return null
        return if (text.endsWith(".") || text.endsWith("!")) text else "$text."
    }

    /** Builds system + user prompts for interactive device Q&A grounded in live telemetry. */
    fun buildChatPrompts(f: DeviceFacts, base: DeviceDiagnosis, question: String): Pair<String, String> {
        val system =
            """You are ZeroEngine Device AI, an on-device smartphone health assistant.
Answer the user's question in the EXACT same language as the Question, using ONLY the provided live telemetry and diagnosis.
Rules:
1. Keep the answer concise (1 to 3 short sentences), helpful, and conversational. No markdown, no bullet points, no code blocks.
2. Never invent numbers, specs, or sensor readings that are not in the telemetry below.
3. Give practical advice based on the live state when relevant."""

        val user =
            buildString {
                appendLine("status: ${base.status.name.lowercase(Locale.ROOT)}")
                appendLine("issue: ${base.issue.name.lowercase(Locale.ROOT)}")
                f.boardC?.let { appendLine("board_c: ${DeviceFacts.one(it)}") }
                f.cpuC?.let { appendLine("cpu_c: ${DeviceFacts.one(it)}") }
                f.batteryC?.let { appendLine("battery_c: ${DeviceFacts.one(it)}") }
                f.cpuLoadPct?.let { appendLine("cpu_load_pct: $it") }
                f.cpuCurMhz?.let { appendLine("cpu_cur_mhz: $it") }
                f.cpuMaxMhz?.let { appendLine("cpu_max_mhz: $it") }
                f.cpuHwMaxMhz?.let { appendLine("cpu_hw_max_mhz: $it") }
                f.cpuCapPct?.let { appendLine("cpu_max_cap_pct: $it") }
                f.gpuLoadPct?.let { appendLine("gpu_load_pct: $it") }
                f.gpuCurMhz?.let { appendLine("gpu_cur_mhz: $it") }
                f.ramUsedPct?.let { appendLine("ram_used_pct: $it") }
                f.ramAvailMb?.let { appendLine("ram_avail_mb: $it") }
                f.batteryLevel?.let { appendLine("battery_level_pct: $it") }
                appendLine("charging: ${f.charging}")
                f.chargeWatts?.let { appendLine("charge_watts: $it") }
                appendLine("thermal_mode: ${f.thermalMode}")
                appendLine("kprofiles_mode: ${f.kprofilesMode}")
                appendLine("diagnosis_summary: ${base.summary}")
                appendLine("diagnosis_advice: ${base.advice}")
                appendLine("Question: ${question.trim()}")
            }
        return system to user
    }

    /** Cleans up an on-device model chat reply while rejecting malformed output. */
    fun validateChatReply(reply: String?): String? {
        val text =
            reply
                ?.trim()
                ?.replace(Regex("\\s+"), " ")
                ?.takeIf { it.isNotEmpty() && it.length <= MAX_CHAT_CHARS }
                ?: return null
        if (text.any { it == '{' || it == '}' || it == '`' }) return null
        return text
    }

    /** Instant telemetry-grounded answer used when the on-device LiteRT-LM model is unavailable. */
    fun answerLocally(context: Context, f: DeviceFacts, base: DeviceDiagnosis, question: String): String {
        val q = question.lowercase(Locale.getDefault())
        val boardStr = f.boardC?.let(DeviceFacts::one) ?: "--"
        val cpuStr = f.cpuC?.let(DeviceFacts::one) ?: "--"
        val batStr = f.batteryC?.let(DeviceFacts::one) ?: "--"

        return when {
            q.containsAny("panas", "suhu", "temp", "heat", "hot", "warm", "hangat", "dingin", "cool", "overheat") ->
                context.getString(R.string.device_ai_chat_ans_temp, boardStr, cpuStr, batStr, base.advice)

            q.containsAny("lag", "patah", "lemot", "throttl", "cpu", "gpu", "fps", "clock", "mhz", "ghz", "performa", "perf") ->
                context.getString(
                    R.string.device_ai_chat_ans_perf,
                    f.cpuLoadPct ?: 0,
                    f.cpuMaxMhz ?: 0,
                    f.cpuCapPct ?: 100,
                    f.gpuLoadPct ?: 0,
                    base.advice,
                )

            q.containsAny("baterai", "batre", "battery", "charg", "cas", "watt", "daya", "bypass") -> {
                val chargeDesc =
                    if (f.charging) {
                        context.getString(R.string.device_ai_chat_ans_charging_on, f.chargeWatts ?: 0)
                    } else {
                        context.getString(R.string.device_ai_chat_ans_charging_off)
                    }
                context.getString(
                    R.string.device_ai_chat_ans_battery,
                    f.batteryLevel ?: 0,
                    batStr,
                    chargeDesc,
                    base.advice,
                )
            }

            q.containsAny("ram", "memori", "memory") ->
                context.getString(
                    R.string.device_ai_chat_ans_ram,
                    f.ramUsedPct ?: 0,
                    f.ramAvailMb ?: 0,
                    base.advice,
                )

            else ->
                context.getString(R.string.device_ai_chat_ans_general, base.summary, base.advice)
        }
    }

    private fun String.containsAny(vararg keywords: String): Boolean = keywords.any { contains(it) }

    private const val MAX_CHAT_CHARS = 480
}
