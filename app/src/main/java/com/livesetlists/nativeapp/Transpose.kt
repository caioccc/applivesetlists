package com.livesetlists.nativeapp

object Transpose {
    private val notes = listOf("C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B")
    private val flats = mapOf("Db" to "C#", "D#" to "Eb", "G#" to "Ab", "A#" to "Bb")

    fun chord(note: String, semitones: Int): String {
        if (note.isBlank()) return note
        val trimmed = note.trim()
        val root = if (trimmed.length > 1 && trimmed[1] in "#b") trimmed.substring(0, 2) else trimmed.substring(0, 1)
        val suffix = trimmed.removePrefix(root)
        val normalized = flats[root] ?: root
        val index = notes.indexOf(normalized)
        if (index < 0) return note
        val shifted = Math.floorMod(index + semitones, notes.size)
        return notes[shifted] + suffix
    }

    fun keyDelta(original: String, custom: String): Int {
        val from = flats[original] ?: original
        val to = flats[custom] ?: custom
        val fromIndex = notes.indexOf(from)
        val toIndex = notes.indexOf(to)
        if (fromIndex < 0 || toIndex < 0) return 0
        return Math.floorMod(toIndex - fromIndex, notes.size)
    }

    fun shiftKey(key: String, semitones: Int): String = chord(key, semitones)
}
