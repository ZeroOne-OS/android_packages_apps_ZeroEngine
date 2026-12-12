/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.net

import android.content.Context
import android.os.SystemProperties
import android.util.Log
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.device.DeviceConfig
import com.fakhrads.zeroengine.device.FeatureName
import com.fakhrads.zeroengine.engine.EnginePrefs
import java.io.File

/**
 * Reads available TCP congestion control algorithms from `/proc/sys/net/ipv4` (`proc_net`) and
 * applies the user's choice via `sys.zeroengine.tcp_cc` (`init.zeroengine.rc`).
 */
object TcpCongestion {
    private const val TAG = "ZeroEngineTcp"
    private const val TCP_AVAILABLE = "/proc/sys/net/ipv4/tcp_available_congestion_control"
    private const val TCP_CURRENT = "/proc/sys/net/ipv4/tcp_congestion_control"
    private const val PROP_TCP = "sys.zeroengine.tcp_cc"

    /** Algorithms offered by the running kernel, putting `bbr` (BBRv3) and `cubic` first. */
    fun available(): List<String> {
        if (DeviceConfig.isFeatureDisabled(FeatureName.TCP)) return emptyList()
        val raw = runCatching { File(TCP_AVAILABLE).readText() }.getOrNull() ?: return emptyList()
        val list = raw.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.distinct()
        return list.sortedBy {
            when (it) {
                "bbr" -> 0
                "cubic" -> 1
                else -> 2
            }
        }
    }

    /** Currently active TCP congestion control algorithm in the kernel. */
    fun current(): String? =
        runCatching { File(TCP_CURRENT).readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }

    /** Applies [algo] immediately via `init.zeroengine.rc` and persists it across reboots. */
    fun select(context: Context, algo: String): Boolean {
        val ok =
            runCatching { SystemProperties.set(PROP_TCP, algo) }
                .onFailure { e -> Log.e(TAG, "Cannot set $PROP_TCP to $algo", e) }
                .isSuccess
        if (ok) {
            EnginePrefs(context).tcpCongestion = algo
            Log.i(TAG, "TCP congestion control set to $algo")
        }
        return ok
    }

    /** Re-applies the user's saved TCP congestion control choice on boot. */
    fun restore(prefs: EnginePrefs) {
        if (DeviceConfig.isFeatureDisabled(FeatureName.TCP)) return
        val saved = prefs.tcpCongestion ?: return
        val avail = available()
        if (avail.isNotEmpty() && saved !in avail) return
        if (current() == saved) return
        runCatching { SystemProperties.set(PROP_TCP, saved) }
            .onSuccess { Log.i(TAG, "Restored TCP congestion control: $saved") }
            .onFailure { e -> Log.w(TAG, "Cannot restore $PROP_TCP to $saved", e) }
    }

    fun displayName(algo: String): String =
        when (algo) {
            "bbr" -> "BBRv3"
            "cubic" -> "CUBIC"
            "reno" -> "Reno"
            else -> algo
        }

    fun descriptionRes(algo: String): Int? =
        when (algo) {
            "bbr" -> R.string.info_bbr
            "cubic" -> R.string.info_cubic
            "reno" -> R.string.info_reno
            else -> null
        }
}
