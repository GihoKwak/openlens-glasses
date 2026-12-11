package io.hyeok.openlens.android.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class TimelineEntry(
    val id: Long = 0L,
    val sessionId: String = "",
    val timestampMs: Long,
    val mode: String, // "live" | "translate" | "snapshot" | "note"
    val userText: String,
    val assistantText: String,
    val snapshotPath: String? = null,
    val toolBadges: List<String> = emptyList(),
)

data class TimelineSessionSummary(
    val sessionId: String,
    val title: String,
    val lastPreview: String,
    val mode: String,
    val startedMs: Long,
    val updatedMs: Long,
    val turnCount: Int,
    val lastSnapshotPath: String?,
)

/**
 * Local-only SQLite store for voice transcriptions, captured snapshot thumbnails,
 * and saved AI notes, grouped by session ID so each conversation behaves like a chat room.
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
                tool_badges TEXT NOT NULL DEFAULT '',
                session_id TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_timeline_ts ON timeline(timestamp_ms DESC)")
        db.execSQL("CREATE INDEX idx_timeline_session ON timeline(session_id, timestamp_ms ASC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE timeline ADD COLUMN session_id TEXT NOT NULL DEFAULT ''")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_timeline_session ON timeline(session_id, timestamp_ms ASC)")
        }
    }

    fun insert(entry: TimelineEntry): Long {
        val cv = ContentValues().apply {
            put("timestamp_ms", entry.timestampMs)
            put("mode", entry.mode)
            put("user_text", entry.userText)
            put("assistant_text", entry.assistantText)
            put("snapshot_path", entry.snapshotPath)
            put("tool_badges", entry.toolBadges.joinToString("|"))
            put("session_id", entry.sessionId)
        }
        return writableDatabase.insert("timeline", null, cv)
    }

    fun listRecent(query: String = "", limit: Int = 200): List<TimelineEntry> {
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
        return readEntries(cursor)
    }

    /** Returns all turns belonging to [sessionId] in chronological order (oldest → newest). */
    fun listBySession(sessionId: String): List<TimelineEntry> {
        if (sessionId.startsWith("legacy_")) {
            val id = sessionId.removePrefix("legacy_").toLongOrNull() ?: return emptyList()
            val c = readableDatabase.query(
                "timeline", null, "id = ?", arrayOf(id.toString()), null, null, "timestamp_ms ASC"
            )
            return readEntries(c)
        }
        val c = readableDatabase.query(
            "timeline",
            null,
            "session_id = ?",
            arrayOf(sessionId),
            null,
            null,
            "timestamp_ms ASC"
        )
        return readEntries(c)
    }

    /** Groups entries into conversation rooms ordered by most recently active room first. */
    fun listSessions(query: String = "", limit: Int = 100): List<TimelineSessionSummary> {
        val all = listRecent(query, limit = 400)
        val grouped = LinkedHashMap<String, MutableList<TimelineEntry>>()
        for (e in all) {
            val sid = e.sessionId.ifBlank { "legacy_${e.id}" }
            grouped.getOrPut(sid) { mutableListOf() }.add(e)
        }
        return grouped.entries.take(limit).map { (sid, descList) ->
            val chrono = descList.sortedBy { it.timestampMs }
            val first = chrono.first()
            val last = chrono.last()
            val title = chrono.firstNotNullOfOrNull { it.userText.trim().takeIf(String::isNotBlank) }
                ?: chrono.firstNotNullOfOrNull { it.assistantText.trim().takeIf(String::isNotBlank) }
                ?: "새 대화"
            val preview = last.assistantText.trim().ifBlank { last.userText.trim() }
            val lastSnap = chrono.lastOrNull { !it.snapshotPath.isNullOrBlank() }?.snapshotPath
            TimelineSessionSummary(
                sessionId = sid,
                title = title.take(60),
                lastPreview = preview.take(100),
                mode = last.mode,
                startedMs = first.timestampMs,
                updatedMs = last.timestampMs,
                turnCount = chrono.size,
                lastSnapshotPath = lastSnap,
            )
        }
    }

    private fun readEntries(cursor: android.database.Cursor): List<TimelineEntry> {
        val out = mutableListOf<TimelineEntry>()
        cursor.use { c ->
            val sidIdx = c.getColumnIndex("session_id")
            while (c.moveToNext()) {
                val badgesRaw = c.getString(6) ?: ""
                val sid = if (sidIdx >= 0) c.getString(sidIdx).orEmpty() else ""
                out.add(
                    TimelineEntry(
                        id = c.getLong(0),
                        sessionId = sid,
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

    /** Snapshot files the user deliberately saved as a note; the retention sweep never deletes these. */
    fun noteSnapshotPaths(): Set<String> {
        val out = HashSet<String>()
        readableDatabase.rawQuery(
            "SELECT snapshot_path FROM timeline WHERE mode = 'note' AND snapshot_path IS NOT NULL",
            null
        ).use { c ->
            while (c.moveToNext()) c.getString(0)?.let(out::add)
        }
        return out
    }

    fun deleteById(id: Long) {
        writableDatabase.delete("timeline", "id = ?", arrayOf(id.toString()))
    }

    fun deleteSession(sessionId: String) {
        if (sessionId.startsWith("legacy_")) {
            sessionId.removePrefix("legacy_").toLongOrNull()?.let(::deleteById)
        } else {
            writableDatabase.delete("timeline", "session_id = ?", arrayOf(sessionId))
        }
    }

    fun clearAll() {
        writableDatabase.delete("timeline", null, null)
    }

    companion object {
        private const val DB_NAME = "openlens_timeline.db"
        private const val DB_VERSION = 2
    }
}
