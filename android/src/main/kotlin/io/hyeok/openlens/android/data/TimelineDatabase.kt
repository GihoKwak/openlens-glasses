package io.hyeok.openlens.android.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class TimelineEntry(
    val id: Long = 0L,
    val timestampMs: Long,
    val mode: String, // "live" | "translate" | "snapshot" | "note"
    val userText: String,
    val assistantText: String,
    val snapshotPath: String? = null,
    val toolBadges: List<String> = emptyList(),
)

/**
 * Local-only SQLite store for voice transcriptions, captured snapshot thumbnails,
 * and saved AI notes. Zero cloud sync.
 */
class TimelineDatabase(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DB_NAME,
    null,
    DB_VERSION
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE timeline (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                timestamp_ms INTEGER NOT NULL,
                mode TEXT NOT NULL,
                user_text TEXT NOT NULL,
                assistant_text TEXT NOT NULL,
                snapshot_path TEXT,
                tool_badges TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_timeline_ts ON timeline(timestamp_ms DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun insert(entry: TimelineEntry): Long {
        val cv = ContentValues().apply {
            put("timestamp_ms", entry.timestampMs)
            put("mode", entry.mode)
            put("user_text", entry.userText)
            put("assistant_text", entry.assistantText)
            put("snapshot_path", entry.snapshotPath)
            put("tool_badges", entry.toolBadges.joinToString("|"))
        }
        return writableDatabase.insert("timeline", null, cv)
    }

    fun listRecent(query: String = "", limit: Int = 100): List<TimelineEntry> {
        val trimmed = query.trim()
        val cursor = if (trimmed.isEmpty()) {
            readableDatabase.query(
                "timeline",
                null,
                null,
                null,
                null,
                null,
                "timestamp_ms DESC",
                limit.toString()
            )
        } else {
            val like = "%$trimmed%"
            readableDatabase.query(
                "timeline",
                null,
                "user_text LIKE ? OR assistant_text LIKE ? OR tool_badges LIKE ?",
                arrayOf(like, like, like),
                null,
                null,
                "timestamp_ms DESC",
                limit.toString()
            )
        }
        val out = mutableListOf<TimelineEntry>()
        cursor.use { c ->
            while (c.moveToNext()) {
                val badgesRaw = c.getString(6) ?: ""
                out.add(
                    TimelineEntry(
                        id = c.getLong(0),
                        timestampMs = c.getLong(1),
                        mode = c.getString(2),
                        userText = c.getString(3),
                        assistantText = c.getString(4),
                        snapshotPath = c.getString(5),
                        toolBadges = if (badgesRaw.isEmpty()) emptyList() else badgesRaw.split("|")
                    )
                )
            }
        }
        return out
    }

    fun deleteById(id: Long) {
        writableDatabase.delete("timeline", "id = ?", arrayOf(id.toString()))
    }

    fun clearAll() {
        writableDatabase.delete("timeline", null, null)
    }

    companion object {
        private const val DB_NAME = "openlens_timeline.db"
        private const val DB_VERSION = 1
    }
}
