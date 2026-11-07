/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.danmaku

import android.app.Activity
import android.app.RemoteInput
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.fakhrads.zeroengine.R

/**
 * Answering a message without leaving the game.
 *
 * The reply travels through the RemoteInput of the notification's own action, so the chat app is the
 * one sending it: ZeroEngine only fills in the text. No notification content is read beyond what is
 * already shown in the danmaku.
 */
class QuickReplyActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val targets = ReplyStore.all()
        if (targets.isEmpty()) {
            Toast.makeText(this, getString(R.string.overlay_reply_empty), Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val column =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(16), dp(16), dp(16))
            }
        column.addView(
            TextView(this).apply {
                text = getString(R.string.overlay_reply_title)
                setTextColor(ON_SURFACE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        targets.take(MAX_ROWS).forEach { target -> column.addView(buildRow(target)) }

        setContentView(
            ScrollView(this).apply {
                setBackgroundColor(SHEET)
                addView(
                    column,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }
        )
    }

    private fun buildRow(target: ReplyStore.Target): ViewGroup {
        val card =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background =
                    GradientDrawable().apply {
                        setColor(PLATE)
                        cornerRadius = dp(20).toFloat()
                    }
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }

        card.addView(
            TextView(this).apply {
                text = context.getString(R.string.overlay_reply_from, target.appLabel, target.title)
                setTextColor(ON_SURFACE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
        )
        card.addView(
            TextView(this).apply {
                text = target.text
                setTextColor(SECONDARY)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                maxLines = 3
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(3), 0, dp(8))
            }
        )

        val input =
            EditText(this).apply {
                hint = getString(R.string.overlay_reply_hint)
                setTextColor(ON_SURFACE)
                setHintTextColor(SECONDARY)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                maxLines = 3
                setBackgroundColor(0x00000000)
            }
        val send =
            Button(this).apply {
                text = getString(R.string.overlay_reply_send)
                setOnClickListener {
                    val message = input.text?.toString()?.trim().orEmpty()
                    if (message.isEmpty()) return@setOnClickListener
                    if (reply(target, message)) {
                        ReplyStore.remove(target.key)
                        Toast.makeText(
                                this@QuickReplyActivity,
                                getString(R.string.overlay_reply_sent),
                                Toast.LENGTH_SHORT,
                            )
                            .show()
                        finish()
                    } else {
                        Toast.makeText(
                                this@QuickReplyActivity,
                                getString(R.string.overlay_reply_failed),
                                Toast.LENGTH_SHORT,
                            )
                            .show()
                    }
                }
            }

        val line =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
        line.addView(
            input,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        line.addView(send)
        card.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val params =
            LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
                .apply { topMargin = dp(10) }
        card.layoutParams = params
        return card
    }

    /** Hands the text to the chat app through the action it published, nothing is sent by us. */
    private fun reply(target: ReplyStore.Target, message: String): Boolean {
        val posted =
            DanmakuListenerService.notifications().firstOrNull { it.key == target.key } ?: return false
        val action =
            posted.notification
                ?.actions
                ?.firstOrNull { action -> action.remoteInputs?.any { it.allowFreeFormInput } == true }
                ?: return false
        val input = action.remoteInputs?.firstOrNull { it.allowFreeFormInput } ?: return false
        val intent =
            Intent().apply {
                val results = Bundle().apply { putCharSequence(input.resultKey, message) }
                RemoteInput.addResultsToIntent(arrayOf(input), this, results)
            }
        return runCatching {
                action.actionIntent.send(this, 0, intent)
                true
            }
            .getOrDefault(false)
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics)
            .toInt()

    private companion object {
        const val MAX_ROWS = 4
        const val SHEET = 0xF20B1016.toInt()
        const val PLATE = 0xFF202B33.toInt()
        const val ON_SURFACE = 0xFFF2F5F7.toInt()
        const val SECONDARY = 0x9EF2F5F7.toInt()
    }
}
