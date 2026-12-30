package com.livesetlists.nativeapp

import android.content.Context
import java.io.File

/** Áudios de palco: os sincronizados do desktop têm prioridade sobre os do APK. */
class StageFiles(private val context: Context) {
    val root: File = File(context.getExternalFilesDir(null), "stage")

    fun click(): File? = synced(root, "click")
        ?: bundled("Click Tracks/New Click -  Cowbell-quarter.wav")

    fun pad(layer: String, name: String): File? = synced(File(root, "pads"), "${layer}_$name")
        ?: bundled(
            when (layer) {
                MixerState.SHIMMER -> "sounds/shimmer_pads/shimmer_$name.mp3"
                MixerState.GUITAR -> "sounds/guitar_pads/guitar_$name.mp3"
                else -> "sounds/pads_cont/$name.m4a"
            }
        )

    fun loop(song: Song): File? {
        if (song.loopPath.isBlank()) return null
        return synced(File(root, "loops"), safeName(song.syncId)) ?: bundled(song.loopPath)
    }

    private fun synced(folder: File, base: String): File? = folder.listFiles()
        ?.firstOrNull { it.isFile && it.nameWithoutExtension == base && it.extension != "part" }

    private fun bundled(asset: String): File? {
        val target = File(context.cacheDir, asset.replace('/', '_'))
        if (target.isFile && target.length() > 0) return target
        return runCatching {
            context.assets.open(asset).use { input -> target.outputStream().use { input.copyTo(it) } }
            target
        }.getOrElse {
            target.delete()
            null
        }
    }

    companion object {
        fun safeName(value: String) = value.replace(Regex("[^A-Za-z0-9._-]"), "_")

        private val padNames = listOf("c", "csus", "d", "dsus", "e", "f", "fsus", "g", "gsus", "a", "asus", "b")
        private val aliases = mapOf("Db" to "C#", "D#" to "Eb", "Gb" to "F#", "G#" to "Ab", "A#" to "Bb")
        private val keys = listOf("C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B")

        /** Tônica do tom ("F#m" -> "F#"); vazio vira C. */
        fun rootKey(raw: String): String {
            val match = Regex("^\\s*([A-Ga-g])([#b♯♭]?)").find(raw) ?: return "C"
            val accidental = match.groupValues[2].replace("♯", "#").replace("♭", "b")
            val root = match.groupValues[1].uppercase() + accidental
            val canonical = aliases[root] ?: root
            return if (canonical in keys) canonical else "C"
        }

        fun padName(key: String): String = padNames[keys.indexOf(rootKey(key))]
    }
}
