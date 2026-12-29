package com.livesetlists.nativeapp

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class LocalDb(context: Context) : SQLiteOpenHelper(context, "live-setlists.sqlite3", null, 5) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE songs (id INTEGER PRIMARY KEY AUTOINCREMENT, file_path TEXT UNIQUE NOT NULL, title TEXT NOT NULL, artist TEXT DEFAULT '', duration_ms INTEGER DEFAULT 0, bpm INTEGER DEFAULT 120, original_key TEXT DEFAULT '', musical_key TEXT DEFAULT '', stage_notes TEXT DEFAULT '', sync_id TEXT DEFAULT '', local_metadata_modified INTEGER DEFAULT 0, local_sections_modified INTEGER DEFAULT 0, local_chords_modified INTEGER DEFAULT 0, loop_path TEXT DEFAULT '', loop_volume INTEGER DEFAULT 80)")
        db.execSQL("CREATE TABLE sections (id INTEGER PRIMARY KEY AUTOINCREMENT, song_id INTEGER NOT NULL, name TEXT NOT NULL, start_ms INTEGER NOT NULL, end_ms INTEGER)")
        db.execSQL("CREATE TABLE chords (id INTEGER PRIMARY KEY AUTOINCREMENT, song_id INTEGER NOT NULL, note TEXT NOT NULL, start_seconds REAL NOT NULL, end_seconds REAL NOT NULL, note_fmt TEXT DEFAULT '', tempo INTEGER)")
        db.execSQL("CREATE TABLE setlists (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT UNIQUE NOT NULL, notes TEXT DEFAULT '', sync_id TEXT DEFAULT '')")
        db.execSQL("CREATE TABLE setlist_songs (setlist_id INTEGER NOT NULL, song_id INTEGER NOT NULL, position INTEGER NOT NULL, PRIMARY KEY(setlist_id, song_id))")
        createSyncIndexes(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            runCatching { db.execSQL("ALTER TABLE songs ADD COLUMN stage_notes TEXT DEFAULT ''") }
        }
        if (oldVersion < 3) {
            runCatching { db.execSQL("ALTER TABLE songs ADD COLUMN sync_id TEXT DEFAULT ''") }
            runCatching { db.execSQL("ALTER TABLE chords ADD COLUMN note_fmt TEXT DEFAULT ''") }
            runCatching { db.execSQL("ALTER TABLE chords ADD COLUMN tempo INTEGER") }
            runCatching { db.execSQL("ALTER TABLE setlists ADD COLUMN sync_id TEXT DEFAULT ''") }
            createSyncIndexes(db)
        }
        if (oldVersion < 5) {
            runCatching { db.execSQL("ALTER TABLE songs ADD COLUMN loop_path TEXT DEFAULT ''") }
            runCatching { db.execSQL("ALTER TABLE songs ADD COLUMN loop_volume INTEGER DEFAULT 80") }
        }
        if (oldVersion < 4) {
            runCatching { db.execSQL("ALTER TABLE songs ADD COLUMN local_metadata_modified INTEGER DEFAULT 0") }
            runCatching { db.execSQL("ALTER TABLE songs ADD COLUMN local_sections_modified INTEGER DEFAULT 0") }
            runCatching { db.execSQL("ALTER TABLE songs ADD COLUMN local_chords_modified INTEGER DEFAULT 0") }
        }
    }

    private fun createSyncIndexes(db: SQLiteDatabase) {
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_songs_sync_id ON songs(sync_id) WHERE sync_id <> ''")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_setlists_sync_id ON setlists(sync_id) WHERE sync_id <> ''")
    }

    fun songs(): List<Song> = readableDatabase.rawQuery("SELECT * FROM songs ORDER BY title COLLATE NOCASE", null).use { c ->
        buildList {
            while (c.moveToNext()) add(songFrom(c))
        }
    }

    fun song(id: Long): Song? = readableDatabase.rawQuery("SELECT * FROM songs WHERE id=?", arrayOf(id.toString())).use { c ->
        if (c.moveToFirst()) songFrom(c) else null
    }

    private fun songFrom(c: android.database.Cursor) = Song(
        id = c.getLong(c.getColumnIndexOrThrow("id")),
        title = c.getString(c.getColumnIndexOrThrow("title")),
        artist = c.getString(c.getColumnIndexOrThrow("artist")),
        path = c.getString(c.getColumnIndexOrThrow("file_path")),
        durationMs = c.getLong(c.getColumnIndexOrThrow("duration_ms")),
        bpm = c.getInt(c.getColumnIndexOrThrow("bpm")),
        originalKey = c.getString(c.getColumnIndexOrThrow("original_key")) ?: "",
        musicalKey = c.getString(c.getColumnIndexOrThrow("musical_key")) ?: "",
        stageNotes = c.getString(c.getColumnIndexOrThrow("stage_notes")) ?: "",
        syncId = c.getString(c.getColumnIndexOrThrow("sync_id")) ?: "",
        metadataModified = c.getInt(c.getColumnIndexOrThrow("local_metadata_modified")) != 0,
        sectionsModified = c.getInt(c.getColumnIndexOrThrow("local_sections_modified")) != 0,
        chordsModified = c.getInt(c.getColumnIndexOrThrow("local_chords_modified")) != 0,
        loopPath = c.getString(c.getColumnIndexOrThrow("loop_path")) ?: "",
        loopVolume = c.getInt(c.getColumnIndexOrThrow("loop_volume"))
    )

    fun importSong(path: String, title: String = java.io.File(path).nameWithoutExtension, durationMs: Long = 0L): Long {
        writableDatabase.execSQL(
            "INSERT OR IGNORE INTO songs(file_path,title,duration_ms) VALUES(?,?,?)",
            arrayOf(path, title, durationMs)
        )
        if (durationMs > 0L) {
            writableDatabase.execSQL(
                "UPDATE songs SET duration_ms=? WHERE file_path=? AND (duration_ms IS NULL OR duration_ms=0)",
                arrayOf(durationMs, path)
            )
        }
        return writableDatabase.rawQuery("SELECT id FROM songs WHERE file_path=?", arrayOf(path)).use { c ->
            c.moveToFirst()
            c.getLong(0)
        }
    }

    fun updateSong(id: Long, title: String, artist: String, bpm: Int, key: String, stageNotes: String = "") {
        writableDatabase.execSQL(
            "UPDATE songs SET title=?,artist=?,bpm=?,musical_key=?,stage_notes=?,local_metadata_modified=1 WHERE id=?",
            arrayOf(title, artist, bpm, key, stageNotes, id)
        )
    }

    fun updateImportedMetadata(id: Long, title: String, artist: String, bpm: Int, originalKey: String, musicalKey: String) {
        writableDatabase.execSQL(
            "UPDATE songs SET title=?,artist=?,bpm=?,original_key=?,musical_key=?,local_metadata_modified=1 WHERE id=?",
            arrayOf(title, artist, bpm, originalKey, musicalKey, id)
        )
    }

    fun setSongLoop(id: Long, path: String, volume: Int) {
        writableDatabase.execSQL("UPDATE songs SET loop_path=?,loop_volume=? WHERE id=?", arrayOf(path, volume, id))
    }

    fun updateSongDuration(id: Long, durationMs: Long) {
        if (durationMs <= 0L) return
        writableDatabase.execSQL(
            "UPDATE songs SET duration_ms=? WHERE id=?",
            arrayOf(durationMs, id)
        )
    }

    fun clearLocalModifications(id: Long) {
        writableDatabase.execSQL(
            "UPDATE songs SET local_metadata_modified=0, local_sections_modified=0, local_chords_modified=0 WHERE id=?",
            arrayOf(id)
        )
    }

    private fun markLocalFlags(
        songId: Long,
        metadata: Boolean = false,
        sections: Boolean = false,
        chords: Boolean = false
    ) {
        val updates = buildList {
            if (metadata) add("local_metadata_modified=1")
            if (sections) add("local_sections_modified=1")
            if (chords) add("local_chords_modified=1")
        }
        if (updates.isEmpty()) return
        writableDatabase.execSQL(
            "UPDATE songs SET ${updates.joinToString()} WHERE id=?",
            arrayOf(songId)
        )
    }

    fun songBySyncId(syncId: String): Song? = readableDatabase.rawQuery(
        "SELECT * FROM songs WHERE sync_id=?",
        arrayOf(syncId)
    ).use { c -> if (c.moveToFirst()) songFrom(c) else null }

    fun upsertSyncedSong(
        syncId: String,
        path: String,
        title: String,
        artist: String,
        durationMs: Long,
        bpm: Int,
        originalKey: String,
        musicalKey: String,
        stageNotes: String,
        preferredId: Long? = null,
        preserveMetadata: Boolean = false
    ): Long {
        val id = preferredId
            ?: songBySyncId(syncId)?.id
            ?: readableDatabase.rawQuery("SELECT id FROM songs WHERE file_path=?", arrayOf(path)).use {
                if (it.moveToFirst()) it.getLong(0) else null
            }
        if (id == null) {
            writableDatabase.execSQL(
                "INSERT INTO songs(file_path,title,artist,duration_ms,bpm,original_key,musical_key,stage_notes,sync_id) VALUES(?,?,?,?,?,?,?,?,?)",
                arrayOf(path, title, artist, durationMs, bpm, originalKey, musicalKey, stageNotes, syncId)
            )
            return readableDatabase.rawQuery("SELECT id FROM songs WHERE sync_id=?", arrayOf(syncId)).use {
                it.moveToFirst()
                it.getLong(0)
            }
        }
        if (preserveMetadata) {
            writableDatabase.execSQL(
                "UPDATE songs SET file_path=?,duration_ms=?,sync_id=? WHERE id=?",
                arrayOf(path, durationMs, syncId, id)
            )
        } else {
            writableDatabase.execSQL(
                "UPDATE songs SET file_path=?,title=?,artist=?,duration_ms=?,bpm=?,original_key=?,musical_key=?,stage_notes=?,sync_id=? WHERE id=?",
                arrayOf(path, title, artist, durationMs, bpm, originalKey, musicalKey, stageNotes, syncId, id)
            )
        }
        return id
    }

    fun sections(songId: Long): List<Section> = readableDatabase.rawQuery("SELECT id,song_id,name,start_ms,end_ms FROM sections WHERE song_id=? ORDER BY start_ms", arrayOf(songId.toString())).use { c ->
        buildList { while (c.moveToNext()) add(Section(c.getLong(0), c.getLong(1), c.getString(2), c.getLong(3), if (c.isNull(4)) null else c.getLong(4))) }
    }

    fun addSection(songId: Long, name: String, startMs: Long, endMs: Long?, markLocal: Boolean = true) {
        writableDatabase.execSQL("INSERT INTO sections(song_id,name,start_ms,end_ms) VALUES(?,?,?,?)", arrayOf(songId, name, startMs, endMs))
        if (markLocal) markLocalFlags(songId, sections = true)
    }

    fun updateSection(id: Long, name: String, startMs: Long, endMs: Long?, markLocal: Boolean = true) {
        writableDatabase.execSQL("UPDATE sections SET name=?,start_ms=?,end_ms=? WHERE id=?", arrayOf(name, startMs, endMs, id))
        if (markLocal) sectionSongId(id)?.let { markLocalFlags(it, sections = true) }
    }

    fun deleteSection(id: Long, markLocal: Boolean = true) {
        val songId = sectionSongId(id)
        writableDatabase.delete("sections", "id=?", arrayOf(id.toString()))
        if (markLocal && songId != null) markLocalFlags(songId, sections = true)
    }

    private fun sectionSongId(id: Long): Long? = readableDatabase.rawQuery(
        "SELECT song_id FROM sections WHERE id=?",
        arrayOf(id.toString())
    ).use { c -> if (c.moveToFirst()) c.getLong(0) else null }

    fun replaceSections(songId: Long, sections: List<Section>, markLocal: Boolean = false) {
        writableDatabase.delete("sections", "song_id=?", arrayOf(songId.toString()))
        sections.forEach { section ->
            addSection(songId, section.name, section.startMs, section.endMs, markLocal = false)
        }
        if (markLocal) markLocalFlags(songId, sections = true)
    }

    fun chords(songId: Long): List<Chord> = readableDatabase.rawQuery(
        "SELECT note,start_seconds,end_seconds,note_fmt,tempo FROM chords WHERE song_id=? ORDER BY start_seconds",
        arrayOf(songId.toString())
    ).use { c ->
        buildList {
            while (c.moveToNext()) {
                val note = c.getString(0)
                add(
                    Chord(
                        note = note,
                        startSeconds = c.getDouble(1),
                        endSeconds = c.getDouble(2),
                        noteFmt = c.getString(3)?.ifBlank { note } ?: note,
                        tempo = if (c.isNull(4)) null else c.getInt(4)
                    )
                )
            }
        }
    }

    fun replaceChords(songId: Long, chords: List<Chord>, markLocal: Boolean = false) {
        writableDatabase.delete("chords", "song_id=?", arrayOf(songId.toString()))
        chords.forEach { chord ->
            writableDatabase.execSQL(
                "INSERT INTO chords(song_id,note,start_seconds,end_seconds,note_fmt,tempo) VALUES(?,?,?,?,?,?)",
                arrayOf(songId, chord.note, chord.startSeconds, chord.endSeconds, chord.noteFmt, chord.tempo)
            )
        }
        if (markLocal) markLocalFlags(songId, chords = true)
    }

    fun setlists(): List<Setlist> = readableDatabase.rawQuery("SELECT id,name,notes,sync_id FROM setlists ORDER BY name", null).use { c ->
        buildList {
            while (c.moveToNext()) {
                add(Setlist(c.getLong(0), c.getString(1), c.getString(2) ?: "", c.getString(3) ?: ""))
            }
        }
    }

    fun createSetlist(name: String): Long {
        writableDatabase.execSQL("INSERT OR IGNORE INTO setlists(name) VALUES(?)", arrayOf(name))
        return writableDatabase.rawQuery("SELECT id FROM setlists WHERE name=?", arrayOf(name)).use { c -> c.moveToFirst(); c.getLong(0) }
    }

    fun updateSetlistNotes(id: Long, notes: String) {
        writableDatabase.execSQL("UPDATE setlists SET notes=? WHERE id=?", arrayOf(notes, id))
    }

    fun setlistBySyncId(syncId: String): Setlist? = readableDatabase.rawQuery(
        "SELECT id,name,notes,sync_id FROM setlists WHERE sync_id=?",
        arrayOf(syncId)
    ).use { c ->
        if (c.moveToFirst()) Setlist(c.getLong(0), c.getString(1), c.getString(2) ?: "", c.getString(3) ?: "") else null
    }

    fun upsertSyncedSetlist(
        syncId: String,
        name: String,
        notes: String,
        preferredId: Long? = null
    ): Long {
        val id = preferredId
            ?: setlistBySyncId(syncId)?.id
            ?: readableDatabase.rawQuery("SELECT id FROM setlists WHERE name=?", arrayOf(name)).use {
                if (it.moveToFirst()) it.getLong(0) else null
            }
        if (id == null) {
            writableDatabase.execSQL(
                "INSERT INTO setlists(name,notes,sync_id) VALUES(?,?,?)",
                arrayOf(name, notes, syncId)
            )
            return readableDatabase.rawQuery("SELECT id FROM setlists WHERE sync_id=?", arrayOf(syncId)).use {
                it.moveToFirst()
                it.getLong(0)
            }
        }
        writableDatabase.execSQL(
            "UPDATE setlists SET name=?,notes=?,sync_id=? WHERE id=?",
            arrayOf(name, notes, syncId, id)
        )
        return id
    }

    fun replaceSetlistItems(setlistId: Long, songIds: List<Long>) {
        writableDatabase.beginTransaction()
        try {
            writableDatabase.delete("setlist_songs", "setlist_id=?", arrayOf(setlistId.toString()))
            songIds.forEachIndexed { index, songId ->
                writableDatabase.execSQL(
                    "INSERT OR IGNORE INTO setlist_songs(setlist_id,song_id,position) VALUES(?,?,?)",
                    arrayOf(setlistId, songId, index)
                )
            }
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
    }

    fun removeSyncedSetlistsNotIn(syncIds: Set<String>) {
        val db = writableDatabase
        val where = if (syncIds.isEmpty()) "sync_id <> ''" else {
            "sync_id <> '' AND sync_id NOT IN (${syncIds.joinToString(",") { "?" }})"
        }
        val ids = mutableListOf<String>()
        db.rawQuery("SELECT id FROM setlists WHERE $where", syncIds.takeIf { it.isNotEmpty() }?.toTypedArray()).use { cursor ->
            while (cursor.moveToNext()) ids += cursor.getString(0)
        }
        ids.forEach { id ->
            db.delete("setlist_songs", "setlist_id=?", arrayOf(id))
            db.delete("setlists", "id=?", arrayOf(id))
        }
    }

    fun removeSyncedSongsNotIn(syncIds: Set<String>): List<String> {
        val db = writableDatabase
        val where = if (syncIds.isEmpty()) "sync_id <> ''" else {
            "sync_id <> '' AND sync_id NOT IN (${syncIds.joinToString(",") { "?" }})"
        }
        val paths = mutableListOf<String>()
        db.rawQuery(
            "SELECT file_path FROM songs WHERE $where",
            syncIds.takeIf { it.isNotEmpty() }?.toTypedArray()
        ).use { cursor ->
            while (cursor.moveToNext()) paths += cursor.getString(0)
        }
        db.rawQuery("SELECT id FROM songs WHERE $where", syncIds.takeIf { it.isNotEmpty() }?.toTypedArray()).use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)
                db.delete("sections", "song_id=?", arrayOf(id))
                db.delete("chords", "song_id=?", arrayOf(id))
                db.delete("setlist_songs", "song_id=?", arrayOf(id))
            }
        }
        db.delete("songs", where, syncIds.takeIf { it.isNotEmpty() }?.toTypedArray())
        return paths
    }

    fun deleteSetlist(id: Long) {
        writableDatabase.delete("setlist_songs", "setlist_id=?", arrayOf(id.toString()))
        writableDatabase.delete("setlists", "id=?", arrayOf(id.toString()))
    }

    fun addToSetlist(setlistId: Long, songId: Long) {
        val position = readableDatabase.rawQuery("SELECT COALESCE(MAX(position),-1)+1 FROM setlist_songs WHERE setlist_id=?", arrayOf(setlistId.toString())).use { c -> c.moveToFirst(); c.getInt(0) }
        writableDatabase.execSQL("INSERT OR IGNORE INTO setlist_songs(setlist_id,song_id,position) VALUES(?,?,?)", arrayOf(setlistId, songId, position))
    }

    fun removeFromSetlist(setlistId: Long, songId: Long) {
        writableDatabase.delete("setlist_songs", "setlist_id=? AND song_id=?", arrayOf(setlistId.toString(), songId.toString()))
    }

    fun setlistSongs(setlistId: Long): List<Song> = readableDatabase.rawQuery("SELECT s.* FROM setlist_songs ss JOIN songs s ON s.id=ss.song_id WHERE ss.setlist_id=? ORDER BY ss.position", arrayOf(setlistId.toString())).use { c ->
        buildList { while (c.moveToNext()) add(songFrom(c)) }
    }

    fun setlistDurationMs(setlistId: Long): Long = readableDatabase.rawQuery(
        "SELECT COALESCE(SUM(s.duration_ms),0) FROM setlist_songs ss JOIN songs s ON s.id=ss.song_id WHERE ss.setlist_id=?",
        arrayOf(setlistId.toString())
    ).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }

    fun totalDuration(songs: List<Song>): Long = songs.sumOf { it.durationMs }
}
