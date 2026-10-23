package com.livesetlists.nativeapp

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

class SyncClient(private val baseUrl: String, private val token: String) {
    fun fetchLibrary(): JSONObject {
        val connection = open("/api/sync/library")
        try {
            val code = connection.responseCode
            if (code != 200) throw IllegalStateException(readError(connection, code))
            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val payload = JSONObject(body)
            if (payload.optString("format") != "live-setlists-sync" || payload.optInt("version", 0) < 2) {
                throw IllegalStateException("Formato de sincronização incompatível. Atualize os dois aplicativos.")
            }
            return payload
        } finally {
            connection.disconnect()
        }
    }

    fun downloadAudio(
        syncId: String,
        target: File,
        expectedSize: Long,
        expectedSha256: String,
        onProgress: (Long) -> Unit
    ) {
        target.parentFile?.mkdirs()
        val part = File(target.parentFile, target.name + ".part")
        var existing = if (part.isFile) part.length() else 0L
        if (expectedSize > 0 && existing > expectedSize) {
            part.delete()
            existing = 0L
        }
        if (expectedSize > 0 && existing == expectedSize) {
            verifyAndInstall(part, target, expectedSize, expectedSha256)
            return
        }
        val encoded = URLEncoder.encode(syncId, Charsets.UTF_8.name())
        val connection = open("/api/sync/audio/$encoded")
        try {
            if (existing > 0) connection.setRequestProperty("Range", "bytes=$existing-")
            val code = connection.responseCode
            if (code == 416 && expectedSize > 0 && existing == expectedSize) {
                verifyAndInstall(part, target, expectedSize, expectedSha256)
                return
            }
            if (code != 200 && code != 206) throw IllegalStateException(readError(connection, code))
            if (code == 200 && existing > 0) {
                part.delete()
                existing = 0L
            }
            FileOutputStream(part, existing > 0).use { output ->
                connection.inputStream.use { input ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        onProgress(read.toLong())
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
        if (expectedSize > 0 && part.length() != expectedSize) {
            throw IllegalStateException("Download incompleto (${part.length()} de $expectedSize bytes).")
        }
        verifyAndInstall(part, target, expectedSize, expectedSha256)
    }

    private fun verifyAndInstall(part: File, target: File, expectedSize: Long, expectedSha256: String) {
        if (expectedSize > 0 && part.length() != expectedSize) {
            throw IllegalStateException("Arquivo parcial com tamanho incorreto.")
        }
        if (expectedSha256.isNotBlank()) {
            val actual = sha256(part)
            if (!actual.equals(expectedSha256, ignoreCase = true)) {
                part.delete()
                throw IllegalStateException("O áudio baixado não confere com o arquivo do desktop.")
            }
        }
        if (target.isFile) target.delete()
        if (!part.renameTo(target)) {
            part.copyTo(target, overwrite = true)
            part.delete()
        }
    }

    private fun open(path: String): HttpURLConnection {
        val connection = URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 60_000
        connection.setRequestProperty("X-Sync-Token", token)
        connection.setRequestProperty("Accept", "application/json, audio/mpeg")
        connection.setRequestProperty("Connection", "close")
        return connection
    }

    private fun readError(connection: HttpURLConnection, code: Int): String {
        val body = runCatching {
            connection.errorStream?.bufferedReader()?.use { it.readText() }
        }.getOrNull()
        val message = runCatching { JSONObject(body.orEmpty()).optString("error") }.getOrNull()
        return if (!message.isNullOrBlank()) message else "O desktop respondeu HTTP $code."
    }

    companion object {
        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(1024 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }
    }
}
