package com.livesetlists.nativeapp

import android.content.Context

object SyncPrefs {
    private const val FILE = "sync_prefs"
    private const val KEY_URL = "url"
    private const val KEY_TOKEN = "token"
    private const val KEY_DESKTOP = "desktop"
    private const val KEY_DESKTOP_ID = "desktop_id"
    private const val KEY_LAST_SYNC = "last_sync"

    data class Pairing(
        val url: String,
        val token: String,
        val desktop: String,
        val desktopId: String,
        val lastSync: Long
    )

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(context: Context): Pairing? {
        val values = prefs(context)
        val url = values.getString(KEY_URL, "").orEmpty().trimEnd('/')
        val token = values.getString(KEY_TOKEN, "").orEmpty()
        if (url.isBlank() || token.isBlank()) return null
        return Pairing(
            url = url,
            token = token,
            desktop = values.getString(KEY_DESKTOP, "").orEmpty(),
            desktopId = values.getString(KEY_DESKTOP_ID, "").orEmpty(),
            lastSync = values.getLong(KEY_LAST_SYNC, 0L)
        )
    }

    fun url(context: Context): String = prefs(context).getString(KEY_URL, "").orEmpty()
    fun token(context: Context): String = prefs(context).getString(KEY_TOKEN, "").orEmpty()
    fun desktopName(context: Context): String = prefs(context).getString(KEY_DESKTOP, "").orEmpty()

    fun save(context: Context, url: String, token: String, desktop: String, desktopId: String) {
        prefs(context).edit()
            .putString(KEY_URL, url.trim().trimEnd('/'))
            .putString(KEY_TOKEN, token.trim())
            .putString(KEY_DESKTOP, desktop)
            .putString(KEY_DESKTOP_ID, desktopId)
            .apply()
    }

    fun markSynced(context: Context) {
        prefs(context).edit().putLong(KEY_LAST_SYNC, System.currentTimeMillis()).apply()
    }

    fun clear(context: Context) {
        prefs(context).edit().clear().apply()
    }
}
