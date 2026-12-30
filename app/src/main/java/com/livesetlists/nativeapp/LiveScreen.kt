package com.livesetlists.nativeapp

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/** Player de palco: cards da setlist, seções, mixer e linha do tempo. */
class LiveScreen(context: Context, private val db: LocalDb, private val onExit: () -> Unit) : LinearLayout(context) {
    private val handler = Handler(Looper.getMainLooper())
    private var service: LiveAudioService? = null
    private var bound = false

    private var setlistId = 0L
    private var songs: List<Song> = emptyList()
    private var selected: Song? = null
    private var sections: List<Section> = emptyList()
    private var activeSection = -1
    private var shownDuration = 0L
    private var autoplay = false

    private val compact = resources.configuration.screenHeightDp < 600
    private val setlistName = context.text("", 14f, Palette.TEXT_DIM, bold = true)
    private val songRow = LinearLayout(context)
    private val songScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
    private val songViews = mutableListOf<Pair<View, TextView>>()
    private val sectionList = LinearLayout(context).apply { orientation = VERTICAL }
    private val sectionScroll = ScrollView(context)
    private val sectionInfo = context.text("", 13f, Palette.TEXT_DIM)
    private val sectionViews = mutableListOf<Triple<View, TextView, Section>>()
    private val strips = mutableMapOf<String, Strip>()
    private val timeline = TimelineView(context)
    private val elapsed = context.text("0:00", 13f, Palette.TEXT_DIM)
    private val total = context.text("0:00", 13f, Palette.TEXT_DIM)
    private val playButton = transportButton("▶", "Reproduzir ou pausar", 64f) { togglePlay() }

    private class Strip(val root: View, val fader: VerticalFader, val mute: TextView, val solo: TextView)

    private val serviceListener = object : LiveAudioService.Listener {
        override fun onPlaybackChanged(playing: Boolean) {
            renderPlayState(playing)
        }

        override fun onError(message: String) {
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val live = (binder as? LiveAudioService.LocalBinder)?.service() ?: return
            service = live
            live.setListener(serviceListener)
            // Activity recriada com a música tocando: a tela adota o que o serviço toca.
            val playingSong = live.song?.takeIf { live.playing }
            if (playingSong != null && playingSong.id != selected?.id) {
                selected = playingSong
                sections = db.sections(playingSong.id)
                buildSections()
                highlightSong()
            }
            val song = selected ?: return
            if (live.song?.id != song.id) live.load(song, sections)
            if (autoplay) live.play()
            autoplay = false
            syncMixer()
            renderPlayState(live.playing)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            renderPlayState(false)
        }
    }

    private val poller = object : Runnable {
        override fun run() {
            refreshPosition()
            handler.postDelayed(this, 100L)
        }
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(Palette.BG)
        buildHeader()
        buildSongStrip()
        buildMiddle()
        buildBottom()
        bound = context.bindService(Intent(context, LiveAudioService::class.java), connection, Context.BIND_AUTO_CREATE)
        handler.post(poller)
    }

    // ---------- montagem ----------
    private fun row() = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun column() = LinearLayout(context).apply { orientation = VERTICAL }
    private fun panel() = column().apply {
        background = context.rounded(Palette.SURFACE, 14f, Palette.BORDER)
        setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
    }

    private fun dp(value: Float) = context.dp(value)

    private fun buildHeader() {
        val header = row().apply { setPadding(dp(16f), dp(6f), dp(16f), dp(6f)) }
        val title = context.text("≡♫  LIVE SETLISTS • PLAYER DE PALCO", 16f, bold = true).apply {
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = "Voltar para as setlists"
            minHeight = dp(36f)
            clickable(this) { onExit() }
        }
        header.addView(title, LayoutParams(0, -2, 1f))
        header.addView(setlistName)
        addView(header)
    }

    private fun buildSongStrip() {
        songScroll.addView(songRow)
        songScroll.setPadding(dp(10f), 0, dp(10f), dp(6f))
        addView(songScroll, LayoutParams(-1, -2))
    }

    private fun buildMiddle() {
        val middle = LinearLayout(context).apply { setPadding(dp(10f), 0, dp(10f), 0) }
        val left = panel()
        val leftHeader = row()
        leftHeader.addView(context.text("SEÇÕES • Toque para selecionar", 13f, Palette.TEXT_DIM, true), LayoutParams(0, -2, 1f))
        leftHeader.addView(sectionInfo)
        left.addView(leftHeader)
        sectionScroll.addView(sectionList)
        left.addView(sectionScroll, LayoutParams(-1, 0, 1f).apply { topMargin = dp(6f) })
        middle.addView(left, LayoutParams(0, -1, 0.4f).apply { marginEnd = dp(8f) })

        val right = panel()
        val rightHeader = row()
        rightHeader.addView(context.text("MIXER DE PALCO", 13f, Palette.TEXT_DIM, true), LayoutParams(0, -2, 1f))
        rightHeader.addView(context.text("⚙", 22f, Palette.TEXT_DIM).apply {
            gravity = Gravity.CENTER
            contentDescription = "Andamento, tom do pad e loop de seção"
            clickable(this) { openSettings() }
        }, LayoutParams(dp(44f), dp(if (compact) 28f else 36f)))
        right.addView(rightHeader)
        val channels = LinearLayout(context)
        val names = mapOf(
            MixerState.CLICK to ("Click" to ""), MixerState.SHIMMER to ("Pad 1" to "Shimmer"),
            MixerState.GUITAR to ("Pad 2" to "Guitar"), MixerState.CUSTOM to ("Pad 3" to "Custom"),
            MixerState.LOOP to ("Loop" to ""), MixerState.FX to ("FX" to "")
        )
        MixerState.ALL.forEach { channel ->
            val (title, subtitle) = names.getValue(channel)
            val strip = buildStrip(channel, title, subtitle)
            strips[channel] = strip
            channels.addView(strip.root, LayoutParams(0, -1, 1f).apply { marginStart = dp(3f); marginEnd = dp(3f) })
        }
        right.addView(channels, LayoutParams(-1, 0, 1f).apply { topMargin = dp(4f) })
        middle.addView(right, LayoutParams(0, -1, 0.6f))
        addView(middle, LayoutParams(-1, 0, 1f))
    }

    private fun buildStrip(channel: String, title: String, subtitle: String): Strip {
        val root = column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            background = context.rounded(Palette.SURFACE_RAISED, 12f, Palette.BORDER)
            setPadding(dp(4f), dp(6f), dp(4f), dp(6f))
        }
        root.addView(context.text(title, 14f, bold = true))
        if (!compact) root.addView(context.text(subtitle, 11f, Palette.MUTED))
        val fader = VerticalFader(context).apply { contentDescription = "Volume $title $subtitle" }
        fader.onChange = { service?.setVolume(channel, it) }
        root.addView(fader, LayoutParams(-1, 0, 1f))
        val buttons = row()
        val mute = toggle("M", "Mute $title") { service?.let { live -> live.setMuted(channel, !live.mixer.isMuted(channel)) } }
        val solo = toggle("S", "Solo $title") { service?.let { live -> live.setSolo(channel, !live.mixer.isSolo(channel)) } }
        val size = dp(if (compact) 36f else 48f)
        buttons.addView(mute, LayoutParams(0, size, 1f).apply { marginEnd = dp(3f) })
        buttons.addView(solo, LayoutParams(0, size, 1f))
        root.addView(buttons)
        return Strip(root, fader, mute, solo)
    }

    private fun toggle(label: String, description: String, action: () -> Unit) =
        context.text(label, 14f, bold = true).apply {
            gravity = Gravity.CENTER
            contentDescription = description
            clickable(this) {
                action()
                syncMixer()
            }
        }

    private fun buildBottom() {
        val bottom = panel()
        bottom.addView(context.text("LINHA DO TEMPO", 12f, Palette.TEXT_DIM, true).apply { gravity = Gravity.CENTER })
        val track = row()
        track.addView(elapsed)
        track.addView(timeline, LayoutParams(0, dp(if (compact) 28f else 38f), 1f))
        track.addView(total)
        bottom.addView(track)
        timeline.onSeek = { seek(it) }
        val transport = row().apply { gravity = Gravity.CENTER }
        val small = if (compact) 44f else 52f
        val play = if (compact) 52f else 64f
        listOf(
            transportButton("⏮", "Música anterior", small) { move(-1) } to small,
            playButton to play,
            transportButton("■", "Parar", small) { service?.stop(); renderPosition(0L) } to small,
            transportButton("⏭", "Próxima música", small) { move(1) } to small
        ).forEach { (button, size) ->
            transport.addView(button, LayoutParams(dp(size), dp(size)).apply { marginStart = dp(8f); marginEnd = dp(8f) })
        }
        bottom.addView(transport)
        addView(bottom, LayoutParams(-1, -2).apply { setMargins(dp(10f), dp(8f), dp(10f), dp(8f)) })
    }

    private fun transportButton(label: String, description: String, size: Float, action: () -> Unit) =
        context.text(label, size * 0.34f, bold = true).apply {
            gravity = Gravity.CENTER
            contentDescription = description
            background = context.rounded(Palette.SURFACE_SOFT, size)
            clickable(this) { action() }
        }

    // ---------- setlist e músicas ----------
    fun openSetlist(id: Long): Boolean {
        val items = db.setlistSongs(id)
        if (items.isEmpty()) return false
        val changed = id != setlistId
        setlistId = id
        songs = items
        setlistName.text = db.setlists().firstOrNull { it.id == id }?.name.orEmpty()
        buildSongCards()
        val playingSong = service?.song?.id
        if (changed || selected == null) {
            val start = items.firstOrNull { it.id == playingSong } ?: items.first()
            select(start)
        } else {
            highlightSong()
        }
        return true
    }

    /** Depois de um sync: aplica as mudanças sem interromper o que está tocando. */
    fun refresh() {
        if (setlistId == 0L) return
        songs = db.setlistSongs(setlistId)
        setlistName.text = db.setlists().firstOrNull { it.id == setlistId }?.name.orEmpty()
        buildSongCards()
        val fresh = songs.firstOrNull { it.id == selected?.id }
        if (service?.playing == true) {
            highlightSong()
            return
        }
        val next = fresh ?: songs.firstOrNull()
        if (next == null) {
            service?.unload()
            selected = null
            sections = emptyList()
            buildSections()
            timeline.setData(1L, sections)
        } else {
            select(next)
        }
    }

    private fun select(song: Song, play: Boolean = false) {
        selected = db.song(song.id) ?: song
        val current = selected ?: return
        sections = db.sections(current.id)
        shownDuration = 0L
        service?.load(current, sections)
        if (play) {
            if (service == null) autoplay = true else service?.play()
        }
        buildSections()
        timeline.setData(current.durationMs, sections)
        total.text = formatMs(current.durationMs)
        renderPosition(0L)
        highlightSong()
        syncMixer()
    }

    private fun move(direction: Int) {
        val index = songs.indexOfFirst { it.id == selected?.id } + direction
        if (index !in songs.indices) return
        select(songs[index])
        songViews.getOrNull(index)?.first?.let { card ->
            songScroll.smoothScrollTo((card.left - dp(10f)).coerceAtLeast(0), 0)
        }
    }

    private fun buildSongCards() {
        songRow.removeAllViews()
        songViews.clear()
        songs.forEach { song ->
            val card = column().apply { setPadding(dp(2f), dp(2f), dp(2f), dp(2f)); clipToOutline = true }
            card.addView(context.thumbnail(song, 16f), LayoutParams(-1, dp(if (compact) 54f else 96f)))
            val info = column().apply { setPadding(dp(10f), dp(6f), dp(10f), dp(6f)) }
            val titleRow = row()
            titleRow.addView(context.text(song.title, 14f, bold = true), LayoutParams(0, -2, 1f))
            titleRow.addView(context.text(formatMs(song.durationMs), 11f, Palette.TEXT_DIM))
            info.addView(titleRow)
            info.addView(context.text(song.artist.ifBlank { "Artista não informado" }, 12f, Palette.TEXT_DIM))
            val metaRow = row()
            metaRow.addView(context.text("${song.bpm} BPM • ${song.keyLabel}", 11f, Palette.TEXT_DIM), LayoutParams(0, -2, 1f))
            val state = context.text("", 10f, Palette.ACCENT, bold = true)
            metaRow.addView(state)
            info.addView(metaRow, LayoutParams(-1, -2).apply { topMargin = dp(4f) })
            card.addView(info)

            // Um toque carrega; dois toques já tocam.
            val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent) = true

                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    if (song.id != selected?.id) select(song)
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (song.id != selected?.id) select(song)
                    if (service?.playing != true) service?.play()
                    return true
                }
            })
            card.setOnTouchListener { _, event -> gestures.onTouchEvent(event) }
            songRow.addView(card, LayoutParams(dp(if (compact) 190f else 228f), -2).apply { marginEnd = dp(10f) })
            songViews += card to state
        }
        highlightSong()
    }

    private fun highlightSong() {
        val playing = service?.playing == true
        songViews.forEachIndexed { index, (card, state) ->
            val current = songs.getOrNull(index)?.id == selected?.id
            card.background = context.rounded(
                Palette.SURFACE, 12f, if (current) Palette.ACCENT else Palette.BORDER, if (current) 3f else 1f
            )
            state.text = if (!current) "" else if (playing) "▶ Reproduzindo" else "Selecionada"
        }
    }

    // ---------- seções ----------
    private fun buildSections() {
        sectionList.removeAllViews()
        sectionViews.clear()
        activeSection = -1
        selected?.stageNotes?.takeIf { it.isNotBlank() }?.let { notes ->
            sectionList.addView(context.text("Notas: $notes", 13f, Palette.GOLD).apply { maxLines = 3 })
        }
        sections.forEach { section ->
            val card = column().apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(if (compact) 52f else 64f)
                setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
                contentDescription = "${section.name}, ${formatMs(section.startMs)}"
                clickable(this) { seek(section.startMs) }
            }
            val top = row()
            top.addView(context.text(section.name, 19f, bold = true), LayoutParams(0, -2, 1f))
            val now = context.pill("AGORA", Palette.GOLD, Palette.BG)
            top.addView(now)
            card.addView(top)
            card.addView(context.text(formatMs(section.startMs), 12f, Palette.TEXT_DIM))
            sectionList.addView(card, LayoutParams(-1, -2).apply { bottomMargin = dp(8f) })
            sectionViews += Triple(card, now, section)
        }
        if (sections.isEmpty()) {
            sectionList.addView(context.text("Sem seções. Adicione no desktop e sincronize.", 14f, Palette.MUTED).apply { maxLines = 3 })
            sectionInfo.text = ""
        }
        highlightSection(if (sections.isEmpty()) -1 else 0)
    }

    private fun highlightSection(index: Int) {
        if (index == activeSection) return
        activeSection = index
        sectionViews.forEachIndexed { position, (card, now, section) ->
            val color = context.sectionColor(section.name)
            val active = position == index
            card.background = context.rounded(if (active) color else Palette.SURFACE_RAISED, 12f, color, 2f)
            now.visibility = if (active) View.VISIBLE else View.GONE
            if (active) sectionScroll.post { sectionScroll.smoothScrollTo(0, (card.top - dp(6f)).coerceAtLeast(0)) }
        }
        sectionViews.getOrNull(index)?.let { sectionInfo.text = "${index + 1} de ${sections.size} • ${formatMs(it.third.startMs)}" }
    }

    // ---------- reprodução ----------
    private fun seek(positionMs: Long) {
        service?.seekTo(positionMs)
        renderPosition(positionMs)
    }

    private fun togglePlay() {
        val live = service ?: return
        if (live.playing) live.pause() else live.play()
    }

    private fun renderPlayState(playing: Boolean) {
        playButton.text = if (playing) "❚❚" else "▶"
        playButton.setTextColor(if (playing) Palette.BG else Palette.ACCENT)
        playButton.background = context.rounded(if (playing) Palette.ACCENT else Palette.SURFACE_SOFT, 64f, Palette.ACCENT, 2f)
        highlightSong()
    }

    private fun renderPosition(position: Long) {
        timeline.setPosition(position)
        elapsed.text = formatMs(position)
        highlightSection(sections.indexOfLast { it.startMs <= position }.coerceAtLeast(if (sections.isEmpty()) -1 else 0))
    }

    private fun refreshPosition() {
        val live = service ?: return
        val song = selected ?: return
        if (live.song?.id != song.id) return
        val duration = live.duration()
        if (duration != shownDuration) {
            shownDuration = duration
            timeline.setData(duration, sections)
            total.text = formatMs(duration)
            if (song.hasAudio && duration != song.durationMs) db.updateSongDuration(song.id, duration)
        }
        renderPosition(live.position())
    }

    // ---------- mixer e ajustes ----------
    private fun syncMixer() {
        val live = service ?: return
        strips.forEach { (channel, strip) ->
            strip.root.visibility = if (live.mixer.isVisible(channel)) View.VISIBLE else View.GONE
            val available = channel !in MixerState.PADS || live.hasPad(channel)
            strip.fader.isEnabled = available
            strip.root.alpha = if (available) 1f else 0.45f
            strip.fader.value = live.mixer.volume[channel] ?: 0
            paintToggle(strip.mute, live.mixer.isMuted(channel), Palette.DANGER)
            paintToggle(strip.solo, live.mixer.isSolo(channel), Palette.GOLD)
        }
    }

    private fun paintToggle(view: TextView, on: Boolean, color: Int) {
        view.background = context.rounded(if (on) color else Palette.SURFACE_SOFT, 8f, Palette.BORDER)
        view.setTextColor(if (on) Palette.BG else Palette.TEXT)
    }

    private fun openSettings() {
        val live = service ?: return
        val layout = column().apply { setPadding(dp(24f), dp(12f), dp(24f), dp(12f)) }
        fun stepper(title: String, value: () -> String, change: (Int) -> Unit) {
            val line = row().apply { setPadding(0, dp(6f), 0, dp(6f)) }
            val shown = context.text(value(), 18f, Palette.ACCENT, true).apply { gravity = Gravity.CENTER }
            line.addView(context.text(title, 16f), LayoutParams(0, -2, 1f))
            line.addView(transportButton("−", "Diminuir $title", 48f) { change(-1); shown.text = value() }, LayoutParams(dp(48f), dp(48f)))
            line.addView(shown, LayoutParams(dp(72f), -2))
            line.addView(transportButton("+", "Aumentar $title", 48f) { change(1); shown.text = value() }, LayoutParams(dp(48f), dp(48f)))
            layout.addView(line)
        }
        stepper("BPM", { live.bpm.toString() }) { live.changeBpm(it) }
        stepper("Tom do pad", { live.padKey }) { live.shiftPadKey(it); syncMixer() }
        layout.addView(Switch(context).apply {
            text = "Repetir a seção atual"
            setTextColor(Palette.TEXT)
            minHeight = dp(56f)
            isChecked = live.loopSection
            setOnCheckedChangeListener { _, checked -> live.setLoopSection(checked) }
        })
        AlertDialog.Builder(context).setTitle("Ajustes da música").setView(layout).setPositiveButton("Fechar", null).show()
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        service?.setListener(null)
        if (bound) {
            runCatching { context.unbindService(connection) }
            bound = false
        }
    }
}
