package com.livesetlists.nativeapp

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object MarkerTransfer {
    private const val FORMAT = "live-setlists-markers"
    private const val VERSION = 1

    fun export(context: Context, db: LocalDb): String {
        val root = JSONObject().put("format", FORMAT).put("version", VERSION)
        val songs = JSONArray()
        db.songs().forEach { song ->
            val sections = JSONArray()
            db.sections(song.id).forEach { section ->
                sections.put(JSONObject().apply {
                    put("name", section.name)
                    put("start_ms", section.startMs)
                    section.endMs?.let { put("end_ms", it) }
                })
            }
            songs.put(JSONObject().apply {
                put("file_name", File(song.path).name)
                put("title", song.title)
                put("artist", song.artist)
                put("duration_ms", song.durationMs)
                put("bpm", song.bpm)
                put("original_key", song.originalKey)
                put("musical_key", song.musicalKey)
                put("sections", sections)
                val chords = JSONArray()
                db.chords(song.id).forEach { chord ->
                    chords.put(JSONObject().apply {
                        put("note", chord.note)
                        put("note_fmt", chord.noteFmt.ifBlank { chord.note })
                        put("start", chord.startSeconds)
                        put("end", chord.endSeconds)
                        chord.tempo?.let { put("tempo", it) }
                    })
                }
                put("chords", chords)
            })
        }
        root.put("songs", songs)
        return root.toString(2)
    }

    fun import(context: Context, db: LocalDb, json: String): Int {
        val root = JSONObject(json)
        require(root.optString("format") == FORMAT) { "Arquivo de marcadores incompatível." }
        require(root.optInt("version") == VERSION) { "Versão de marcadores não suportada." }
        val localSongs = db.songs()
        var imported = 0
        val songs = root.optJSONArray("songs") ?: JSONArray()
        for (index in 0 until songs.length()) {
            val data = songs.getJSONObject(index)
            val fileName = data.optString("file_name")
            val title = data.optString("title")
            val song = localSongs.firstOrNull {
                File(it.path).name.equals(fileName, true) ||
                    it.title.equals(title, true)
            } ?: continue
            db.updateImportedMetadata(
                song.id,
                title.ifBlank { song.title },
                data.optString("artist", song.artist),
                data.optInt("bpm", song.bpm).coerceAtLeast(1),
                data.optString("original_key", song.originalKey),
                data.optString("musical_key", song.musicalKey)
            )
            val sections = mutableListOf<Section>()
            val sectionArray = data.optJSONArray("sections") ?: JSONArray()
            for (sectionIndex in 0 until sectionArray.length()) {
                val section = sectionArray.getJSONObject(sectionIndex)
                sections += Section(
                    0,
                    song.id,
                    section.optString("name", "Seção"),
                    section.optLong("start_ms", 0).coerceAtLeast(0),
                    if (section.has("end_ms") && !section.isNull("end_ms")) section.optLong("end_ms") else null
                )
            }
            db.replaceSections(song.id, sections, markLocal = true)
            val chords = mutableListOf<Chord>()
            val chordArray = data.optJSONArray("chords") ?: JSONArray()
            for (chordIndex in 0 until chordArray.length()) {
                val chord = chordArray.getJSONObject(chordIndex)
                val note = chord.optString("note").ifBlank { chord.optString("note_fmt") }
                val noteFmt = chord.optString("note_fmt").ifBlank { note }
                chords += Chord(
                    note = note,
                    startSeconds = chord.optDouble("start", chord.optDouble("start_seconds")),
                    endSeconds = chord.optDouble("end", chord.optDouble("end_seconds")),
                    noteFmt = noteFmt,
                    tempo = if (chord.has("tempo") && !chord.isNull("tempo")) chord.optInt("tempo") else null
                )
            }
            db.replaceChords(song.id, chords, markLocal = true)
            imported++
        }
        return imported
    }
}
