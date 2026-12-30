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
import java.net.URL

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
        val stage = StageFiles(applicationContext)
        db.removeSyncedSongsNotIn(remotes.map { it.syncId }.toSet()).forEach { song ->
            runCatching { File(song.path).delete() }
            runCatching { song.thumbnailPath.takeIf { it.isNotBlank() }?.let { File(it).delete() } }
            removeFiles(File(stage.root, "loops"), StageFiles.safeName(song.syncId))
        }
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
        val claimed = mutableSetOf<Long>()
        var withoutAudio = 0
        for (remote in remotes) {
            val fileName = File(remote.fileName).name
            val match = (bySync[remote.syncId]
                ?: byFile[fileName.lowercase()]
                ?: byTitle[remote.title.lowercase()])?.takeIf { claimed.add(it.id) }
            val localFile = match?.let { File(it.path) }?.takeIf { it.isFile }
            val localValid = localFile != null && fileMatches(localFile, remote.size, remote.sha256)
            var target = localFile ?: File(musicDir, safeFileName(fileName, remote.syncId))
            if (!remote.audioAvailable && !localValid) {
                // Sem MP3 a música ainda toca click, pads e loop; o caminho fica reservado.
                target = File(musicDir, StageFiles.safeName(remote.syncId) + ".sem-audio")
                withoutAudio++
            } else if (localFile == null && target.exists() && byPath.containsKey(target.absolutePath)) {
                target = uniqueTarget(musicDir, safeFileName(fileName, remote.syncId), remote.syncId, byPath)
            }
            plans += SongPlan(remote, match?.id, target, needDownload = remote.audioAvailable && !localValid)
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

        syncStageAssets(client, stage, payload.optJSONObject("assets"))

        var songsUpdated = 0
        var downloads = 0
        val songIdsBySync = mutableMapOf<String, Long>()
        for (plan in plans) {
            val remote = plan.remote
            if (plan.needDownload) {
                client.download(
                    "/api/sync/audio/${SyncClient.encode(remote.syncId)}",
                    plan.target, remote.size, remote.sha256
                ) { delta ->
                    completedBytes += delta
                    maybeUpdateNotification()
                }
                downloads++
            }
            syncLoop(client, stage, remote)
            val previousThumbnail = localSongs.firstOrNull { it.id == plan.localId }?.thumbnailPath.orEmpty()
            val songId = db.upsertSyncedSong(
                Song(
                    id = 0,
                    title = remote.title,
                    artist = remote.artist,
                    path = plan.target.absolutePath,
                    durationMs = remote.durationMs,
                    bpm = remote.bpm,
                    originalKey = remote.originalKey,
                    musicalKey = remote.musicalKey,
                    stageNotes = remote.stageNotes,
                    syncId = remote.syncId,
                    loopPath = remote.loopPath,
                    loopVolume = remote.loopVolume,
                    thumbnailPath = syncThumbnail(client, stage, remote, previousThumbnail)
                ),
                plan.localId
            )
            db.replaceSections(songId, remote.sections)
            db.replaceChords(songId, remote.chords)
            songIdsBySync[remote.syncId] = songId
            songsUpdated++
            maybeUpdateNotification()
        }

        var setlistsUpdated = 0
        val setlists = payload.optJSONArray("setlists") ?: JSONArray()
        val remoteSetlists = buildList {
            for (index in 0 until setlists.length()) add(parseSetlist(setlists.getJSONObject(index)))
        }.filter { it.syncId.isNotBlank() }
        db.removeSyncedSetlistsNotIn(remoteSetlists.map { it.syncId }.toSet())
        for (remote in remoteSetlists) {
            val setlistId = db.upsertSyncedSetlist(remote.syncId, remote.name, remote.notes)
            db.replaceSetlistItems(setlistId, remote.items.mapNotNull { songIdsBySync[it] })
            setlistsUpdated++
        }

        setForeground(foregroundInfo("Sincronização concluída", totalBytes, totalBytes))
        return workDataOf(
            KEY_SONGS to songsUpdated,
            KEY_SETLISTS to setlistsUpdated,
            KEY_DOWNLOADS to downloads,
            KEY_WITHOUT_AUDIO to withoutAudio
        )
    }

    private fun syncStageAssets(client: SyncClient, stage: StageFiles, assets: JSONObject?) {
        if (assets == null) return  // desktop antigo: usa os áudios do próprio APK
        assets.optJSONObject("click")?.let { fetch(client, "/api/sync/click", stage.root, "click", parseFile(it)) }
        val pads = assets.optJSONArray("pads") ?: return
        for (index in 0 until pads.length()) {
            val pad = pads.getJSONObject(index)
            val layer = pad.optString("layer")
            val name = pad.optString("name")
            if (layer !in MixerState.PADS || !name.matches(Regex("[a-g](sus)?"))) continue
            fetch(client, "/api/sync/pad/$layer/$name", File(stage.root, "pads"), "${layer}_$name", parseFile(pad))
        }
    }

    private fun syncLoop(client: SyncClient, stage: StageFiles, remote: RemoteSong) {
        val folder = File(stage.root, "loops")
        val base = StageFiles.safeName(remote.syncId)
        val file = remote.loopFile
        if (file == null) {
            removeFiles(folder, base)
        } else {
            fetch(client, "/api/sync/loop/${SyncClient.encode(remote.syncId)}", folder, base, file)
        }
    }

    /** Baixa só quando o conteúdo mudou. */
    private fun fetch(client: SyncClient, path: String, folder: File, base: String, file: RemoteFile) {
        val target = File(folder, base + file.ext)
        if (fileMatches(target, file.size, file.sha256)) return
        removeFiles(folder, base)
        client.download(path, target, file.size, file.sha256) {}
    }

    private fun removeFiles(folder: File, base: String) {
        folder.listFiles()?.filter { it.nameWithoutExtension == base }?.forEach { it.delete() }
    }

    /** Uma falha na imagem não interrompe o sync: o app mostra o nome da música. */
    private fun syncThumbnail(
        client: SyncClient, stage: StageFiles, remote: RemoteSong, previous: String
    ): String {
        val folder = File(stage.root, "thumbs").apply { mkdirs() }
        val file = remote.thumbnailFile
        val url = remote.thumbnailUrl
        if (file == null && !url.startsWith("http")) return ""
        val version = file?.sha256?.take(12) ?: Integer.toHexString(url.hashCode())
        val target = File(folder, "${StageFiles.safeName(remote.syncId)}-$version${file?.ext ?: ".jpg"}")
        if (!target.isFile) {
            val downloaded = runCatching {
                if (file != null) {
                    client.download(
                        "/api/sync/thumbnail/${SyncClient.encode(remote.syncId)}", target, file.size, file.sha256
                    ) {}
                } else {
                    val part = File(folder, target.name + ".part")
                    val connection = URL(url).openConnection().apply {
                        connectTimeout = 8_000
                        readTimeout = 15_000
                    }
                    connection.getInputStream().use { input -> part.outputStream().use { input.copyTo(it) } }
                    check(part.renameTo(target))
                }
            }.isSuccess
            if (!downloaded) return previous.takeIf { File(it).isFile }.orEmpty()
        }
        if (previous.isNotBlank() && previous != target.absolutePath) File(previous).delete()
        return target.absolutePath
    }

    private fun parseFile(item: JSONObject): RemoteFile {
        val ext = item.optString("ext").lowercase()
        return RemoteFile(
            size = item.optLong("size", 0L),
            sha256 = item.optString("sha256"),
            ext = if (ext.matches(Regex("\\.[a-z0-9]{1,5}"))) ext else ".bin"
        )
    }

    private fun parseSongs(array: JSONArray): List<RemoteSong> = buildList {
        for (index in 0 until array.length()) {
            val item = array.getJSONObject(index)
            val syncId = item.optString("sync_id").takeIf { it != "null" }.orEmpty()
            if (syncId.isBlank()) continue
            val sections = mutableListOf<Section>()
            val sectionsJson = item.optJSONArray("sections") ?: JSONArray()
            for (sectionIndex in 0 until sectionsJson.length()) {
                val section = sectionsJson.getJSONObject(sectionIndex)
                sections += Section(
                    name = section.optString("name", "Seção"),
                    startMs = section.optLong("start_ms", 0L),
                    endMs = if (section.has("end_ms") && !section.isNull("end_ms")) section.optLong("end_ms") else null
                )
            }
            val chords = mutableListOf<Chord>()
            val chordsJson = item.optJSONArray("chords") ?: JSONArray()
            for (chordIndex in 0 until chordsJson.length()) {
                val chord = chordsJson.getJSONObject(chordIndex)
                val note = chord.optString("note", "—")
                chords += Chord(
                    note = note,
                    startSeconds = chord.optDouble("start", 0.0),
                    endSeconds = chord.optDouble("end", 0.0),
                    noteFmt = chord.optString("note_fmt", note).ifBlank { note },
                    tempo = if (chord.has("tempo") && !chord.isNull("tempo")) chord.optInt("tempo") else null
                )
            }
            val loop = item.optJSONObject("loop")
            add(
                RemoteSong(
                    loopPath = loop?.optString("path", "").orEmpty(),
                    loopFile = loop?.optJSONObject("file")?.let { parseFile(it) },
                    thumbnailUrl = item.optString("thumbnail", ""),
                    thumbnailFile = item.optJSONObject("thumbnail_file")?.let { parseFile(it) },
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
        val sections: List<Section>,
        val chords: List<Chord>,
        val loopPath: String,
        val loopVolume: Int,
        val loopFile: RemoteFile?,
        val thumbnailUrl: String,
        val thumbnailFile: RemoteFile?
    )

    private data class RemoteFile(val size: Long, val sha256: String, val ext: String)
    private data class RemoteSetlist(val syncId: String, val name: String, val notes: String, val items: List<String>)
    private data class SongPlan(
        val remote: RemoteSong,
        val localId: Long?,
        val target: File,
        val needDownload: Boolean
    )

    companion object {
        private const val TAG = "LibrarySync"
        private const val CHANNEL = "library-sync"
        private const val NOTIFICATION_ID = 7301
        const val KEY_ERROR = "error"
        const val KEY_SONGS = "songs"
        const val KEY_SETLISTS = "setlists"
        const val KEY_DOWNLOADS = "downloads"
        const val KEY_WITHOUT_AUDIO = "without_audio"
    }
}
