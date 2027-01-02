/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.capture

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Publishes finished screen recordings and replay clips to the shared Movies/ZeroEngine collection
 * so Gallery and file managers see them right away, matching the toast shown to the user.
 */
internal object CaptureMedia {

    private const val TAG = "ZeroEngineCapture"
    private const val SUBDIR = "ZeroEngine"

    fun publishToMovies(context: Context, source: File, prefix: String): String? {
        if (!source.exists() || source.length() <= 0L) return null
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val name = "$prefix-$stamp.mp4"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/$SUBDIR")
            put(MediaStore.Video.Media.DATE_TAKEN, System.currentTimeMillis())
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = runCatching {
            val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            resolver.insert(collection, values)
        }.onFailure {
            Log.w(TAG, "Cannot insert $name into MediaStore", it)
        }.getOrNull() ?: return source.absolutePath

        val copied = runCatching {
            resolver.openOutputStream(uri)?.use { out ->
                source.inputStream().use { input -> input.copyTo(out) }
            } ?: error("Null output stream for $uri")
            val ready = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            resolver.update(uri, ready, null, null)
            true
        }.onFailure {
            Log.w(TAG, "Cannot copy $name into MediaStore", it)
            runCatching { resolver.delete(uri, null, null) }
        }.getOrDefault(false)

        if (copied) {
            source.delete()
            return uri.toString()
        }
        return source.absolutePath
    }
}
