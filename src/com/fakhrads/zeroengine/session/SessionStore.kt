/*
 * SPDX-FileCopyrightText: 2026 Fakhri Adi Saputra
 * SPDX-License-Identifier: Apache-2.0
 */

package com.fakhrads.zeroengine.session

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Session history: one row per game session, one row per sampled second.
 *
 * Plain SQLite on purpose. Room would drag a compiler and a Kotlin dependency into a platform app
 * for three queries.
 */
class SessionStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, NAME, null, VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE sessions(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                package TEXT NOT NULL,
                started_at INTEGER NOT NULL,
                ended_at INTEGER NOT NULL,
                seconds INTEGER NOT NULL,
                avg_fps REAL NOT NULL,
                min_fps REAL NOT NULL,
                low5_fps REAL NOT NULL,
                low1_fps REAL NOT NULL,
                drops INTEGER NOT NULL,
                throttles INTEGER NOT NULL,
                max_cpu_temp REAL,
                max_board_temp REAL,
                drain_per_hour REAL,
                max_skin_temp REAL,
                profile TEXT
            )
            """
                .trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE samples(
                session_id INTEGER NOT NULL,
                at INTEGER NOT NULL,
                fps REAL NOT NULL,
                cpu_load REAL,
                gpu_load REAL,
                cpu_mhz INTEGER,
                gpu_mhz INTEGER,
                cpu_temp REAL,
                board_temp REAL,
                battery INTEGER
            )
            """
                .trimIndent()
        )
        db.execSQL("CREATE INDEX samples_session ON samples(session_id, at)")
        db.execSQL("CREATE INDEX sessions_package ON sessions(package, started_at)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Version 2 only adds two nullable columns, so the history of version 1 stays
        if (oldVersion == 1) {
            db.execSQL("ALTER TABLE sessions ADD COLUMN max_skin_temp REAL")
            db.execSQL("ALTER TABLE sessions ADD COLUMN profile TEXT")
        }
        // Version 2 kept a sensor inside of the phone as the temperature of its back
        if (oldVersion in 1..2 && newVersion == 3) {
            db.execSQL("UPDATE sessions SET max_skin_temp = NULL")
            return
        }
        db.execSQL("DROP TABLE IF EXISTS samples")
        db.execSQL("DROP TABLE IF EXISTS sessions")
        onCreate(db)
    }

    fun insertSession(pkg: String, startedAt: Long): Long =
        writableDatabase.insert(
            "sessions",
            null,
            ContentValues().apply {
                put("package", pkg)
                put("started_at", startedAt)
                put("ended_at", startedAt)
                put("seconds", 0)
                put("avg_fps", 0f)
                put("min_fps", 0f)
                put("low5_fps", 0f)
                put("low1_fps", 0f)
                put("drops", 0)
                put("throttles", 0)
            },
        )

    fun finishSession(
        id: Long,
        endedAt: Long,
        seconds: Int,
        average: Float,
        minimum: Float,
        low5: Float,
        low1: Float,
        drops: Int,
        throttles: Int,
        maxCpuTemp: Float?,
        maxBoardTemp: Float?,
        drainPerHour: Float?,
        maxSkinTemp: Float?,
        profile: String?,
    ) {
        writableDatabase.update(
            "sessions",
            ContentValues().apply {
                put("ended_at", endedAt)
                put("seconds", seconds)
                put("avg_fps", average)
                put("min_fps", minimum)
                put("low5_fps", low5)
                put("low1_fps", low1)
                put("drops", drops)
                put("throttles", throttles)
                maxCpuTemp?.let { put("max_cpu_temp", it) }
                maxBoardTemp?.let { put("max_board_temp", it) }
                drainPerHour?.let { put("drain_per_hour", it) }
                maxSkinTemp?.let { put("max_skin_temp", it) }
                profile?.let { put("profile", it) }
            },
            "id = ?",
            arrayOf(id.toString()),
        )
    }

    fun insertSample(
        sessionId: Long,
        at: Long,
        fps: Float,
        cpuLoad: Float?,
        gpuLoad: Float?,
        cpuMhz: Int?,
        gpuMhz: Long?,
        cpuTemp: Float?,
        boardTemp: Float?,
        battery: Int,
    ) {
        writableDatabase.insert(
            "samples",
            null,
            ContentValues().apply {
                put("session_id", sessionId)
                put("at", at)
                put("fps", fps)
                cpuLoad?.let { put("cpu_load", it) }
                gpuLoad?.let { put("gpu_load", it) }
                cpuMhz?.let { put("cpu_mhz", it) }
                gpuMhz?.let { put("gpu_mhz", it) }
                cpuTemp?.let { put("cpu_temp", it) }
                boardTemp?.let { put("board_temp", it) }
                put("battery", battery)
            },
        )
    }

    data class Summary(
        val id: Long,
        val packageName: String,
        val startedAt: Long,
        val seconds: Int,
        val average: Float,
        val minimum: Float,
        val low5: Float,
        val low1: Float,
        val drops: Int,
        val throttles: Int,
        val maxCpuTemp: Float?,
        val maxBoardTemp: Float?,
        val drainPerHour: Float?,
        /** The hottest the back of the phone got, from the skin sensor; null on sessions before it was kept. */
        val maxSkinTemp: Float? = null,
        /** The game profile it ran on, a [com.fakhrads.zeroengine.games.Profile] name. */
        val profile: String? = null,
    )

    fun recent(limit: Int, pkg: String? = null): List<Summary> {
        val (selection, args) =
            if (pkg == null) null to null else "package = ?" to arrayOf(pkg)
        val rows = mutableListOf<Summary>()
        readableDatabase
            .query(
                "sessions",
                null,
                selection,
                args,
                null,
                null,
                "started_at DESC",
                limit.toString(),
            )
            .use { cursor ->
                while (cursor.moveToNext()) {
                    rows.add(
                        Summary(
                            id = cursor.getLong(cursor.getColumnIndexOrThrow("id")),
                            packageName = cursor.getString(cursor.getColumnIndexOrThrow("package")),
                            startedAt = cursor.getLong(cursor.getColumnIndexOrThrow("started_at")),
                            seconds = cursor.getInt(cursor.getColumnIndexOrThrow("seconds")),
                            average = cursor.getFloat(cursor.getColumnIndexOrThrow("avg_fps")),
                            minimum = cursor.getFloat(cursor.getColumnIndexOrThrow("min_fps")),
                            low5 = cursor.getFloat(cursor.getColumnIndexOrThrow("low5_fps")),
                            low1 = cursor.getFloat(cursor.getColumnIndexOrThrow("low1_fps")),
                            drops = cursor.getInt(cursor.getColumnIndexOrThrow("drops")),
                            throttles = cursor.getInt(cursor.getColumnIndexOrThrow("throttles")),
                            maxCpuTemp =
                                if (cursor.isNull(cursor.getColumnIndexOrThrow("max_cpu_temp"))) null
                                else cursor.getFloat(cursor.getColumnIndexOrThrow("max_cpu_temp")),
                            maxBoardTemp =
                                if (cursor.isNull(cursor.getColumnIndexOrThrow("max_board_temp"))) null
                                else cursor.getFloat(cursor.getColumnIndexOrThrow("max_board_temp")),
                            drainPerHour =
                                if (cursor.isNull(cursor.getColumnIndexOrThrow("drain_per_hour"))) null
                                else cursor.getFloat(cursor.getColumnIndexOrThrow("drain_per_hour")),
                            maxSkinTemp =
                                if (cursor.isNull(cursor.getColumnIndexOrThrow("max_skin_temp"))) null
                                else cursor.getFloat(cursor.getColumnIndexOrThrow("max_skin_temp")),
                            profile =
                                cursor.getString(cursor.getColumnIndexOrThrow("profile")),
                        )
                    )
                }
            }
        return rows
    }

    /** The frame rate of one session, oldest first, for the graph. */
    fun curve(sessionId: Long): FloatArray {
        val values = mutableListOf<Float>()
        readableDatabase
            .query(
                "samples",
                arrayOf("fps"),
                "session_id = ?",
                arrayOf(sessionId.toString()),
                null,
                null,
                "at ASC",
            )
            .use { cursor ->
                while (cursor.moveToNext()) values.add(cursor.getFloat(0))
            }
        return values.toFloatArray()
    }

    private companion object {
        const val NAME = "sessions.db"
        const val VERSION = 3
    }
}
