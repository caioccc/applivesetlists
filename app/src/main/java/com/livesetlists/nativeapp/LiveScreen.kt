package com.livesetlists.nativeapp

import android.app.AlertDialog
import android.graphics.Typeface
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.ColorStateList
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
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
    private var bottomPlay: IconView? = null

    private val compact = resources.configuration.screenHeightDp < 600
    /** Música escolhida enquanto outra toca: fica na fila, sem interromper. */
    private var queued: Song? = null
    private var stopButton: IconView? = null
    private val header = StageHeader(context, compact, object : StageHeader.Actions {
        override fun exit() = onExit()
        override fun restart() = seek(0L)
        override fun togglePlay() = this@LiveScreen.togglePlay()
        override fun ramp() {
            service?.toggleRamp()
        }
        override fun openPads() {
            service?.let { showPadDialog(context, it) { syncMixer() } }
        }
        override fun openAdjust() {
            service?.let { showAdjustDialog(context, it) }
        }
        override fun openSettings() = this@LiveScreen.openSettings()
        override fun openMenu(anchor: View) = this@LiveScreen.openMenu(anchor)
    })
    private val songRow = LinearLayout(context)
    private val songScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
    private val songViews = mutableListOf<Pair<View, TextView>>()
    private val metaViews = mutableListOf<TextView>()
    private val sectionList = LinearLayout(context).apply { orientation = VERTICAL }
    private val sectionScroll = ScrollView(context)
    private val sectionInfo = context.text("", 13f, Palette.TEXT_DIM)
    private val sectionTitle = context.text("", 16f, bold = true)
    private val sectionViews = mutableListOf<SectionCard>()
    private val strips = mutableMapOf<String, Strip>()
    private val timeline = TimelineView(context)
    private val total = context.text("0:00", 13f, Palette.TEXT_DIM)
    private val fadeButton = context.text("▼ Fade FX/Pads", 12f, Palette.GOLD, bold = true)

    private class Strip(
        val root: View, val fader: VerticalFader, val pan: PanKnob, val mute: TextView, val solo: TextView
    )
    private class SectionCard(
        val root: View, val badge: TextView, val loop: IconView, val countdown: TextView,
        val progress: ProgressBar, val section: Section
    )

    private val serviceListener = object : LiveAudioService.Listener {
        override fun onPlaybackChanged(playing: Boolean) {
            renderPlayState(playing)
        }

        override fun onBeat(beat: Int) {
            header.beat.pulse(beat, service?.bpm ?: 120)
        }

        override fun onStopped() {
            handler.post { queued?.let { select(it) } }
        }

        override fun onStageStateChanged() {
            renderStage()
            syncMixer()
            paintSections()
            updateFadeButton()
            service?.let { renderCountdown(it.position()) }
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
        addView(header)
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

    private fun buildSongStrip() {
        songScroll.addView(songRow)
        songScroll.setPadding(dp(10f), 0, dp(10f), dp(6f))
        addView(songScroll, LayoutParams(-1, -2))
    }

    private fun buildMiddle() {
        val middle = LinearLayout(context).apply { setPadding(dp(10f), 0, dp(10f), 0) }
        val left = panel()
        val leftHeader = row()
        leftHeader.addView(context.text("SEÇÕES • 2 toques/segurar: loop", 14f, Palette.TEXT_DIM, true), LayoutParams(0, -2, 1f))
        leftHeader.addView(sectionInfo)
        left.addView(leftHeader)
        sectionScroll.addView(sectionList)
        left.addView(sectionScroll, LayoutParams(-1, 0, 1f).apply { topMargin = dp(6f) })
        middle.addView(left, LayoutParams(0, -1, 0.4f).apply { marginEnd = dp(8f) })

        val right = panel()
        val rightHeader = row()
        rightHeader.addView(context.text("MIXER DE PALCO", 13f, Palette.TEXT_DIM, true), LayoutParams(0, -2, 1f))
        fadeButton.gravity = Gravity.CENTER
        fadeButton.setPadding(dp(12f), 0, dp(12f), 0)
        fadeButton.contentDescription = "Fade de emergência: toque para abaixar ou voltar FX e Pads suavemente"
        clickable(fadeButton) { service?.toggleFade() }
        updateFadeButton()
        rightHeader.addView(fadeButton, LayoutParams(-2, dp(if (compact) 28f else 36f)).apply { marginEnd = dp(8f) })
        rightHeader.addView(context.text("⚙", 22f, Palette.TEXT_DIM).apply {
            gravity = Gravity.CENTER
            contentDescription = "Andamento, tom do pad e presets do mixer"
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
        val knob = PanKnob(context)
        knob.pan = 0
        knob.onChange = { service?.setPan(channel, it) }
        root.addView(knob, LayoutParams(-1, dp(if (compact) 32f else 44f)))
        val buttons = row()
        val mute = toggle("M", "Mute $title") { service?.let { live -> live.setMuted(channel, !live.mixer.isMuted(channel)) } }
        val solo = toggle("S", "Solo $title") { service?.let { live -> live.setSolo(channel, !live.mixer.isSolo(channel)) } }
        val size = dp(if (compact) 36f else 48f)
        buttons.addView(mute, LayoutParams(0, size, 1f).apply { marginEnd = dp(3f) })
        buttons.addView(solo, LayoutParams(0, size, 1f))
        root.addView(buttons)
        return Strip(root, fader, knob, mute, solo)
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
        bottom.addView(context.text("LINHA DO TEMPO", 11f, Palette.TEXT_DIM, true))
        val track = row()
        track.addView(sectionTitle, LayoutParams(dp(if (compact) 110f else 160f), -2))
        track.addView(timeline, LayoutParams(0, dp(if (compact) 30f else 40f), 1f))
        track.addView(total)
        bottom.addView(track)
        timeline.onSeek = { seek(it) }

        val controls = row().apply { gravity = Gravity.CENTER }
        fun transport(icon: Icon, description: String, action: () -> Unit) {
            val button = IconView(context, icon, 18f).apply {
                contentDescription = description
                background = context.rounded(Palette.SURFACE_SOFT, 12f)
                clickable(this) { action() }
            }
            val size = LayoutParams(dp(if (compact) 48f else 56f), dp(if (compact) 36f else 44f))
            controls.addView(button, size.apply { marginStart = dp(6f); marginEnd = dp(6f) })
            if (icon == Icon.PLAY) bottomPlay = button
            if (icon == Icon.STOP) stopButton = button
        }
        transport(Icon.PREVIOUS, "Música anterior") { move(-1) }
        transport(Icon.PLAY, "Reproduzir ou pausar") { togglePlay() }
        transport(Icon.STOP, "Parar com fade-out") { service?.stop() }
        transport(Icon.NEXT, "Próxima música") { move(1) }
        bottom.addView(controls, LayoutParams(-1, -2).apply { topMargin = dp(4f) })
        addView(bottom, LayoutParams(-1, -2).apply { setMargins(dp(10f), dp(8f), dp(10f), dp(8f)) })
    }

    // ---------- setlist e músicas ----------
    fun openSetlist(id: Long): Boolean {
        val items = db.setlistSongs(id)
        if (items.isEmpty()) return false
        val changed = id != setlistId
        if (changed) queued = null
        setlistId = id
        songs = items
        header.setlistName.text = db.setlists().firstOrNull { it.id == id }?.name.orEmpty()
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
        header.setlistName.text = db.setlists().firstOrNull { it.id == setlistId }?.name.orEmpty()
        buildSongCards()
        val fresh = songs.firstOrNull { it.id == selected?.id }
        queued = songs.firstOrNull { it.id == queued?.id }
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
        queued = null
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

    /** Avançar e voltar já tocam; avançar respeita a música que estiver na fila. */
    private fun move(direction: Int) {
        val next = queued.takeIf { direction > 0 }
            ?: songs.getOrNull(songs.indexOfFirst { it.id == selected?.id } + direction)
            ?: return
        select(next, play = true)
        val index = songs.indexOfFirst { it.id == next.id }
        songViews.getOrNull(index)?.first?.let { card ->
            songScroll.smoothScrollTo((card.left - dp(10f)).coerceAtLeast(0), 0)
        }
    }

    /** Um toque: carrega se nada toca; com música tocando, só deixa na fila. */
    private fun choose(song: Song) {
        if (service?.playing == true) {
            queued = song.takeIf { it.id != selected?.id }
            highlightSong()
        } else if (song.id != selected?.id) {
            select(song)
        }
    }

    private fun buildSongCards() {
        songRow.removeAllViews()
        songViews.clear()
        metaViews.clear()
        songs.forEach { song ->
            val card = column().apply { setPadding(dp(2f), dp(2f), dp(2f), dp(2f)); clipToOutline = true }
            val art = context.thumbnail(song, 16f)
            if (!song.hasAudio) {
                val noFx = context.pill("Sem FX", 0xE6141519.toInt(), Palette.GOLD).apply {
                    textSize = 10f
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
                    background = context.rounded(0xE6141519.toInt(), 50f, Palette.GOLD, 1f)
                    contentDescription = "Sem MP3 sincronizado: fader FX indisponível"
                }
                art.addView(
                    noFx,
                    FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
                        setMargins(dp(6f), dp(6f), 0, 0)
                    }
                )
            }
            card.addView(art, LayoutParams(-1, dp(if (compact) 54f else 96f)))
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
            metaViews += metaRow.getChildAt(0) as TextView
            info.addView(metaRow, LayoutParams(-1, -2).apply { topMargin = dp(4f) })
            card.addView(info)

            // Um toque escolhe sem tocar; dois toques já tocam.
            val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent) = true

                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    choose(song)
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (song.id != selected?.id) {
                        select(song, play = true)
                    } else if (service?.playing != true) {
                        service?.play()
                    }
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
            val waiting = songs.getOrNull(index)?.id == queued?.id
            val border = if (current) Palette.ACCENT else if (waiting) Palette.GOLD else Palette.BORDER
            card.background = context.rounded(Palette.SURFACE, 12f, border, if (current || waiting) 3f else 1f)
            state.setTextColor(if (waiting) Palette.GOLD else Palette.ACCENT)
            state.text = when {
                current -> if (playing) "▶ Reproduzindo" else "Selecionada"
                waiting -> "Na fila"
                else -> ""
            }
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
        sections.forEachIndexed { index, section ->
            val card = column().apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(if (compact) 52f else 64f)
                setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
                contentDescription = "${section.name}, ${formatMs(section.startMs)}"
                isClickable = true
            }
            val top = row()
            top.addView(context.text(section.name, 19f, bold = true), LayoutParams(0, -2, 1f))
            val now = context.pill("AGORA", Palette.GOLD, Palette.BG)
            top.addView(now)
            val loopButton = IconView(context, Icon.LOOP, 22f).apply {
                contentDescription = "Repetir a seção ${section.name}"
                clickable(this) { service?.toggleSectionLoop(index) }
            }
            top.addView(loopButton, LayoutParams(dp(44f), dp(36f)).apply { marginStart = dp(8f) })
            card.addView(top)
            card.addView(context.text(formatMs(section.startMs), 12f, Palette.TEXT_DIM))
            val countdown = context.text("", 13f, Palette.TEXT, bold = true)
            card.addView(countdown, LayoutParams(-1, -2).apply { topMargin = dp(2f) })
            val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                progressTintList = ColorStateList.valueOf(Palette.TEXT)
                progressBackgroundTintList = ColorStateList.valueOf(0x55000000)
            }
            card.addView(progress, LayoutParams(-1, dp(5f)).apply { topMargin = dp(4f) })
            val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent) = true

                // Toque simples salta para a seção; duplo toque ou segurar trava/solta o loop.
                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    if (index != activeSection) seek(section.startMs)
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    card.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    service?.toggleSectionLoop(index)
                    return true
                }

                override fun onLongPress(e: MotionEvent) {
                    card.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    service?.toggleSectionLoop(index)
                }
            })
            card.setOnTouchListener { _, event -> gestures.onTouchEvent(event) }
            sectionList.addView(card, LayoutParams(-1, -2).apply { bottomMargin = dp(8f) })
            sectionViews += SectionCard(card, now, loopButton, countdown, progress, section)
        }
        if (sections.isEmpty()) {
            sectionList.addView(context.text("Sem seções. Adicione no desktop e sincronize.", 14f, Palette.MUTED).apply { maxLines = 3 })
        }
        activeSection = if (sections.isEmpty()) -1 else 0
        paintSections()
        sectionViews.getOrNull(activeSection)?.let {
            sectionInfo.text = "${activeSection + 1} de ${sections.size} • ${formatMs(it.section.startMs)}"
        } ?: run { sectionInfo.text = "" }
    }

    private fun highlightSection(index: Int) {
        if (index == activeSection) return
        activeSection = index
        paintSections()
        sectionViews.getOrNull(index)?.let { card ->
            sectionScroll.post { sectionScroll.smoothScrollTo(0, (card.root.top - dp(6f)).coerceAtLeast(0)) }
            sectionInfo.text = "${index + 1} de ${sections.size} • ${formatMs(card.section.startMs)}"
        }
    }

    private fun updateFadeButton() {
        val faded = service?.faded == true
        fadeButton.text = if (faded) "▲ Voltar FX/Pads" else "▼ Fade FX/Pads"
        fadeButton.setTextColor(if (faded) Palette.BG else Palette.GOLD)
        fadeButton.background = context.rounded(if (faded) Palette.GOLD else Palette.SURFACE_SOFT, 8f, Palette.GOLD)
    }

    private fun blend(top: Int, base: Int, amount: Float): Int {
        fun mix(shift: Int): Int {
            val a = (top shr shift) and 0xFF
            val b = (base shr shift) and 0xFF
            return (b + (a - b) * amount).toInt()
        }
        return (0xFF shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }

    private fun paintSections() {
        val looped = service?.loopIndex ?: -1
        sectionViews.forEachIndexed { position, card ->
            val color = context.sectionColor(card.section.name)
            val active = position == activeSection
            val loop = position == looped
            // Fundo tingido com a cor da seção; a atual fica mais forte.
            card.root.background = context.rounded(
                blend(color, Palette.SURFACE, if (active) 0.6f else 0.22f),
                12f,
                if (loop) Palette.GOLD else color,
                if (loop) 4f else 2f
            )
            card.loop.tint = if (loop) Palette.BG else Palette.TEXT
            card.loop.background = context.rounded(if (loop) Palette.GOLD else 0x33FFFFFF, 8f)
            card.badge.visibility = if (active || loop) View.VISIBLE else View.GONE
            card.countdown.visibility = if (active) View.VISIBLE else View.GONE
            card.progress.visibility = if (active) View.VISIBLE else View.GONE
            if (loop) {
                card.badge.text = "⟲ EM LOOP"
                card.badge.background = context.rounded(Palette.ACCENT, 50f)
                card.badge.setTextColor(Palette.BG)
            } else {
                card.badge.text = "AGORA"
                card.badge.background = context.rounded(Palette.GOLD, 50f)
                card.badge.setTextColor(Palette.BG)
            }
        }
    }

    /** Barra de progresso e contagem regressiva até a próxima seção, em segundos e compassos 4/4. */
    private fun renderCountdown(position: Long) {
        val live = service ?: return
        val card = sectionViews.getOrNull(activeSection) ?: return
        if (live.song?.id != selected?.id) return
        val start = card.section.startMs
        val end = live.sectionEnd(activeSection).coerceAtLeast(start + 1L)
        val remaining = (end - position).coerceAtLeast(0L)
        val seconds = (remaining + 999) / 1000
        val barMs = 60_000L * live.beatsPerBar
        val bars = (remaining * live.bpm + barMs - 1) / barMs
        val target = when {
            live.loopIndex == activeSection -> "repetir"
            else -> sections.getOrNull(activeSection + 1)?.name ?: "o fim"
        }
        val value = "${seconds}s • $bars comp. até $target"
        if (card.countdown.text.toString() != value) card.countdown.text = value
        card.progress.progress = ((position - start) * 1000 / (end - start)).toInt().coerceIn(0, 1000)
    }

    // ---------- reprodução ----------
    private fun seek(positionMs: Long) {
        service?.seekTo(positionMs)
        renderPosition(positionMs)
    }

    private fun togglePlay() {
        val live = service ?: return
        // Play durante um fade desiste dele e a música segue.
        if (live.ramping) live.toggleRamp() else if (live.playing) live.pause() else live.play()
    }

    private fun renderPlayState(playing: Boolean) {
        header.renderPlaying(playing)
        bottomPlay?.icon = if (playing) Icon.PAUSE else Icon.PLAY
        bottomPlay?.tint = if (playing) Palette.ACCENT else Palette.TEXT
        if (!playing) header.beat.pulse(-1)
        renderStage()
        highlightSong()
    }

    /** BPM, compasso, tom, pad, rampa e atalhos, sempre a partir do serviço. */
    private fun renderStage() {
        val live = service
        val loaded = live?.takeIf { it.song != null }
        header.renderTempo(loaded?.bpm, loaded?.beatsPerBar ?: 4, loaded?.displayKey.orEmpty())
        header.renderPad(live?.padsActive == true)
        header.renderRamp(live?.ramping == true)
        stopButton?.tint = if (live?.ramping == true) Palette.GOLD else Palette.TEXT
        // Cada card mostra só o tom que vai tocar; o da música atual inclui a transposição.
        songs.forEachIndexed { index, song ->
            val tone = if (loaded != null && loaded.song?.id == song.id) {
                "Tom: ${loaded.displayKey.ifBlank { "—" }}"
            } else {
                song.keyLabel
            }
            metaViews.getOrNull(index)?.text = "${song.bpm} BPM • $tone"
        }
    }

    private fun renderPosition(position: Long) {
        timeline.setPosition(position)
        header.renderTime(position, shownDuration.takeIf { it > 0 } ?: selected?.durationMs ?: 0L)
        highlightSection(sections.indexOfLast { it.startMs <= position }.coerceAtLeast(if (sections.isEmpty()) -1 else 0))
        val current = sections.lastOrNull { it.startMs <= position }
        sectionTitle.text = current?.name.orEmpty()
        sectionTitle.setTextColor(current?.let { context.sectionColor(it.name) } ?: Palette.TEXT)
        renderCountdown(position)
    }

    private fun openMenu(anchor: View) {
        PopupMenu(context, anchor).apply {
            menu.add(0, 1, 0, "Ajustes do mixer")
            menu.add(0, 2, 1, "Voltar às setlists")
            setOnMenuItemClickListener {
                if (it.itemId == 1) openSettings() else onExit()
                true
            }
        }.show()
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
            strip.pan.pan = live.mixer.panOf(channel)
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
        layout.addView(context.text("MIXER DE PALCO", 12f, Palette.TEXT_DIM, true).apply {
            setPadding(0, dp(12f), 0, dp(4f))
        })
        layout.addView(Switch(context).apply {
            text = "Mesmo mixer para todas as músicas"
            setTextColor(Palette.TEXT)
            minHeight = dp(56f)
            isChecked = live.globalMix
            setOnCheckedChangeListener { _, checked -> live.useGlobalMix(checked) }
        })
        layout.addView(context.text("Salvar mix atual como padrão", 16f, Palette.ACCENT, true).apply {
            gravity = Gravity.CENTER
            contentDescription = "Salvar mix atual como padrão para músicas sem preset"
            background = context.rounded(Palette.SURFACE_SOFT, 10f, Palette.BORDER)
            clickable(this) {
                live.saveAsDefaultMix()
                Toast.makeText(context, "Padrão salvo para músicas sem preset próprio.", Toast.LENGTH_SHORT).show()
            }
        }, LayoutParams(-1, dp(50f)).apply { topMargin = dp(8f); bottomMargin = dp(8f) })
        AlertDialog.Builder(context)
            .setTitle("Ajustes do mixer")
            .setView(ScrollView(context).apply { addView(layout) })
            .setPositiveButton("Fechar", null)
            .show()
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
