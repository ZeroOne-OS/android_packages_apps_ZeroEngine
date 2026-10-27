/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui

import android.content.Context
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.fakhrads.zeroengine.R

/** Holds a [TempGraphView]; [update] redraws it in place, without rebuilding the list. */
class TempGraphPreference(context: Context) : Preference(context) {

    private var series: List<TempGraphView.Series> = emptyList()
    private var capacity = 2

    init {
        layoutResource = R.layout.preference_temp_graph
        isSelectable = false
        isIconSpaceReserved = false
    }

    fun update(series: List<TempGraphView.Series>, capacity: Int) {
        this.series = series
        this.capacity = capacity
        notifyChanged()
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        (holder.findViewById(R.id.temp_graph) as TempGraphView).setSeries(series, capacity)
    }
}
