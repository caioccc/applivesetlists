package com.livesetlists.nativeapp

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Espelho local do que o desktop sincronizou. */
class LocalDb(context: Context) : SQLiteOpenHelper(context, "live-setlists.sqlite3", null, 6) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE songs (id INTEGER PRIMARY KEY AUTOINCREMENT, file_path TEXT UNIQUE NOT NULL, title TEXT NOT NULL, artist TEXT DEFAULT '', duration_ms INTEGER DEFAULT 0, bpm INTEGER DEFAULT 120, original_key TEXT DEFAULT '', musical_key TEXT DEFAULT '', stage_notes TEXT DEFAULT '', sync_id TEXT DEFAULT '', loop_path TEXT DEFAULT '', loop_volume INTEGER DEFAULT 80, thumbnail_path TEXT DEFAULT '')")
        db.execSQL("CREATE TABLE sections (id INTEGER PRIMARY KEY AUTOINCREMENT, song_id INTEGER NOT NULL, name TEXT NOT NULL, start_ms INTEGER NOT NULL, end_ms INTEGER)")
        db.execSQL("CREATE TABLE chords (id INTEGER PRIMARY KEY AUTOINCREMENT, song_id INTEGER NOT NULL, note TEXT NOT NULL, start_seconds REAL NOT NULL, end_seconds REAL NOT NULL, note_fmt TEXT DEFAULT '', tempo INTEGER)")
        db.execSQL("CREATE TABLE setlists (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT UNIQUE NOT NULL, notes TEXT DEFAULT '', sync_id TEXT DEFAULT '')")
        db.execSQL("CREATE TABLE setlist_songs (setlist_id INTEGER NOT NULL, song_id INTEGER NOT NULL, position INTEGER NOT NULL, PRIMARY KEY(setlist_id, song_id))")
        createSyncIndexes(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        fun add(table: String, column: String) {
            runCatching { db.execSQL("ALTER TABLE $table ADD COLUMN $column") }
        }
        if (oldVersion < 2) add("songs", "stage_notes TEXT DEFAULT ''")
        if (oldVersion < 3) {
            add("songs", "sync_id TEXT DEFAULT ''")
            add("chords", "note_fmt TEXT DEFAULT ''")
            add("chords", "tempo INTEGER")
            add("setlists", "sync_id TEXT DEFAULT ''")
            createSyncIndexes(db)
        }
        if (oldVersion < 5) {
            add("songs", "loop_path TEXT DEFAULT ''")
            add("songs", "loop_volume INTEGER DEFAULT 80")
        }
        if (oldVersion < 6) add("songs", "thumbnail_path TEXT DEFAULT ''")
    }

    private fun createSyncIndexes(db: SQLiteDatabase) {
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_songs_sync_id ON songs(sync_id) WHERE sync_id <> ''")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_setlists_sync_id ON setlists(sync_id) WHERE sync_id <> ''")
    }

    private fun <T> query(sql: String, vararg args: Any, map: (Cursor) -> T): List<T> =
        readableDatabase.rawQuery(sql, args.map { it.toString() }.toTypedArray()).use { cursor ->
            buildList { while (cursor.moveToNext()) add(map(cursor)) }
        }

    private fun songFrom(c: Cursor): Song {
        fun text(name: String) = c.getString(c.getColumnIndexOrThrow(name)) ?: ""
        fun number(name: String) = c.getLong(c.getColumnIndexOrThrow(name))
        return Song(
            id = number("id"),
            title = text("title"),
            artist = text("artist"),
            path = text("file_path"),
            durationMs = number("duration_ms"),
            bpm = number("bpm").toInt(),
            originalKey = text("original_key"),
            musicalKey = text("musical_key"),
            stageNotes = text("stage_notes"),
            syncId = text("sync_id"),
            loopPath = text("loop_path"),
            loopVolume = number("loop_volume").toInt(),
            thumbnailPath = text("thumbnail_path")
        )
    }

    fun songs(): List<Song> = query("SELECT * FROM songs") { songFrom(it) }

    fun song(id: Long): Song? = query("SELECT * FROM songs WHERE id=?", id) { songFrom(it) }.firstOrNull()

    fun upsertSyncedSong(song: Song, preferredId: Long?): Long {
        val id = preferredId
            ?: query("SELECT id FROM songs WHERE sync_id=? OR file_path=?", song.syncId, song.path) { it.getLong(0) }
                .firstOrNull()
        val values = arrayOf<Any>(
            song.path, song.title, song.artist, song.durationMs, song.bpm, song.originalKey,
            song.musicalKey, song.stageNotes, song.syncId, song.loopPath, song.loopVolume, song.thumbnailPath
        )
        val columns = "file_path,title,artist,duration_ms,bpm,original_key,musical_key,stage_notes,sync_id,loop_path,loop_volume,thumbnail_path"
        if (id == null) {
            writableDatabase.execSQL("INSERT INTO songs($columns) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)", values)
            return query("SELECT id FROM songs WHERE sync_id=?", song.syncId) { it.getLong(0) }.first()
        }
        val assignments = columns.split(",").joinToString(",") { "$it=?" }
        writableDatabase.execSQL("UPDATE songs SET $assignments WHERE id=?", arrayOf(*values, id))
        return id
    }

    fun updateSongDuration(id: Long, durationMs: Long) {
        if (durationMs > 0L) {
            writableDatabase.execSQL("UPDATE songs SET duration_ms=? WHERE id=?", arrayOf<Any>(durationMs, id))
        }
    }

    fun sections(songId: Long): List<Section> =
        query("SELECT name,start_ms,end_ms FROM sections WHERE song_id=? ORDER BY start_ms", songId) {
            Section(it.getString(0), it.getLong(1), if (it.isNull(2)) null else it.getLong(2))
        }

    fun replaceSections(songId: Long, sections: List<Section>) {
        writableDatabase.delete("sections", "song_id=?", arrayOf(songId.toString()))
        sections.forEach {
            writableDatabase.execSQL(
                "INSERT INTO sections(song_id,name,start_ms,end_ms) VALUES(?,?,?,?)",
                arrayOf<Any?>(songId, it.name, it.startMs, it.endMs)
            )
        }
    }

    /** As cifras ficam guardadas mesmo sem serem exibidas no player. */
    fun replaceChords(songId: Long, chords: List<Chord>) {
        writableDatabase.delete("chords", "song_id=?", arrayOf(songId.toString()))
        chords.forEach {
            writableDatabase.execSQL(
                "INSERT INTO chords(song_id,note,start_seconds,end_seconds,note_fmt,tempo) VALUES(?,?,?,?,?,?)",
                arrayOf<Any?>(songId, it.note, it.startSeconds, it.endSeconds, it.noteFmt, it.tempo)
            )
        }
    }

    private fun setlistFrom(c: Cursor) = Setlist(c.getLong(0), c.getString(1), c.getString(2) ?: "", c.getString(3) ?: "")

    /** Somente as setlists vindas do desktop. */
    fun setlists(): List<Setlist> =
        query("SELECT id,name,notes,sync_id FROM setlists WHERE sync_id <> '' ORDER BY name COLLATE NOCASE") { setlistFrom(it) }

    fun upsertSyncedSetlist(syncId: String, name: String, notes: String): Long {
        val id = query("SELECT id FROM setlists WHERE sync_id=?", syncId) { it.getLong(0) }.firstOrNull()
            ?: query("SELECT id FROM setlists WHERE name=?", name) { it.getLong(0) }.firstOrNull()
        if (id == null) {
            writableDatabase.execSQL("INSERT INTO setlists(name,notes,sync_id) VALUES(?,?,?)", arrayOf<Any>(name, notes, syncId))
            return query("SELECT id FROM setlists WHERE sync_id=?", syncId) { it.getLong(0) }.first()
        }
        writableDatabase.execSQL("UPDATE setlists SET name=?,notes=?,sync_id=? WHERE id=?", arrayOf<Any>(name, notes, syncId, id))
        return id
    }

    fun replaceSetlistItems(setlistId: Long, songIds: List<Long>) {
        writableDatabase.beginTransaction()
        try {
            writableDatabase.delete("setlist_songs", "setlist_id=?", arrayOf(setlistId.toString()))
            songIds.forEachIndexed { index, songId ->
                writableDatabase.execSQL(
                    "INSERT OR IGNORE INTO setlist_songs(setlist_id,song_id,position) VALUES(?,?,?)",
                    arrayOf<Any>(setlistId, songId, index)
                )
            }
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
    }

    fun removeSyncedSetlistsNotIn(syncIds: Set<String>) {
        setlists().filter { it.syncId !in syncIds }.forEach {
            writableDatabase.delete("setlist_songs", "setlist_id=?", arrayOf(it.id.toString()))
            writableDatabase.delete("setlists", "id=?", arrayOf(it.id.toString()))
        }
    }

    /** Remove músicas que saíram da sincronização e devolve os arquivos a apagar. */
    fun removeSyncedSongsNotIn(syncIds: Set<String>): List<Song> {
        val removed = songs().filter { it.syncId.isNotBlank() && it.syncId !in syncIds }
        removed.forEach { song ->
            val id = arrayOf(song.id.toString())
            listOf("sections", "chords", "setlist_songs").forEach { writableDatabase.delete(it, "song_id=?", id) }
            writableDatabase.delete("songs", "id=?", id)
        }
        return removed
    }

    fun setlistSongs(setlistId: Long): List<Song> = query(
        "SELECT s.* FROM setlist_songs ss JOIN songs s ON s.id=ss.song_id WHERE ss.setlist_id=? ORDER BY ss.position",
        setlistId
    ) { songFrom(it) }
}
