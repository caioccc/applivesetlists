package com.livesetlists.nativeapp

import android.content.Context
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Listagem das setlists sincronizadas. */
class SetlistsScreen(
    context: Context,
    private val db: LocalDb,
    onSync: () -> Unit,
    private val onOpen: (Setlist) -> Unit
) : LinearLayout(context) {
    private val status = context.text("", 14f, Palette.TEXT_DIM)
    private val list = LinearLayout(context).apply { orientation = VERTICAL }

    init {
        orientation = VERTICAL
        val header = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24f), dp(10f), dp(24f), dp(10f))
        }
        val brand = LinearLayout(context).apply { orientation = VERTICAL }
        brand.addView(context.text("♫  LIVE SETLISTS", 19f, bold = true))
        brand.addView(context.text("CONTROLE DE PALCO • PLAYER ANDROID", 11f, Palette.MUTED))
        header.addView(brand, LayoutParams(0, -2, 1f))
        header.addView(status, LayoutParams(-2, -2).apply { marginEnd = dp(16f) })
        header.addView(context.text("⟳  Sincronizar com Desktop", 14f, bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(48f)
            setPadding(dp(18f), 0, dp(18f), 0)
            background = context.rounded(Palette.SURFACE_RAISED, 10f, Palette.BORDER)
            clickable(this) { onSync() }
        }, LayoutParams(-2, dp(48f)))
        addView(header)

        val body = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(24f), dp(12f), dp(24f), dp(12f))
        }
        body.addView(context.text("Setlists Sincronizadas", 28f, bold = true))
        body.addView(context.text("Selecione uma setlist para abrir no player de palco", 15f, Palette.TEXT_DIM),
            LayoutParams(-2, -2).apply { topMargin = dp(6f); bottomMargin = dp(14f) })
        body.addView(list)
        addView(ScrollView(context).apply { addView(body) }, LayoutParams(-1, 0, 1f))
        refresh()
    }

    private fun dp(value: Float) = context.dp(value)

    fun refresh(syncing: Boolean = false) {
        val lastSync = SyncPrefs.load(context)?.lastSync ?: 0L
        val whenText = if (lastSync <= 0L) "nunca" else SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(lastSync))
        status.text = when {
            syncing -> "Sincronizando…"
            lastSync > 0L -> "✓ Tablet Sincronizado • $whenText"
            else -> "Ainda não sincronizado"
        }
        list.removeAllViews()
        val setlists = db.setlists()
        if (setlists.isEmpty()) {
            list.addView(context.text("Nenhuma setlist. No desktop, marque as setlists na aba Sincronização e toque em “Sincronizar com Desktop”.", 15f, Palette.MUTED).apply { maxLines = 3 })
        }
        setlists.forEachIndexed { index, setlist -> addCard(setlist, whenText, index == 0) }
    }

    private fun addCard(setlist: Setlist, whenText: String, primary: Boolean) {
        val songs = db.setlistSongs(setlist.id)
        val card = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18f), dp(16f), dp(18f), dp(16f))
            background = context.rounded(Palette.SURFACE, 14f, Palette.BORDER)
        }
        val info = LinearLayout(context).apply { orientation = VERTICAL }
        info.addView(context.text(setlist.name, 20f, bold = true))
        val duration = formatMs(songs.sumOf { it.durationMs })
        info.addView(
            context.text("${songs.size} músicas • Duração: $duration • Última sincronização: $whenText  • ✓ Sincronizada", 13f, Palette.TEXT_DIM),
            LayoutParams(-1, -2).apply { topMargin = dp(8f); bottomMargin = dp(10f) }
        )
        val thumbs = LinearLayout(context)
        songs.forEach { song ->
            thumbs.addView(context.thumbnail(song, 11f), LayoutParams(dp(112f), dp(60f)).apply { marginEnd = dp(10f) })
        }
        info.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(thumbs, FrameLayout.LayoutParams(-2, -2))
        })
        card.addView(info, LayoutParams(0, -2, 1f).apply { marginEnd = dp(16f) })
        card.addView(context.text("▶  Abrir no Player", 16f, if (primary) Palette.BG else Palette.ACCENT, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(20f), 0, dp(20f), 0)
            background = context.rounded(if (primary) Palette.ACCENT else Palette.SURFACE, 10f, Palette.ACCENT)
            clickable(this) { onOpen(setlist) }
        }, LayoutParams(-2, dp(52f)))
        list.addView(card, LayoutParams(-1, -2).apply { bottomMargin = dp(14f) })
    }
}
