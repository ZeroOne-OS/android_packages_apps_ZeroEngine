/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.advisor

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import org.json.JSONObject

/**
 * The model files ZeroEngine can download, from a GitHub release of fakhrads/zeroengine-models.
 *
 * Nothing here runs unless the user turns the AI summary on and asks for the download. A file is
 * kept only if its size and SHA-256 match the manifest; a partial download resumes where it stopped.
 */
class ModelStore(private val dir: File, private val manifestUrl: String = MANIFEST_URL) {

    data class Entry(
        val id: String,
        val name: String,
        val size: Long,
        val sha256: String,
        val url: String,
        val minRamMb: Int,
        val isDefault: Boolean,
    )

    sealed interface Outcome {
        data object Done : Outcome

        /** The user stopped it; the partial file stays for the next try. */
        data object Cancelled : Outcome

        data class Failed(val reason: String) : Outcome
    }

    fun file(entry: Entry): File = File(dir, "${entry.id}.litertlm")

    private fun part(entry: Entry): File = File(dir, "${entry.id}.part")

    fun isReady(entry: Entry): Boolean = file(entry).let { it.isFile && it.length() == entry.size }

    /** Bytes of a download that was stopped, 0 if none. */
    fun partialBytes(entry: Entry): Long = part(entry).takeIf { it.isFile }?.length() ?: 0L

    fun delete(entry: Entry) {
        file(entry).delete()
        part(entry).delete()
    }

    /** The manifest of the repository; only entries with a safe id, URL and checksum are kept. */
    @Throws(IOException::class)
    fun fetchManifest(): List<Entry> {
        val conn = open(manifestUrl, 0)
        try {
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode}")
            val text = conn.inputStream.use { it.readNBytes(MAX_MANIFEST_BYTES) }.toString(Charsets.UTF_8)
            val models = JSONObject(text).getJSONArray("models")
            return (0 until models.length()).mapNotNull { parse(models.getJSONObject(it)) }
        } catch (e: org.json.JSONException) {
            throw IOException("bad manifest: ${e.message}")
        } finally {
            conn.disconnect()
        }
    }

    private fun parse(o: JSONObject): Entry? {
        val id = o.optString("id")
        val sha = o.optString("sha256").lowercase()
        val url = o.optString("url")
        val size = o.optLong("size")
        if (o.optString("format") != "litertlm") return null
        if (!ID.matches(id) || !SHA256.matches(sha) || size <= 0 || !url.startsWith(URL_PREFIX)) return null
        return Entry(
            id = id,
            name = o.optString("name", id),
            size = size,
            sha256 = sha,
            url = url,
            minRamMb = o.optInt("min_ram_mb", 0),
            isDefault = o.optBoolean("default", false),
        )
    }

    /**
     * Downloads [entry] into the models directory. Blocking: run it on its own thread.
     * [onProgress] gets the bytes on disk so far; [cancelled] is asked between reads.
     */
    fun download(entry: Entry, cancelled: () -> Boolean, onProgress: (Long) -> Unit): Outcome {
        if (isReady(entry)) return Outcome.Done
        dir.mkdirs()
        val part = part(entry)
        var have = if (part.isFile) part.length() else 0L
        if (have > entry.size) {
            part.delete()
            have = 0L
        }
        if (dir.usableSpace < entry.size - have + SPACE_RESERVE) return Outcome.Failed("not enough space")
        try {
            val conn = open(entry.url, have)
            try {
                val code = conn.responseCode
                if (!hostAllowed(conn.url.host)) return Outcome.Failed("unexpected host ${conn.url.host}")
                when {
                    code == 206 && startOf(conn.getHeaderField("Content-Range")) == have -> Unit
                    code == 200 -> {
                        // The server sent the whole file: start over
                        have = 0L
                        part.delete()
                    }
                    else -> return Outcome.Failed("HTTP $code")
                }
                FileOutputStream(part, have > 0).use { out ->
                    conn.inputStream.use { input ->
                        val buffer = ByteArray(BUFFER)
                        var total = have
                        var lastReport = 0L
                        while (true) {
                            if (cancelled()) return Outcome.Cancelled
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            total += n
                            if (total - lastReport >= REPORT_EVERY) {
                                lastReport = total
                                onProgress(total)
                            }
                        }
                        onProgress(total)
                    }
                }
            } finally {
                conn.disconnect()
            }
            if (part.length() != entry.size) return Outcome.Failed("size ${part.length()} of ${entry.size}")
            if (sha256(part) != entry.sha256) {
                part.delete()
                return Outcome.Failed("checksum does not match")
            }
            if (!part.renameTo(file(entry))) return Outcome.Failed("cannot move the file")
            return Outcome.Done
        } catch (e: IOException) {
            // A dropped connection keeps what arrived; the next try resumes
            return Outcome.Failed(e.message ?: "network error")
        }
    }

    private fun open(url: String, from: Long): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "ZeroEngine")
        if (from > 0) conn.setRequestProperty("Range", "bytes=$from-")
        return conn
    }

    private fun hostAllowed(host: String) =
        host == "github.com" || host.endsWith(".github.com") || host.endsWith(".githubusercontent.com")

    /** The first byte of a "bytes 100-199/200" header, or -1. */
    private fun startOf(contentRange: String?): Long =
        contentRange?.let { Regex("bytes (\\d+)-").find(it)?.groupValues?.get(1)?.toLongOrNull() } ?: -1L

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val MANIFEST_URL =
            "https://raw.githubusercontent.com/fakhrads/zeroengine-models/main/manifest.json"
        private const val URL_PREFIX = "https://github.com/fakhrads/zeroengine-models/releases/download/"
        private const val MAX_MANIFEST_BYTES = 64 * 1024
        private const val BUFFER = 64 * 1024
        private const val REPORT_EVERY = 512 * 1024L
        private const val SPACE_RESERVE = 64L * 1024 * 1024
        private val ID = Regex("[a-z0-9][a-z0-9._-]{0,63}")
        private val SHA256 = Regex("[0-9a-f]{64}")
    }
}
