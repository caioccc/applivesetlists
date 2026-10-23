package com.livesetlists.nativeapp

import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject

class YouTubeSearch {
    fun search(query: String, limit: Int = 50): List<SearchItem> {
        val request = YoutubeDLRequest("ytsearch${limit}:${query.trim()}").apply {
            addOption("--flat-playlist")
            addOption("--dump-json")
            addOption("--skip-download")
            addOption("--ignore-errors")
            addOption("--no-warnings")
        }
        val response = YoutubeDL.getInstance().execute(request)
        return response.out.lineSequence()
            .mapNotNull { line -> parseResult(line) }
            .distinctBy { item -> item.id }
            .take(limit)
            .toList()
    }

    private fun parseResult(line: String): SearchItem? {
        val value = try {
            JSONObject(line.trim())
        } catch (_: Exception) {
            return null
        }
        val id = value.optString("id")
        if (id.isBlank()) return null
        return SearchItem(
            id = id,
            title = value.optString("title").ifBlank { "Sem título" },
            channel = value.optString("channel")
                .ifBlank { value.optString("uploader") }
                .ifBlank { "Canal desconhecido" },
            duration = if (value.isNull("duration")) null else value.optDouble("duration").toInt(),
            thumbnail = value.optString("thumbnail").takeIf { it.isNotBlank() }
                ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg"
        )
    }
}
