/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.session

import android.app.Activity
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.advisor.Advisor
import com.fakhrads.zeroengine.advisor.AdvisorWords
import com.fakhrads.zeroengine.advisor.AiSummary
import com.fakhrads.zeroengine.advisor.AppLabel
import com.fakhrads.zeroengine.advisor.Kind
import com.fakhrads.zeroengine.advisor.SessionFacts
import com.fakhrads.zeroengine.advisor.TuneProfile
import com.fakhrads.zeroengine.engine.EnginePrefs
import java.util.Date

/**
 * The session history, newest first, with the frame rate curve of each session.
 *
 * This is the part of the report that only makes sense after the fact: which game fell apart at
 * which minute, and whether heat was the reason.
 */
class SessionReportActivity : Activity() {

    private lateinit var recorder: SessionRecorder
    private lateinit var words: AdvisorWords
    private val main = Handler(Looper.getMainLooper())

    /** The model, when the AI summary is on and downloaded; null means the plain summary only. */
    private var ai: AiSummary.Session? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        recorder = SessionRecorder(this)
        words = AdvisorWords(this)
        ai = AiSummary.open(this, EnginePrefs(this), words)
        render()
    }

    override fun onDestroy() {
        ai?.release()
        recorder.shutdown()
        super.onDestroy()
    }

    private fun render() {
        val column =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(20), dp(18), dp(20))
            }
        column.addView(
            TextView(this).apply {
                text = getString(R.string.overlay_report_title)
                setTextColor(ON_SURFACE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            }
        )

        val sessions = recorder.recent(MAX_SESSIONS)
        if (sessions.isEmpty()) {
            column.addView(
                TextView(this).apply {
                    text = getString(R.string.overlay_report_empty)
                    setTextColor(SECONDARY)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setPadding(0, dp(12), 0, 0)
                }
            )
        }

        sessions.forEachIndexed { index, session -> column.addView(card(session, reword = index < REWORDED)) }

        setContentView(
            ScrollView(this).apply {
                setBackgroundColor(SHEET)
                addView(column)
                // The window reaches below the system bars
                setOnApplyWindowInsetsListener { view, insets ->
                    val bars =
                        insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                    WindowInsets.CONSUMED
                }
            }
        )
    }

    private fun card(session: SessionStore.Summary, reword: Boolean): ViewGroup {
        val body =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(14))
            }

        val when_ = DateFormat.getMediumDateFormat(this).format(Date(session.startedAt))
        val clock = DateFormat.getTimeFormat(this).format(Date(session.startedAt))
        body.addView(
            TextView(this).apply {
                text = "${appLabel(session.packageName)} · $when_ $clock"
                setTextColor(ON_SURFACE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            }
        )

        val lines =
            buildString {
                append(getString(R.string.overlay_report_frames, session.average.toInt(), session.low1.toInt()))
                append('\n')
                append(getString(R.string.overlay_report_drops, session.drops, session.throttles))
                append('\n')
                append(getString(R.string.overlay_report_length, session.seconds / 60))
                session.maxCpuTemp?.let {
                    append('\n')
                    append(getString(R.string.overlay_report_heat, it, session.maxBoardTemp ?: 0f))
                }
                session.drainPerHour?.let {
                    append('\n')
                    append(getString(R.string.overlay_report_drain, it))
                }
            }
        body.addView(
            TextView(this).apply {
                text = lines
                setTextColor(SECONDARY)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setPadding(0, dp(6), 0, 0)
            }
        )

        body.addView(summaryView(session, reword))

        val curve = recorder.curve(session.id)
        if (curve.size > 1) {
            body.addView(
                CurveView(curve),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply {
                    topMargin = dp(10)
                },
            )
        }

        // Share Benchmark Scorecard PNG button
        val shareBtn = TextView(this).apply {
            text = getString(R.string.overlay_report_share_card)
            setTextColor(0xFF0B1016.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(9), dp(14), dp(9))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF5AC8C0.toInt())
                cornerRadius = dp(999).toFloat()
            }
            setOnClickListener {
                shareScorecard(session, curve)
            }
        }
        body.addView(
            shareBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
            },
        )

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background =
                android.graphics.drawable.GradientDrawable().apply {
                    setColor(PLATE)
                    cornerRadius = dp(18).toFloat()
                }
            addView(body)
            layoutParams =
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(10) }
        }
    }

    /**
     * The two sentence summary. The template is shown at once; if the model is on, it may reword
     * the first sentence a few seconds later, and only a sentence that matches the facts is used.
     */
    private fun summaryView(session: SessionStore.Summary, reword: Boolean): TextView {
        val facts = factsOf(session)
        val view =
            TextView(this).apply {
                text = Advisor(words).summarize(facts).text
                setTextColor(ON_SURFACE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, dp(8), 0, 0)
            }
        if (reword) {
            ai?.submit { phraser ->
                val result = Advisor(words, phraser).summarize(facts)
                if (result.reworded) main.post { view.text = result.text }
            }
        }
        return view
    }

    private fun factsOf(session: SessionStore.Summary) =
        SessionFacts(
            kind = Kind.GAME,
            app = AppLabel.clean(appLabel(session.packageName)),
            minutes = (session.seconds / 60).takeIf { it > 0 },
            profile =
                when (session.profile) {
                    null -> null
                    "HEAVY" -> TuneProfile.HEAVY
                    "BALANCED" -> TuneProfile.BALANCED
                    else -> TuneProfile.OTHER
                },
            skinC = session.maxSkinTemp,
            fps = session.average.toInt().takeIf { it > 0 },
        )

    private fun shareScorecard(session: SessionStore.Summary, curve: FloatArray) {
        val label = appLabel(session.packageName)
        val file = ScorecardRenderer.renderToFile(this, label, session, curve)
        if (file == null) {
            Toast.makeText(this, R.string.overlay_report_share_failed, Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val uri = FileProvider.getUriForFile(this, "com.fakhrads.zeroengine.files", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "$label · ZeroEngine Benchmark")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, getString(R.string.overlay_report_share_card)))
        }.onFailure {
            Toast.makeText(this, R.string.overlay_report_share_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun appLabel(pkg: String): String =
        runCatching {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
            }
            .getOrDefault(pkg)

    private inner class CurveView(private val values: FloatArray) : android.view.View(this) {

        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(1.5f)
            color = 0xFF5AC8C0.toInt()
        }
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val count = values.size
            if (count < 2) return
            var high = 1f
            for (value in values) if (value > high) high = value
            path.reset()
            for (index in 0 until count) {
                val x = width * index / (count - 1).toFloat()
                val y = height - height * (values[index] / high).coerceIn(0f, 1f) * 0.92f - dp(1f)
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            canvas.drawPath(path, line)
        }
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun dp(value: Int): Int = dp(value.toFloat()).toInt()

    private companion object {
        const val MAX_SESSIONS = 20

        // The model takes several seconds a sentence on the CPU: only the newest sessions get it
        const val REWORDED = 3
        const val SHEET = 0xFF0B1016.toInt()
        const val PLATE = 0xFF161D24.toInt()
        const val ON_SURFACE = 0xFFF2F5F7.toInt()
        const val SECONDARY = 0x9EF2F5F7.toInt()
    }
}
