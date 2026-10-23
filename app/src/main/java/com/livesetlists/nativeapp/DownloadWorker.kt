package com.livesetlists.nativeapp

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.ffmpeg.FFmpeg
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class DownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val payload = inputData.getString(KEY_ITEMS) ?: return failure("Itens de download ausentes.")
        val items = try {
            parseItems(JSONArray(payload))
        } catch (error: Exception) {
            return failure("Itens de download inválidos: ${error.message}")
        }
        if (items.isEmpty()) return failure("Nenhuma música foi selecionada.")

        return try {
            YoutubeDL.getInstance().init(applicationContext)
            FFmpeg.getInstance().init(applicationContext)
            try {
                YoutubeDL.getInstance().updateYoutubeDL(
                    applicationContext,
                    YoutubeDL.UpdateChannel.STABLE
                )
            } catch (_: Exception) {
                // A versão embutida continua utilizável quando a atualização estiver indisponível.
            }
            val directory = File(applicationContext.getExternalFilesDir(null), "music")
            NativeDownloader(directory).download(items) { completed, total ->
                val item = items[completed - 1]
                directory.listFiles()
                    ?.filter { it.isFile && it.name.contains("[${item.id}]") && it.extension.equals("mp3", true) }
                    ?.maxByOrNull { it.lastModified() }
                    ?.let { LocalDb(applicationContext).importSong(it.absolutePath, item.title) }
                setProgressAsync(workDataOf(KEY_COMPLETED to completed, KEY_TOTAL to total))
            }
            Result.success(workDataOf(KEY_COMPLETED to items.size, KEY_TOTAL to items.size))
        } catch (error: Exception) {
            failure(error.message ?: "Falha no download.")
        }
    }

    private fun parseItems(array: JSONArray): List<SearchItem> = buildList {
        for (index in 0 until array.length()) {
            val value = array.getJSONObject(index)
            add(
                SearchItem(
                    id = value.getString("id"),
                    title = value.getString("title"),
                    channel = value.optString("channel"),
                    duration = if (value.isNull("duration")) null else value.optInt("duration"),
                    thumbnail = value.optString("thumbnail").takeIf { it.isNotBlank() }
                )
            )
        }
    }

    private fun failure(message: String): Result =
        Result.failure(workDataOf(KEY_ERROR to message))

    companion object {
        const val KEY_ITEMS = "items"
        const val KEY_COMPLETED = "completed"
        const val KEY_TOTAL = "total"
        const val KEY_ERROR = "error"

        fun encodeItems(items: List<SearchItem>): String = JSONArray().apply {
            items.forEach { item ->
                put(
                    JSONObject().apply {
                        put("id", item.id)
                        put("title", item.title)
                        put("channel", item.channel)
                        put("duration", item.duration)
                        put("thumbnail", item.thumbnail)
                    }
                )
            }
        }.toString()

        fun constraints(): Constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
    }
}
