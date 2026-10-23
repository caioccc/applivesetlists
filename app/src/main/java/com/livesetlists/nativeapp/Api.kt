package com.livesetlists.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class Api(private val baseUrl: String) {
    private fun request(method: String, path: String, body: String? = null): String {
        val connection = URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 15000
        connection.readTimeout = 30000
        connection.setRequestProperty("Content-Type", "application/json")
        if (body != null) {
            connection.doOutput = true
            connection.outputStream.use { it.write(body.toByteArray()) }
        }
        val stream = if (connection.responseCode in 200..299) connection.inputStream else connection.errorStream
        return stream.bufferedReader().use { it.readText() }.also { connection.disconnect() }
    }
    fun search(query: String): List<SearchItem> {
        val array = JSONObject(request("GET", "/api/search?query=" + URLEncoder.encode(query, "UTF-8"))).getJSONArray("results")
        return (0 until array.length()).map { item ->
            val value = array.getJSONObject(item)
            SearchItem(value.getString("id"), value.getString("title"), value.optString("channel"), if (value.isNull("duration")) null else value.getInt("duration"), value.optString("thumbnail"))
        }
    }
    fun enqueue(items: List<SearchItem>): String {
        val body = JSONObject().put("items", JSONArray(items.map { JSONObject().put("video_id", it.id).put("title", it.title).put("channel", it.channel).put("duration", it.duration).put("thumbnail", it.thumbnail) })).toString()
        return JSONObject(request("POST", "/api/download", body)).getString("job_id")
    }
    fun status(jobId: String): JSONObject = JSONObject(request("GET", "/api/download/$jobId"))
    fun downloadUrl(jobId: String): String = baseUrl.trimEnd('/') + "/api/download/$jobId/file"
}
