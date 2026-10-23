package com.livesetlists.nativeapp

import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File

class NativeDownloader(private val outputDirectory: File) {
    fun download(items: List<SearchItem>, progress: (completed: Int, total: Int) -> Unit) {
        outputDirectory.mkdirs()
        items.forEachIndexed { index, item ->
            val request = YoutubeDLRequest("https://www.youtube.com/watch?v=${item.id}").apply {
                addOption("--no-playlist")
                addOption("--no-mtime")
                addOption("--extract-audio")
                addOption("--audio-format", "mp3")
                addOption("--audio-quality", "192K")
                addOption("-o", File(outputDirectory, "%(title).180s [${item.id}].%(ext)s").absolutePath)
            }
            val response = YoutubeDL.getInstance().execute(request)
            val downloaded = outputDirectory.listFiles()
                ?.filter { it.isFile && it.name.contains("[${item.id}]") && it.extension.equals("mp3", true) }
                ?.maxByOrNull { it.lastModified() }
                ?: throw IllegalStateException(
                    "O download de ${item.title} não gerou um MP3. " +
                        response.out.takeLast(500).replace('\n', ' ')
                )
            progress(index + 1, items.size)
        }
    }
}
