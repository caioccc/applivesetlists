package com.livesetlists.nativeapp

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val db = LocalDb(applicationContext)
    private var completedBytes = 0L
    private var totalBytes = 0L
    private var lastNotificationAt = 0L

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val pairing = SyncPrefs.load(applicationContext)
            ?: return@withContext Result.failure(workDataOf(KEY_ERROR to "Configure o pareamento com o desktop primeiro."))
        try {
            setForeground(foregroundInfo("Preparando sincronização…", 0, 0))
            val payload = SyncClient(pairing.url, pairing.token).fetchLibrary()
            SyncPrefs.save(
                applicationContext,
                pairing.url,
                pairing.token,
                payload.optString("desktop", pairing.desktop),
                payload.optString("desktop_id", pairing.desktopId)
            )
            val result = synchronize(payload, pairing)
            SyncPrefs.markSynced(applicationContext)
            Result.success(result)
        } catch (error: Exception) {
            Log.e(TAG, "Falha na sincronização", error)
            Result.failure(workDataOf(KEY_ERROR to (error.message ?: "Falha inesperada na sincronização.")))
        } finally {
            db.close()
        }
    }

    private suspend fun synchronize(payload: JSONObject, pairing: SyncPrefs.Pairing): androidx.work.Data {
        val client = SyncClient(pairing.url, pairing.token)
        val remotes = parseSongs(payload.optJSONArray("songs") ?: JSONArray())
        val removedPaths = db.removeSyncedSongsNotIn(remotes.map { it.syncId }.toSet())
        removedPaths.forEach { path -> runCatching { File(path).delete() } }
        val localSongs = db.songs()
        val bySync = localSongs.filter { it.syncId.isNotBlank() }.associateBy { it.syncId }.toMutableMap()
        val byFile = localSongs.associateBy { File(it.path).name.lowercase() }.toMutableMap()
        val titleCounts = localSongs.groupingBy { it.title.lowercase() }.eachCount()
        val byTitle = localSongs.filter { titleCounts[it.title.lowercase()] == 1 }
            .associateBy { it.title.lowercase() }
            .toMutableMap()
        val byPath = localSongs.associateBy { File(it.path).absolutePath }.toMutableMap()
        val musicDir = File(applicationContext.getExternalFilesDir(null), "music").apply { mkdirs() }

        val plans = mutableListOf<SongPlan>()
        var skipped = 0
        for (remote in remotes) {
            val fileName = File(remote.fileName).name
            val match = bySync[remote.syncId]
                ?: byFile[fileName.lowercase()]
                ?: byTitle[remote.title.lowercase()]
            val localFile = match?.let { File(it.path) }?.takeIf { it.isFile }
            val localValid = localFile != null && fileMatches(localFile, remote.size, remote.sha256)
            if (!remote.audioAvailable && !localValid) {
                skipped++
                continue
            }
            var target = localFile ?: File(musicDir, safeFileName(fileName, remote.syncId))
            if (localFile == null && target.exists() && byPath.containsKey(target.absolutePath)) {
                target = uniqueTarget(musicDir, safeFileName(fileName, remote.syncId), remote.syncId, byPath)
            }
            plans += SongPlan(
                remote = remote,
                localId = match?.id,
                target = target,
                needDownload = remote.audioAvailable && !localValid,
                preserveMetadata = match?.metadataModified == true,
                preserveSections = match?.sectionsModified == true,
                preserveChords = match?.chordsModified == true
            )
        }

        val resumable = plans.filter { it.needDownload }.sumOf { partLength(it.target) }
        val downloadTotal = plans.filter { it.needDownload }.sumOf { it.remote.size.coerceAtLeast(0L) }
        val remaining = plans.filter { it.needDownload }
            .sumOf { (it.remote.size - partLength(it.target)).coerceAtLeast(0L) }
        if (remaining > 0 && musicDir.usableSpace > 0 && remaining > musicDir.usableSpace - 50L * 1024 * 1024) {
            throw IllegalStateException("Espaço insuficiente no tablet para baixar os áudios.")
        }

        completedBytes = resumable
        totalBytes = downloadTotal
        setForeground(foregroundInfo("Sincronizando biblioteca…", completedBytes, totalBytes))

        var songsUpdated = 0
        var downloads = 0
        var preserved = 0
        val songIdsBySync = mutableMapOf<String, Long>()
        for (plan in plans) {
            if (plan.needDownload) {
                client.downloadAudio(
                    plan.remote.syncId,
                    plan.target,
                    plan.remote.size,
                    plan.remote.sha256
                ) { delta ->
                    completedBytes += delta
                    maybeUpdateNotification()
                }
                downloads++
            }
            val songId = db.upsertSyncedSong(
                syncId = plan.remote.syncId,
                path = plan.target.absolutePath,
                title = plan.remote.title,
                artist = plan.remote.artist,
                durationMs = plan.remote.durationMs,
                bpm = plan.remote.bpm,
                originalKey = plan.remote.originalKey,
                musicalKey = plan.remote.musicalKey,
                stageNotes = plan.remote.stageNotes,
                preferredId = plan.localId,
                preserveMetadata = plan.preserveMetadata
            )
            plan.remote.loopPath?.let { db.setSongLoop(songId, it, plan.remote.loopVolume) }
            if (!plan.preserveSections) {
                db.replaceSections(
                    songId,
                    plan.remote.sections.map { section ->
                        Section(0, songId, section.name, section.startMs, section.endMs)
                    }
                )
            }
            if (!plan.preserveChords) {
                db.replaceChords(
                    songId,
                    plan.remote.chords.map { chord ->
                        Chord(chord.note, chord.start, chord.end, chord.noteFmt, chord.tempo)
                    }
                )
            }
            if (plan.preserveMetadata || plan.preserveSections || plan.preserveChords) preserved++
            songIdsBySync[plan.remote.syncId] = songId
            songsUpdated++
            maybeUpdateNotification()
        }

        val localSetlists = db.setlists()
        val setlistsBySync = localSetlists.filter { it.syncId.isNotBlank() }.associateBy { it.syncId }.toMutableMap()
        val setlistsByName = localSetlists.associateBy { it.name.lowercase() }.toMutableMap()
        var setlistsUpdated = 0
        val setlists = payload.optJSONArray("setlists") ?: JSONArray()
        val remoteSetlists = buildList {
            for (index in 0 until setlists.length()) add(parseSetlist(setlists.getJSONObject(index)))
        }
        db.removeSyncedSetlistsNotIn(remoteSetlists.map { it.syncId }.filter { it.isNotBlank() }.toSet())
        for (remote in remoteSetlists) {
            if (remote.syncId.isBlank()) continue
            val match = setlistsBySync[remote.syncId] ?: setlistsByName[remote.name.lowercase()]
            val setlistId = db.upsertSyncedSetlist(
                syncId = remote.syncId,
                name = remote.name,
                notes = remote.notes,
                preferredId = match?.id
            )
            val songIds = remote.items.mapNotNull { songIdsBySync[it] }
            db.replaceSetlistItems(setlistId, songIds)
            setlistsUpdated++
        }

        setForeground(foregroundInfo("Sincronização concluída", totalBytes, totalBytes))
        return workDataOf(
            KEY_SONGS to songsUpdated,
            KEY_SETLISTS to setlistsUpdated,
            KEY_DOWNLOADS to downloads,
            KEY_SKIPPED to skipped,
            KEY_PRESERVED to preserved
        )
    }

    private fun parseSongs(array: JSONArray): List<RemoteSong> = buildList {
        for (index in 0 until array.length()) {
            val item = array.getJSONObject(index)
            val syncId = item.optString("sync_id").takeIf { it != "null" }.orEmpty()
            if (syncId.isBlank()) continue
            val sections = mutableListOf<RemoteSection>()
            val sectionsJson = item.optJSONArray("sections") ?: JSONArray()
            for (sectionIndex in 0 until sectionsJson.length()) {
                val section = sectionsJson.getJSONObject(sectionIndex)
                sections += RemoteSection(
                    name = section.optString("name", "Seção"),
                    startMs = section.optLong("start_ms", 0L),
                    endMs = if (section.has("end_ms") && !section.isNull("end_ms")) section.optLong("end_ms") else null
                )
            }
            val chords = mutableListOf<RemoteChord>()
            val chordsJson = item.optJSONArray("chords") ?: JSONArray()
            for (chordIndex in 0 until chordsJson.length()) {
                val chord = chordsJson.getJSONObject(chordIndex)
                val note = chord.optString("note", "—")
                chords += RemoteChord(
                    note = note,
                    start = chord.optDouble("start", 0.0),
                    end = chord.optDouble("end", 0.0),
                    noteFmt = chord.optString("note_fmt", note).ifBlank { note },
                    tempo = if (chord.has("tempo") && !chord.isNull("tempo")) chord.optInt("tempo") else null
                )
            }
            val loop = item.optJSONObject("loop")
            add(
                RemoteSong(
                    // null = Desktop antigo (não altera); "" = música sem loop
                    loopPath = if (item.has("loop")) loop?.optString("path", "").orEmpty() else null,
                    loopVolume = loop?.optInt("volume", 80) ?: 80,
                    syncId = syncId,
                    fileName = item.optString("file_name", "$syncId.mp3"),
                    audioAvailable = item.optBoolean("audio_available", false),
                    size = item.optLong("size", 0L),
                    sha256 = item.optString("sha256", "").takeIf { it != "null" }.orEmpty(),
                    title = item.optString("title", "Sem título"),
                    artist = item.optString("artist", ""),
                    durationMs = item.optLong("duration_ms", 0L),
                    bpm = if (item.isNull("bpm")) 120 else item.optInt("bpm", 120),
                    originalKey = item.optString("original_key", ""),
                    musicalKey = item.optString("musical_key", ""),
                    stageNotes = item.optString("stage_notes", ""),
                    sections = sections,
                    chords = chords
                )
            )
        }
    }

    private fun parseSetlist(item: JSONObject): RemoteSetlist {
        val items = mutableListOf<String>()
        val array = item.optJSONArray("items") ?: JSONArray()
        for (index in 0 until array.length()) {
            val songSyncId = array.getJSONObject(index).optString("song_sync_id")
            if (songSyncId.isNotBlank() && songSyncId != "null") items += songSyncId
        }
        return RemoteSetlist(
            syncId = item.optString("sync_id").takeIf { it != "null" }.orEmpty(),
            name = item.optString("name", "Setlist"),
            notes = item.optString("notes", ""),
            items = items
        )
    }

    private fun fileMatches(file: File, expectedSize: Long, expectedSha256: String): Boolean {
        if (!file.isFile) return false
        if (expectedSize > 0 && file.length() != expectedSize) return false
        if (expectedSha256.isBlank()) return true
        return runCatching { SyncClient.sha256(file).equals(expectedSha256, ignoreCase = true) }.getOrDefault(false)
    }

    private fun partLength(target: File): Long = File(target.parentFile, target.name + ".part").takeIf { it.isFile }?.length() ?: 0L

    private fun safeFileName(name: String, syncId: String): String {
        val cleaned = name.replace(Regex("[\\\\/:*?\"<>|\\u0000]"), "_").trim()
        return cleaned.ifBlank { "$syncId.mp3" }
    }

    private fun uniqueTarget(musicDir: File, name: String, syncId: String, owners: Map<String, Song>): File {
        var candidate = File(musicDir, "${syncId.take(8)}-$name")
        var suffix = 2
        while (candidate.exists() && owners.containsKey(candidate.absolutePath)) {
            candidate = File(musicDir, "${syncId.take(8)}-${suffix++}-$name")
        }
        return candidate
    }

    private fun maybeUpdateNotification() {
        val now = System.currentTimeMillis()
        if (now - lastNotificationAt < 1000) return
        lastNotificationAt = now
        setForegroundAsync(foregroundInfo("Sincronizando biblioteca…", completedBytes, totalBytes))
    }

    private fun foregroundInfo(title: String, completed: Long, total: Long): ForegroundInfo {
        createChannel()
        val max = total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val progress = completed.coerceIn(0, total.coerceAtLeast(0)).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(if (total > 0) "${completed * 100 / total}% • ${completed / (1024 * 1024)} de ${total / (1024 * 1024)} MB" else "Preparando arquivos…")
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setProgress(max, progress, total <= 0)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Sincronização", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private data class RemoteSong(
        val syncId: String,
        val fileName: String,
        val audioAvailable: Boolean,
        val size: Long,
        val sha256: String,
        val title: String,
        val artist: String,
        val durationMs: Long,
        val bpm: Int,
        val originalKey: String,
        val musicalKey: String,
        val stageNotes: String,
        val sections: List<RemoteSection>,
        val chords: List<RemoteChord>,
        val loopPath: String?,
        val loopVolume: Int
    )

    private data class RemoteSection(val name: String, val startMs: Long, val endMs: Long?)
    private data class RemoteChord(
        val note: String,
        val start: Double,
        val end: Double,
        val noteFmt: String,
        val tempo: Int?
    )
    private data class RemoteSetlist(val syncId: String, val name: String, val notes: String, val items: List<String>)
    private data class SongPlan(
        val remote: RemoteSong,
        val localId: Long?,
        val target: File,
        val needDownload: Boolean,
        val preserveMetadata: Boolean,
        val preserveSections: Boolean,
        val preserveChords: Boolean
    )

    companion object {
        private const val TAG = "LibrarySync"
        private const val CHANNEL = "library-sync"
        private const val NOTIFICATION_ID = 7301
        const val KEY_ERROR = "error"
        const val KEY_SONGS = "songs"
        const val KEY_SETLISTS = "setlists"
        const val KEY_DOWNLOADS = "downloads"
        const val KEY_SKIPPED = "skipped"
        const val KEY_PRESERVED = "preserved"
    }
}
