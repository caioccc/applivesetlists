package com.livesetlists.nativeapp

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.SwitchCompat
import com.google.android.material.bottomsheet.BottomSheetDialog

class LiveScreen(context: Context, private val db: LocalDb) : LinearLayout(context) {
    private val handler = Handler(Looper.getMainLooper())
    private var service: LiveAudioService? = null
    private var bound = false

    private var songs: List<Song> = emptyList()
    private var setlists: List<Setlist> = emptyList()
    private var selectedSong: Song? = null
    private var sections: List<Section> = emptyList()
    private var chords: List<Chord> = emptyList()
    private var activeSetlistId = 0L
    private var transposeSteps = 0
    private var bpm = 120

    private var musicMuted = true
    private var clickMuted = false
    private var padMuted = false
    private var loopEnabled = false
    private var countInEnabled = true

    private var activeSectionId: Long? = null
    private var chordIndex = -1
    private var lastDuration = 0L
    private var lastPlaying: Boolean? = null
    private var beatToken = 0

    private lateinit var content: LinearLayout
    private lateinit var leftColumn: LinearLayout
    private lateinit var rightColumn: LinearLayout
    private val isLandscape: Boolean
        get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    private lateinit var setlistName: TextView
    private lateinit var songTitle: TextView
    private lateinit var songSubtitle: TextView
    private lateinit var stageNotes: TextView
    private lateinit var metaCount: TextView
    private lateinit var metaDuration: TextView

    private lateinit var sectionCard: LinearLayout
    private lateinit var sectionName: TextView
    private lateinit var sectionInfo: TextView
    private lateinit var nextSections: LinearLayout
    private lateinit var currentChord: TextView
    private lateinit var nextChords: LinearLayout
    private lateinit var keyPill: TextView
    private lateinit var transposePill: TextView
    private lateinit var bpmValue: TextView
    private lateinit var timeline: SectionTimelineView
    private lateinit var elapsed: TextView
    private lateinit var totalTime: TextView

    private lateinit var musicSeek: SeekBar
    private lateinit var clickSeek: SeekBar
    private lateinit var padSeek: SeekBar
    private lateinit var musicMute: TextView
    private lateinit var clickMute: TextView
    private lateinit var padMute: TextView
    private lateinit var beatDot: View
    private lateinit var loopSwitch: SwitchCompat
    private lateinit var countSwitch: SwitchCompat

    private lateinit var playButton: TextView
    private var syncingControls = false

    private val serviceListener = object : LiveAudioService.Listener {
        override fun onBeat(strong: Boolean) {
            flashBeat(strong)
        }

        override fun onPlaybackChanged(playing: Boolean) {
            renderPlayState(playing)
        }

        override fun onError(message: String) {
            toast(message)
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val live = (binder as? LiveAudioService.LocalBinder)?.service() ?: return
            service = live
            live.setListener(serviceListener)
            val serviceSong = live.song()
            if (serviceSong != null) {
                val local = db.song(serviceSong.id) ?: serviceSong
                applySong(local, loadService = false)
            } else {
                selectedSong?.let { live.loadSession(it, sections) }
            }
            syncControlsFromService()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            renderPlayState(false)
        }
    }

    private val poller = object : Runnable {
        override fun run() {
            refreshPlaybackUi()
            handler.postDelayed(this, 100L)
        }
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(Palette.BG)
        setPadding(context.dp(16f), context.dp(8f), context.dp(16f), 0)
        buildTop()
        buildContent()
        buildTransport()
        refreshLibrary(selectFirst = true)
        val intent = Intent(context, LiveAudioService::class.java)
        runCatching { context.startService(intent) }
        runCatching { context.bindService(intent, connection, Context.BIND_AUTO_CREATE) }
        bound = true
        handler.post(poller)
    }

    fun refresh() {
        refreshLibrary(selectFirst = false)
        syncControlsFromService()
    }

    fun selectSongById(id: Long) {
        if (songs.none { it.id == id }) {
            activeSetlistId = 0L
            songs = db.songs()
        }
        db.song(id)?.let { applySong(it, loadService = true, autoplay = service?.isPlaying() == true) }
    }

    fun openSetlist(id: Long): Boolean {
        val setlistSongs = db.setlistSongs(id)
        if (setlistSongs.isEmpty()) return false
        service?.stop()
        activeSetlistId = id
        setlists = db.setlists()
        songs = setlistSongs
        applySong(setlistSongs.first(), loadService = true)
        return true
    }

    fun stopPlayback() {
        service?.stop()
    }

    private fun buildTop() {
        val top = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titles = LinearLayout(context).apply { orientation = VERTICAL }
        val live = label("● AO VIVO", 12f, Palette.ACCENT, bold = true).apply { letterSpacing = 0.14f }
        setlistName = label("TODAS AS MÚSICAS", 12f, Palette.MUTED).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        titles.addView(live)
        titles.addView(setlistName)
        top.addView(titles, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val songsButton = label("Músicas", 14f, Palette.TEXT, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(context.dp(16f), context.dp(9f), context.dp(16f), context.dp(9f))
            background = context.rounded(Palette.SURFACE_RAISED, 50f, Palette.BORDER, 1f)
            clickable(this) { openSongSheet() }
        }
        top.addView(songsButton)
        addView(top, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        songTitle = label("Selecione uma música", if (isLandscape) 21f else 27f, Palette.TEXT, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            isSelected = true
            setSingleLine(true)
            setHorizontallyScrolling(true)
            setPadding(0, context.dp(if (isLandscape) 3f else 10f), 0, 0)
        }
        addView(songTitle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        songSubtitle = label("", 13f, Palette.TEXT_DIM).apply { maxLines = 1 }
        addView(songSubtitle)

        val meta = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(8f), 0, context.dp(4f))
        }
        metaCount = context.pill("0 músicas")
        metaDuration = context.pill("0:00", Palette.SURFACE_SOFT, Palette.ACCENT)
        meta.addView(metaCount)
        meta.addView(spaceView(8f))
        meta.addView(metaDuration)
        addView(meta)

        stageNotes = label("", if (isLandscape) 12f else 13f, Palette.GOLD).apply {
            maxLines = if (isLandscape) 1 else 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, context.dp(if (isLandscape) 2f else 4f), 0, context.dp(if (isLandscape) 2f else 4f))
        }
        addView(stageNotes)
    }

    private fun buildContent() {
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        content = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(0, context.dp(4f), 0, context.dp(8f))
        }
        scroll.addView(content)

        val columns = LinearLayout(context).apply {
            orientation = if (isLandscape) HORIZONTAL else VERTICAL
            gravity = Gravity.TOP
            isBaselineAligned = false
        }
        leftColumn = LinearLayout(context).apply { orientation = VERTICAL }
        rightColumn = LinearLayout(context).apply { orientation = VERTICAL }
        val leftParams = if (isLandscape) {
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        } else {
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        val rightParams = if (isLandscape) {
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = context.dp(12f)
            }
        } else {
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        columns.addView(leftColumn, leftParams)
        columns.addView(rightColumn, rightParams)
        content.addView(columns, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        sectionCard = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding(context.dp(18f), context.dp(if (isLandscape) 8f else 12f), context.dp(18f), context.dp(if (isLandscape) 8f else 12f))
            minimumHeight = context.dp(if (isLandscape) 104f else 142f)
        }
        sectionCard.asCard(Palette.SECTION_DEFAULT, 24f, 0x33FFFFFF)
        val tag = label("SEÇÃO ATUAL", 11f, 0xCCFFFFFF.toInt(), bold = true).apply { letterSpacing = 0.16f }
        sectionName = label("Sem seções", if (isLandscape) 30f else 38f, Palette.TEXT, bold = true).apply {
            gravity = Gravity.CENTER
            maxLines = 2
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isLandscape) 30f else 38f)
        }
        sectionInfo = label("Adicione marcadores na aba Marcadores", 12f, 0xCCFFFFFF.toInt()).apply {
            gravity = Gravity.CENTER
            maxLines = 1
        }
        sectionCard.addView(tag, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        sectionCard.addView(sectionName, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        sectionCard.addView(sectionInfo, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        addBlock(sectionCard, 0f)

        val nextLabel = label("PRÓXIMAS SEÇÕES", 11f, Palette.MUTED, bold = true).apply { letterSpacing = 0.12f }
        addBlock(nextLabel, 12f)
        nextSections = LinearLayout(context).apply { orientation = HORIZONTAL }
        val nextScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        nextScroll.addView(nextSections)
        addBlock(nextScroll, 4f)

        val harmony = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(context.dp(16f), context.dp(12f), context.dp(16f), context.dp(14f))
        }
        harmony.asCard()
        val harmonyHeader = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        harmonyHeader.addView(label("HARMONIA", 11f, Palette.MUTED, bold = true).apply { letterSpacing = 0.12f })
        harmonyHeader.addView(horizontalSpace())
        harmonyHeader.addView(pillButton("Tom −") { changeTranspose(-1) })
        harmonyHeader.addView(spaceView(6f))
        transposePill = context.pill("0", Palette.SURFACE_SOFT, Palette.ACCENT).apply { gravity = Gravity.CENTER }
        harmonyHeader.addView(transposePill)
        harmonyHeader.addView(spaceView(6f))
        harmonyHeader.addView(pillButton("Tom +") { changeTranspose(1) })
        harmony.addView(harmonyHeader)

        currentChord = label("—", if (isLandscape) 42f else 58f, Palette.TEXT, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, context.dp(if (isLandscape) 0f else 4f), 0, context.dp(2f))
        }
        harmony.addView(currentChord, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val keyRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
        }
        keyPill = context.pill("Tom —", Palette.SURFACE_SOFT, Palette.ACCENT)
        keyRow.addView(keyPill)
        harmony.addView(keyRow)

        val nextChordLabel = label("PRÓXIMOS ACORDES", 11f, Palette.MUTED, bold = true).apply {
            letterSpacing = 0.12f
            setPadding(0, context.dp(8f), 0, context.dp(4f))
        }
        harmony.addView(nextChordLabel)
        nextChords = LinearLayout(context).apply { orientation = HORIZONTAL }
        val chordScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        chordScroll.addView(nextChords)
        harmony.addView(chordScroll)
        addBlock(harmony, 12f)

        val timelineCard = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(context.dp(14f), context.dp(10f), context.dp(14f), context.dp(6f))
        }
        timelineCard.asCard()
        val timelineHeader = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        elapsed = label("0:00", 15f, Palette.TEXT, bold = true)
        totalTime = label("0:00", 15f, Palette.MUTED, bold = true)
        timelineHeader.addView(elapsed)
        timelineHeader.addView(horizontalSpace())
        timelineHeader.addView(label("LINHA DO TEMPO", 10f, Palette.MUTED, bold = true).apply { letterSpacing = 0.12f })
        timelineHeader.addView(horizontalSpace())
        timelineHeader.addView(totalTime)
        timelineCard.addView(timelineHeader)

        timeline = SectionTimelineView(context).apply {
            onSeek = { position ->
                service?.seekTo(position)
                elapsed.text = formatMs(position)
            }
        }
        timelineCard.addView(timeline, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, context.dp(36f)))
        addBlock(timelineCard, if (isLandscape) 0f else 12f, rightColumn)

        addBlock(buildMixCard(), 12f, rightColumn)
        addBlock(buildOptionsCard(), 12f, rightColumn)

        addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun buildMixCard(): LinearLayout {
        val mix = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(context.dp(14f), context.dp(12f), context.dp(14f), context.dp(10f))
        }
        mix.asCard()
        mix.addView(label("MIX DE PALCO", 11f, Palette.MUTED, bold = true).apply { letterSpacing = 0.12f })

        val musicRow = volumeRow("Música", 100, false,
            onVolume = { service?.setMusicVolume(it) },
            onMute = { muted ->
                musicMuted = muted
                service?.setMusicMuted(muted)
                renderMute(musicMute, muted)
            })
        musicSeek = musicRow.first
        musicMute = musicRow.second
        renderMute(musicMute, true)
        mix.addView(musicRow.third)

        val clickRow = volumeRow("Click", 100, true,
            onVolume = { service?.setClickVolume(it) },
            onMute = { muted ->
                clickMuted = muted
                service?.setClickMuted(muted)
                renderMute(clickMute, muted)
                renderBeatDot()
            })
        clickSeek = clickRow.first
        clickMute = clickRow.second
        mix.addView(clickRow.third)

        val padRow = volumeRow("Pad", 50, false,
            onVolume = { service?.setPadVolume(it) },
            onMute = { muted ->
                padMuted = muted
                service?.setPadMuted(muted)
                renderMute(padMute, muted)
            })
        padSeek = padRow.first
        padMute = padRow.second
        mix.addView(padRow.third)
        return mix
    }

    private fun volumeRow(
        title: String,
        progress: Int,
        withDot: Boolean,
        onVolume: (Float) -> Unit,
        onMute: (Boolean) -> Unit
    ): Triple<SeekBar, TextView, LinearLayout> {
        val wrapper = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(0, context.dp(8f), 0, 0)
        }
        val head = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        if (withDot) {
            beatDot = View(context).apply {
                background = context.rounded(Palette.BEAT_OFF, 50f)
            }
            head.addView(beatDot, LinearLayout.LayoutParams(context.dp(10f), context.dp(10f)).apply { marginEnd = context.dp(8f) })
        }
        head.addView(label(title, 14f, Palette.TEXT, bold = true))
        head.addView(horizontalSpace())
        val mute = label(if (title == "Click") "Ativo" else "Ativo", 12f, Palette.ACCENT, bold = true).apply {
            setPadding(context.dp(12f), context.dp(5f), context.dp(12f), context.dp(5f))
            background = context.rounded(Palette.SURFACE_SOFT, 50f)
            clickable(this) {
                val next = text != "Mudo"
                onMute(next)
            }
        }
        head.addView(mute)
        wrapper.addView(head)

        val seek = SeekBar(context).apply {
            max = 100
            this.progress = progress
            progressTintList = ColorStateList.valueOf(Palette.ACCENT)
            progressBackgroundTintList = ColorStateList.valueOf(Palette.SURFACE_SOFT)
            thumbTintList = ColorStateList.valueOf(Palette.ACCENT)
            setPadding(0, context.dp(2f), 0, 0)
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, value: Int, fromUser: Boolean) {
                if (fromUser) onVolume(value / 100f)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        wrapper.addView(seek)
        return Triple(seek, mute, wrapper)
    }

    private fun buildOptionsCard(): LinearLayout {
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(context.dp(14f), context.dp(12f), context.dp(14f), context.dp(10f))
        }
        card.asCard()
        card.addView(label("EXECUÇÃO", 11f, Palette.MUTED, bold = true).apply { letterSpacing = 0.12f })

        val tempo = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(8f), 0, context.dp(4f))
        }
        tempo.addView(label("Andamento", 14f, Palette.TEXT, bold = true))
        tempo.addView(horizontalSpace())
        tempo.addView(pillButton("−") { changeBpm(-1) })
        bpmValue = context.pill("120", Palette.SURFACE_SOFT, Palette.ACCENT).apply {
            setPadding(context.dp(18f), context.dp(6f), context.dp(18f), context.dp(6f))
        }
        tempo.addView(bpmValue)
        tempo.addView(pillButton("+") { changeBpm(1) })
        card.addView(tempo)

        val loopRow = switchRow("Loop da seção") { enabled ->
            loopEnabled = enabled
            service?.setLoopEnabled(enabled)
        }
        loopSwitch = loopRow.second
        card.addView(loopRow.first)

        val countRow = switchRow("Contagem (count-in)") { enabled ->
            countInEnabled = enabled
            service?.setCountInEnabled(enabled)
        }
        countSwitch = countRow.second
        card.addView(countRow.first)
        return card
    }

    private fun switchRow(title: String, onChange: (Boolean) -> Unit): Pair<LinearLayout, SwitchCompat> {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(4f), 0, 0)
        }
        row.addView(label(title, 14f, Palette.TEXT_DIM))
        row.addView(horizontalSpace())
        val switch = SwitchCompat(context).apply {
            buttonTintList = stateList(Palette.ACCENT, Palette.MUTED)
            thumbTintList = stateList(Palette.ACCENT, Palette.MUTED)
            trackTintList = stateList(0x5500BFA5, Palette.SURFACE_SOFT)
        }
        switch.setOnCheckedChangeListener { _, checked ->
            if (!syncingControls) onChange(checked)
        }
        row.addView(switch)
        return row to switch
    }

    private fun buildTransport() {
        val bar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(context.dp(8f), context.dp(if (isLandscape) 4f else 8f), context.dp(8f), context.dp(if (isLandscape) 4f else 8f))
            background = context.rounded(Palette.SURFACE_RAISED, 24f, Palette.BORDER, 1f)
        }
        val previous = transportButton("◀◀", 20f, if (isLandscape) 44 else 52) { moveSong(-1) }
        val next = transportButton("▶▶", 20f, if (isLandscape) 44 else 52) { moveSong(1) }
        val stop = transportButton("■", 22f, if (isLandscape) 42 else 50) { service?.stop() }
        playButton = label("▶", if (isLandscape) 22f else 26f, Palette.BG, bold = true).apply {
            gravity = Gravity.CENTER
            background = context.rounded(Palette.ACCENT, 50f)
            clickable(this) { togglePlay() }
        }
        bar.addView(previous)
        bar.addView(horizontalSpace())
        bar.addView(playButton, LinearLayout.LayoutParams(
            context.dp(if (isLandscape) 52f else 64f),
            context.dp(if (isLandscape) 52f else 64f)
        ).apply {
            marginStart = context.dp(8f)
            marginEnd = context.dp(8f)
        })
        bar.addView(horizontalSpace())
        bar.addView(stop)
        bar.addView(horizontalSpace())
        bar.addView(next)
        addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(6f)
            bottomMargin = context.dp(8f)
        })
    }

    private fun transportButton(textValue: String, size: Float, sizeDp: Int, action: () -> Unit): TextView =
        label(textValue, size, Palette.TEXT, bold = true).apply {
            gravity = Gravity.CENTER
            background = context.rounded(Palette.SURFACE_SOFT, 50f)
            clickable(this) { action() }
            layoutParams = LinearLayout.LayoutParams(context.dp(sizeDp.toFloat()), context.dp(sizeDp.toFloat()))
        }

    private fun refreshLibrary(selectFirst: Boolean) {
        setlists = db.setlists()
        songs = if (activeSetlistId > 0L) db.setlistSongs(activeSetlistId) else db.songs()
        if (songs.isEmpty() && activeSetlistId > 0L) {
            activeSetlistId = 0L
            songs = db.songs()
        }
        val existing = selectedSong?.let { current -> songs.firstOrNull { it.id == current.id } }
        if (existing == null && selectFirst && songs.isNotEmpty()) {
            applySong(songs.first(), loadService = false)
        } else if (selectedSong != null) {
            val fresh = db.song(selectedSong!!.id)
            if (fresh != null) {
                selectedSong = fresh
                sections = db.sections(fresh.id)
                chords = db.chords(fresh.id)
                renderSongDetails()
            }
        }
        updateSetlistHeader()
    }

    private fun updateSetlistHeader() {
        val setlist = setlists.firstOrNull { it.id == activeSetlistId }
        setlistName.text = setlist?.name?.uppercase() ?: "TODAS AS MÚSICAS"
        metaCount.text = "${songs.size} músicas"
        val total = if (activeSetlistId > 0L) db.setlistDurationMs(activeSetlistId) else songs.sumOf { it.durationMs }
        metaDuration.text = formatMs(total)
    }

    private fun applySong(song: Song, loadService: Boolean, autoplay: Boolean = false) {
        selectedSong = song
        sections = db.sections(song.id)
        chords = db.chords(song.id)
        transposeSteps = 0
        bpm = song.bpm.coerceIn(20, 300)
        activeSectionId = null
        chordIndex = -1
        lastDuration = 0L
        renderSongDetails()
        if (loadService) {
            service?.setTransposeSteps(0)
            service?.loadSession(song, sections)
            if (autoplay) service?.play()
        }
        updateSetlistHeader()
    }

    private fun renderSongDetails() {
        val song = selectedSong ?: return
        songTitle.text = song.title
        renderSongMeta()
        stageNotes.text = if (song.stageNotes.isBlank()) "" else "Notas: ${song.stageNotes}"
        stageNotes.visibility = if (song.stageNotes.isBlank()) View.GONE else View.VISIBLE

        val duration = song.durationMs.coerceAtLeast(1L)
        lastDuration = duration
        timeline.setData(duration, sections)
        totalTime.text = formatMs(song.durationMs)
        elapsed.text = "0:00"
        bpmValue.text = bpm.toString()

        val firstSection = sections.firstOrNull()
        activeSectionId = null
        updateStage(firstSection, 0L)
        chordIndex = -1
        updateChords(0L)
        renderPlayState(service?.isPlaying() == true)
    }

    private fun renderSongMeta() {
        val song = selectedSong ?: return
        songSubtitle.text = buildString {
            if (song.artist.isNotBlank()) append(song.artist).append("  •  ")
            append("Tom ").append(displayedKey())
            append("  •  ").append(bpm).append(" BPM")
        }
    }

    private fun updateStage(active: Section?, position: Long) {
        val color = if (active != null) context.sectionColor(active.name) else Palette.SECTION_DEFAULT
        sectionCard.background = context.rounded(color, 24f, 0x33FFFFFF, 1f)
        sectionName.text = active?.name ?: "Sem seções"
        sectionInfo.text = if (active == null) {
            "Adicione marcadores na aba Marcadores"
        } else {
            val index = sections.indexOfFirst { it.id == active.id } + 1
            "${index} de ${sections.size}  •  ${formatMs(active.startMs)}"
        }
        nextSections.removeAllViews()
        val index = if (active == null) -1 else sections.indexOfFirst { it.id == active.id }
        sections.drop(index + 1).take(6).forEach { section ->
            nextSections.addView(sectionChip(section))
            nextSections.addView(spaceView(8f))
        }
        if (sections.isEmpty() || index == sections.lastIndex) {
            nextSections.addView(label("Fim do repertório", 12f, Palette.MUTED))
        }
    }

    private fun sectionChip(section: Section): TextView =
        label(section.name, 12f, Palette.TEXT, bold = true).apply {
            val color = context.sectionColor(section.name)
            setPadding(context.dp(13f), context.dp(8f), context.dp(13f), context.dp(8f))
            background = context.rounded(color, 12f, 0x44FFFFFF, 1f)
        }

    private fun updateChords(position: Long) {
        if (chords.isEmpty()) {
            currentChord.text = "—"
            keyPill.text = "Tom ${displayedKey()}"
            nextChords.removeAllViews()
            nextChords.addView(label("Sem cifras cadastradas", 12f, Palette.MUTED))
            return
        }
        val seconds = position / 1000.0
        val index = chords.indexOfLast { it.startSeconds <= seconds }
        val active = chords.getOrNull(index)
        val shift = baseTranspose() + transposeSteps
        currentChord.text = active?.let { Transpose.chord(it.noteFmt.ifBlank { it.note }, shift) } ?: "—"
        keyPill.text = "Tom ${displayedKey()}"
        transposePill.text = if (transposeSteps >= 0) "+$transposeSteps" else transposeSteps.toString()

        nextChords.removeAllViews()
        chords.drop(index + 1).take(5).forEach { chord ->
            nextChords.addView(
                label(Transpose.chord(chord.noteFmt.ifBlank { chord.note }, shift), 14f, Palette.ACCENT, bold = true).apply {
                    setPadding(context.dp(14f), context.dp(8f), context.dp(14f), context.dp(8f))
                    background = context.rounded(Palette.SURFACE_SOFT, 50f)
                }
            )
            nextChords.addView(spaceView(6f))
        }
        if (index < 0 && chords.isNotEmpty()) {
            val upcoming = chords.take(5)
            if (nextChords.childCount == 0) {
                upcoming.forEach { chord ->
                    nextChords.addView(
                        label(Transpose.chord(chord.noteFmt.ifBlank { chord.note }, shift), 14f, Palette.ACCENT, bold = true).apply {
                            setPadding(context.dp(14f), context.dp(8f), context.dp(14f), context.dp(8f))
                            background = context.rounded(Palette.SURFACE_SOFT, 50f)
                        }
                    )
                    nextChords.addView(spaceView(6f))
                }
            }
        }
    }

    private fun refreshPlaybackUi() {
        val live = service ?: return
        val song = selectedSong ?: return
        val position = live.position()
        val duration = live.duration().let { if (it > 0) it else song.durationMs }
        if (duration > 0 && duration != lastDuration) {
            lastDuration = duration
            timeline.setData(duration, sections)
            totalTime.text = formatMs(duration)
        }
        timeline.updatePosition(position)
        elapsed.text = formatMs(position)

        val active = sections.lastOrNull { it.startMs <= position }
            ?: sections.firstOrNull()
        if (active?.id != activeSectionId) {
            activeSectionId = active?.id
            updateStage(active, position)
        }

        if (chords.isNotEmpty()) {
            val seconds = position / 1000.0
            val index = chords.indexOfLast { it.startSeconds <= seconds }
            if (index != chordIndex) {
                chordIndex = index
                updateChords(position)
            }
        }

        val playing = live.isPlaying()
        if (playing != lastPlaying) renderPlayState(playing)
    }

    private fun renderPlayState(playing: Boolean) {
        lastPlaying = playing
        if (::playButton.isInitialized) playButton.text = if (playing) "❚❚" else "▶"
    }

    private fun togglePlay() {
        val live = service ?: return
        if (live.isPlaying()) live.pause() else live.play()
    }

    private fun moveSong(direction: Int) {
        val current = selectedSong ?: return
        val index = songs.indexOfFirst { it.id == current.id }
        if (index < 0) return
        val target = index + direction
        if (target !in songs.indices) {
            toast(if (direction < 0) "Primeira música do repertório" else "Última música do repertório")
            return
        }
        applySong(songs[target], loadService = true, autoplay = service?.isPlaying() == true)
    }

    private fun changeTranspose(delta: Int) {
        transposeSteps = (transposeSteps + delta).coerceIn(-12, 12)
        service?.setTransposeSteps(transposeSteps)
        service?.setPadKey(displayedKey())
        chordIndex = -2
        updateChords(service?.position() ?: 0L)
        keyPill.text = "Tom ${displayedKey()}"
        transposePill.text = if (transposeSteps >= 0) "+$transposeSteps" else transposeSteps.toString()
        renderSongMeta()
    }

    private fun changeBpm(delta: Int) {
        bpm = (bpm + delta).coerceIn(20, 300)
        bpmValue.text = bpm.toString()
        service?.setBpm(bpm)
        renderSongMeta()
    }

    private fun baseTranspose(): Int {
        val song = selectedSong ?: return 0
        return Transpose.keyDelta(song.originalKey, song.musicalKey)
    }

    private fun displayedKey(): String {
        val song = selectedSong ?: return "—"
        val base = song.musicalKey.ifBlank { song.originalKey }
        if (base.isBlank()) return "—"
        return Transpose.shiftKey(base, transposeSteps)
    }

    private fun syncControlsFromService() {
        val live = service ?: return
        syncingControls = true
        musicMuted = live.musicIsMuted()
        clickMuted = live.clickIsMuted()
        padMuted = live.padIsMuted()
        loopEnabled = live.loopIsEnabled()
        countInEnabled = live.countInIsEnabled()
        bpm = live.bpmValue()
        transposeSteps = live.transposeValue()
        if (::keyPill.isInitialized) {
            keyPill.text = "Tom ${displayedKey()}"
            transposePill.text = if (transposeSteps >= 0) "+$transposeSteps" else transposeSteps.toString()
            chordIndex = -2
            updateChords(live.position())
        }
        renderSongMeta()
        if (::musicSeek.isInitialized) {
            musicSeek.progress = (live.musicVolumeValue() * 100).toInt()
            clickSeek.progress = (live.clickVolumeValue() * 100).toInt()
            padSeek.progress = (live.padVolumeValue() * 100).toInt()
            renderMute(musicMute, musicMuted)
            renderMute(clickMute, clickMuted)
            renderMute(padMute, padMuted)
            renderBeatDot()
            if (::bpmValue.isInitialized) bpmValue.text = bpm.toString()
            if (::loopSwitch.isInitialized) loopSwitch.isChecked = loopEnabled
            if (::countSwitch.isInitialized) countSwitch.isChecked = countInEnabled
        }
        syncingControls = false
        renderPlayState(live.isPlaying())
    }

    private fun renderMute(button: TextView, muted: Boolean) {
        button.text = if (muted) "Mudo" else "Ativo"
        button.setTextColor(if (muted) Palette.DANGER else Palette.ACCENT)
    }

    private fun renderBeatDot() {
        if (!::beatDot.isInitialized) return
        beatDot.background = context.rounded(if (clickMuted) Palette.MUTED else Palette.BEAT_OFF, 50f)
    }

    private fun flashBeat(strong: Boolean) {
        if (!::beatDot.isInitialized) return
        if (clickMuted) {
            renderBeatDot()
            return
        }
        beatToken += 1
        val token = beatToken
        beatDot.background = context.rounded(if (strong) Palette.GOLD else Palette.ACCENT, 50f)
        handler.postDelayed({
            if (token == beatToken) renderBeatDot()
        }, 130L)
    }

    private fun openSongSheet() {
        val dialog = BottomSheetDialog(context)
        val sheet = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(context.dp(20f), context.dp(12f), context.dp(20f), context.dp(20f))
            background = context.rounded(Palette.SURFACE, 26f, Palette.BORDER, 1f)
        }
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(label("Repertório", 22f, Palette.TEXT, bold = true))
        header.addView(horizontalSpace())
        val total = label("", 12f, Palette.ACCENT, bold = true)
        header.addView(total)
        sheet.addView(header)
        val note = label("", 12f, Palette.GOLD).apply { maxLines = 2 }
        sheet.addView(note)

        val chipsRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        val chipsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, context.dp(10f), 0, context.dp(8f))
        }
        chipsScroll.addView(chipsRow)
        sheet.addView(chipsScroll)

        val list = LinearLayout(context).apply { orientation = VERTICAL }
        val listScroll = ScrollView(context).apply { addView(list) }
        sheet.addView(listScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        var localSetlistId = activeSetlistId
        lateinit var renderList: () -> Unit
        renderList = {
            list.removeAllViews()
            val items = if (localSetlistId > 0L) db.setlistSongs(localSetlistId) else db.songs()
            val setlist = setlists.firstOrNull { it.id == localSetlistId }
            total.text = "${items.size} músicas  •  ${formatMs(if (localSetlistId > 0L) db.setlistDurationMs(localSetlistId) else items.sumOf { it.durationMs })}"
            val setlistNote = setlist?.notes.orEmpty()
            note.text = setlistNote
            note.visibility = if (setlistNote.isBlank()) View.GONE else View.VISIBLE
            if (items.isEmpty()) {
                list.addView(label("Nenhuma música neste repertório.", 14f, Palette.MUTED).apply {
                    setPadding(0, context.dp(20f), 0, 0)
                })
            }
            items.forEachIndexed { index, item ->
                val isCurrent = item.id == selectedSong?.id
                val row = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.dp(10f), context.dp(10f), context.dp(10f), context.dp(10f))
                    background = context.rounded(
                        if (isCurrent) Palette.SURFACE_RAISED else Palette.SURFACE_SOFT,
                        14f,
                        if (isCurrent) Palette.ACCENT else null,
                        1f
                    )
                    clickable(this) {
                        activeSetlistId = localSetlistId
                        songs = if (localSetlistId > 0L) db.setlistSongs(localSetlistId) else db.songs()
                        updateSetlistHeader()
                        applySong(item, loadService = true, autoplay = service?.isPlaying() == true)
                        dialog.dismiss()
                    }
                }
                val number = label("${index + 1}", 12f, if (isCurrent) Palette.ACCENT else Palette.MUTED, bold = true).apply {
                    gravity = Gravity.CENTER
                }
                row.addView(number, LinearLayout.LayoutParams(context.dp(28f), LinearLayout.LayoutParams.WRAP_CONTENT))
                val info = LinearLayout(context).apply { orientation = VERTICAL }
                info.addView(label(item.title, 15f, Palette.TEXT, bold = true).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                info.addView(label(
                    buildString {
                        if (item.artist.isNotBlank()) append(item.artist).append("  •  ")
                        append("Tom ").append(item.musicalKey.ifBlank { item.originalKey }.ifBlank { "—" })
                        append("  •  ").append(item.bpm).append(" BPM")
                    },
                    11f,
                    Palette.MUTED
                ).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                row.addView(info, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(label(formatMs(item.durationMs), 11f, Palette.MUTED))
                list.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = context.dp(6f)
                })
            }
        }
        lateinit var renderChips: () -> Unit
        renderChips = {
            chipsRow.removeAllViews()
            fun addChip(id: Long, title: String) {
                val selected = localSetlistId == id
                val chip = label(title, 12f, if (selected) Palette.BG else Palette.TEXT_DIM, bold = selected).apply {
                    setPadding(context.dp(13f), context.dp(7f), context.dp(13f), context.dp(7f))
                    background = context.rounded(if (selected) Palette.ACCENT else Palette.SURFACE_SOFT, 50f)
                    clickable(this) {
                        localSetlistId = id
                        renderChips()
                        renderList()
                    }
                }
                chipsRow.addView(chip)
                chipsRow.addView(spaceView(6f))
            }
            addChip(0L, "Todas")
            setlists.forEach { addChip(it.id, it.name) }
        }
        renderChips()
        renderList()
        dialog.setContentView(sheet)
        dialog.show()
    }

    private fun addBlock(view: View, topMargin: Float, column: LinearLayout = leftColumn) {
        column.addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            this.topMargin = context.dp(topMargin)
        })
    }

    private fun label(textValue: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(context).apply {
            text = textValue
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
        }

    private fun pillButton(textValue: String, action: () -> Unit): TextView =
        label(textValue, 13f, Palette.TEXT, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(context.dp(12f), context.dp(7f), context.dp(12f), context.dp(7f))
            background = context.rounded(Palette.SURFACE_SOFT, 50f, Palette.BORDER, 1f)
            clickable(this) { action() }
        }

    private fun spaceView(sizeDp: Float): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(context.dp(sizeDp), 1)
    }

    private fun horizontalSpace(): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
    }

    private fun toast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        service?.setListener(null)
        if (bound) {
            runCatching { context.unbindService(connection) }
            bound = false
        }
        super.onDetachedFromWindow()
    }
}


