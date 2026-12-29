package com.livesetlists.nativeapp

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
    val metadataModified: Boolean = false,
    val sectionsModified: Boolean = false,
    val chordsModified: Boolean = false,
    val loopPath: String = "",
    val loopVolume: Int = 80
) {
    val hasLocalEdits: Boolean
        get() = metadataModified || sectionsModified || chordsModified
}

data class Section(val id: Long, val songId: Long, val name: String, val startMs: Long, val endMs: Long?)
data class Chord(
    val note: String,
    val startSeconds: Double,
    val endSeconds: Double,
    val noteFmt: String = note,
    val tempo: Int? = null
)
data class Setlist(val id: Long, val name: String, val notes: String, val syncId: String = "")
data class SearchItem(
    val id: String,
    val title: String,
    val channel: String,
    val duration: Int?,
    val thumbnail: String?
)
