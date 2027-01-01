package com.livesetlists.nativeapp

import java.io.File

data class Song(
    val id: Long,
    val title: String,
    val artist: String,
    val path: String,
    val durationMs: Long,
    val bpm: Int,
    val originalKey: String,
    val musicalKey: String,
    val stageNotes: String = "",
    val syncId: String = "",
    val loopPath: String = "",
    val loopVolume: Int = 80,
    val thumbnailPath: String = ""
) {
    val hasAudio: Boolean get() = File(path).isFile
    val key: String get() = musicalKey.ifBlank { originalKey }

    /** Somente o tom que vai tocar. */
    val keyLabel: String get() = "Tom: ${key.ifBlank { "—" }}"
}

data class Section(val name: String, val startMs: Long, val endMs: Long? = null)
data class Chord(val note: String, val startSeconds: Double, val endSeconds: Double, val noteFmt: String, val tempo: Int?)
data class Setlist(val id: Long, val name: String, val notes: String, val syncId: String = "")
