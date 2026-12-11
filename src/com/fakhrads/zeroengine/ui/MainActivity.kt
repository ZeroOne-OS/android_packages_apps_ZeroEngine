/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.ui

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.fakhrads.zeroengine.R
import com.fakhrads.zeroengine.engine.EngineService
import com.fakhrads.zeroengine.touch.Backend
import com.fakhrads.zeroengine.touch.Touch
import com.fakhrads.zeroengine.ui.theme.ZeroTheme

class MainActivity : ComponentActivity() {

    private class TouchError(val backend: Backend, val alternative: Backend?)

    private var touchError by mutableStateOf<TouchError?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Touch.attach(this)
        EngineService.start(this)
        setContent {
            ZeroTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    ZeroNavHost(
                        onTouchTest = { startActivity(Intent(this, TouchTestActivity::class.java)) },
                        initialRoute = intent?.getStringExtra(EXTRA_ROUTE),
                    )
                    touchError?.let { TouchErrorDialog(it) }
                }
            }
        }
        checkTouch()
    }

    private fun checkTouch() {
        Thread {
                // A phone without any touch backend has no touch error to show
                if (!Touch.deviceSupported()) return@Thread
                val backend = Touch.backend
                val available = Touch.isAvailable()
                val alternative =
                    if (available) null
                    else Touch.alternativesTo(backend).firstOrNull { Touch.isAvailable(it) }
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        touchError = if (available) null else TouchError(backend, alternative)
                    }
                }
            }
            .start()
    }

    @androidx.compose.runtime.Composable
    private fun TouchErrorDialog(error: TouchError) {
        AlertDialog(
            onDismissRequest = { touchError = null },
            icon = { Icon(Icons.Default.TouchApp, contentDescription = null) },
            title = {
                Text(
                    stringResource(
                        when (error.backend) {
                            Backend.HAL -> R.string.touch_hal_error_title
                            Backend.SYSFS -> R.string.touch_sysfs_error_title
                        }
                    )
                )
            },
            text = {
                Text(
                    stringResource(
                        when (error.backend) {
                            Backend.HAL -> R.string.touch_hal_error_message
                            Backend.SYSFS -> R.string.touch_sysfs_error_message
                        }
                    )
                )
            },
            confirmButton = {
                Button(onClick = {
                    touchError = null
                    checkTouch()
                }) { Text(stringResource(R.string.retry)) }
            },
            dismissButton = {
                val alternative = error.alternative
                if (alternative != null) {
                    TextButton(onClick = {
                        touchError = null
                        Touch.backend = alternative
                        Toast.makeText(this, R.string.touch_backend_switched, Toast.LENGTH_SHORT).show()
                        checkTouch()
                    }) {
                        Text(
                            stringResource(
                                when (alternative) {
                                    Backend.HAL -> R.string.touch_use_hal
                                    Backend.SYSFS -> R.string.touch_use_sysfs
                                }
                            )
                        )
                    }
                } else {
                    TextButton(onClick = { touchError = null }) {
                        Text(stringResource(android.R.string.cancel))
                    }
                }
            },
            shape = MaterialTheme.shapes.extraLarge
        )
    }

    companion object {
        /** A route of [Routes] to open over Home, for ways in from outside the app. */
        const val EXTRA_ROUTE = "com.fakhrads.zeroengine.extra.ROUTE"
    }
}
