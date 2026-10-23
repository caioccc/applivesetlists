package com.livesetlists.nativeapp

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.io.File

class MarkerEditorView(context: Context, private val db: LocalDb) : LinearLayout(context) {
    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var playerSongId: Long? = null
    private var prepared = false
    private var startWhenPrepared = false
    private var currentSong: Song? = null
    private var currentSections: List<Section> = emptyList()
    private var durationMs = 60_000L
    private var updatingSpinner = false

    private lateinit var songSpinner: Spinner
    private lateinit var badge: TextView
    private lateinit var status: TextView
    private lateinit var playButton: Button
    private lateinit var timeLabel: TextView
    private lateinit var timeline: SectionTimelineView
    private lateinit var sectionsList: LinearLayout
    private lateinit var addButton: Button
    private lateinit var restoreButton: Button

    var onChanged: (() -> Unit)? = null

    private val ticker = object : Runnable {
        override fun run() {
            val active = player
            if (active != null && prepared && playerSongId == currentSong?.id) {
                val position = runCatching { active.currentPosition.toLong() }.getOrDefault(0L)
                timeline.updatePosition(position)
                timeLabel.text = "${formatMs(position)} / ${formatMs(durationMs)}"
            }
            handler.postDelayed(this, 200L)
        }
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(Palette.BG)
        setPadding(context.dp(16f), context.dp(12f), context.dp(16f), context.dp(12f))
        buildUi()
        refresh()
    }

    fun refresh() {
        val songs = db.songs()
        if (songs.isEmpty()) {
            currentSong = null
            currentSections = emptyList()
            releasePlayer()
            songSpinner.adapter = ArrayAdapter(
                context,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("Nenhuma música")
            )
            badge.visibility = View.GONE
            status.text = "Baixe ou importe uma música para editar as marcações."
            addButton.isEnabled = false
            sectionsList.removeAllViews()
            sectionsList.addView(hint("Nenhuma seção cadastrada."))
            return
        }
        val selectedId = currentSong?.id
        updatingSpinner = true
        songSpinner.adapter = ArrayAdapter(
            context,
            android.R.layout.simple_spinner_dropdown_item,
            songs.map { it.title }
        )
        val index = songs.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 } ?: 0
        songSpinner.setSelection(index, false)
        updatingSpinner = false
        addButton.isEnabled = true
        selectSong(songs[index])
    }

    fun stopPlayback() {
        releasePlayer()
        timeline.updatePosition(0L)
        timeLabel.text = "00:00 / ${formatMs(durationMs)}"
        updateTransport()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(ticker)
        releasePlayer()
        super.onDetachedFromWindow()
    }

    private fun buildUi() {
        addView(TextView(context).apply {
            text = "Editor de marcações"
            setTextColor(Palette.GOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.04f
        })

        songSpinner = Spinner(context)
        songSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (updatingSpinner) return
                db.songs().getOrNull(position)?.let { selectSong(it) }
            }
        }
        addView(songSpinner, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(6f)
        })

        badge = TextView(context).apply {
            text = "EDIÇÕES LOCAIS PRESERVADAS"
            setTextColor(Palette.BG)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.08f
            setPadding(context.dp(9f), context.dp(4f), context.dp(9f), context.dp(4f))
            background = context.rounded(Palette.GOLD, 50f)
            visibility = View.GONE
        }
        addView(badge, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(6f)
        })

        val transport = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        playButton = Button(context).apply {
            text = "Tocar"
            isAllCaps = false
            setTextColor(Palette.BG)
            backgroundTintList = ColorStateList.valueOf(Palette.ACCENT)
            minHeight = 0
            minimumHeight = 0
            setPadding(context.dp(14f), context.dp(7f), context.dp(14f), context.dp(7f))
            setOnClickListener { togglePlayback() }
        }
        transport.addView(playButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        timeLabel = TextView(context).apply {
            setTextColor(Palette.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.MONOSPACE
            text = "00:00 / 01:00"
        }
        transport.addView(timeLabel, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = context.dp(12f)
        })
        addView(transport, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(10f)
        })

        timeline = SectionTimelineView(context).apply {
            onSeek = { position -> seekTo(position) }
            onMarkerMoved = { section, startMs -> moveMarker(section, startMs) }
        }
        addView(timeline, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(44f)).apply {
            topMargin = context.dp(8f)
        })
        addView(hint("Toque na linha para navegar. Arraste um ponto para mover o início da seção."))

        val actions = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        addButton = actionButton("Adicionar seção") { addSectionAtCurrent() }
        actions.addView(addButton, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = context.dp(6f)
        })
        actions.addView(actionButton("Editar dados") { editMetadata() }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(actions, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(10f)
        })

        status = TextView(context).apply {
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setLineSpacing(0f, 1.15f)
        }
        addView(status, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(8f)
        })

        restoreButton = Button(context).apply {
            text = "Restaurar do desktop"
            isAllCaps = false
            setTextColor(Palette.GOLD)
            backgroundTintList = ColorStateList.valueOf(Palette.SURFACE)
            minHeight = 0
            minimumHeight = 0
            setPadding(context.dp(12f), context.dp(6f), context.dp(12f), context.dp(6f))
            visibility = View.GONE
            setOnClickListener { confirmRestore() }
        }
        addView(restoreButton, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(6f)
        })

        sectionsList = LinearLayout(context).apply { orientation = VERTICAL }
        addView(ScrollView(context).apply {
            addView(sectionsList)
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = context.dp(8f)
        })
    }

    private fun selectSong(song: Song) {
        if (currentSong?.id != song.id) {
            releasePlayer()
            currentSong = song
            currentSections = emptyList()
            durationMs = durationFor(song, emptyList())
            timeline.updatePosition(0L)
            timeLabel.text = "00:00 / ${formatMs(durationMs)}"
        } else {
            currentSong = song
        }
        reloadSections()
    }

    private fun reloadSections() {
        val song = currentSong ?: return
        currentSections = db.sections(song.id)
        durationMs = maxOf(durationFor(song, currentSections), preparedDuration())
        timeline.setData(durationMs, currentSections)
        val position = runCatching { player?.currentPosition?.toLong() }.getOrNull() ?: 0L
        timeline.updatePosition(position)
        timeLabel.text = "${formatMs(position)} / ${formatMs(durationMs)}"
        renderSections()
        updateTransport()
        updateState()
    }

    private fun preparedDuration(): Long {
        if (!prepared || playerSongId != currentSong?.id) return 0L
        return runCatching { player?.duration?.toLong() ?: 0L }.getOrDefault(0L)
    }

    private fun durationFor(song: Song, sections: List<Section>): Long {
        val lastMarker = sections.maxOfOrNull { it.startMs + 1_000L } ?: 0L
        val base = if (song.durationMs > 0L) song.durationMs else 60_000L
        return maxOf(base, lastMarker, 1L)
    }

    private fun renderSections() {
        sectionsList.removeAllViews()
        if (currentSections.isEmpty()) {
            sectionsList.addView(hint("Nenhuma seção cadastrada. Adicione a primeira no tempo atual."))
            return
        }
        val song = currentSong ?: return
        currentSections.forEach { section ->
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(context.dp(10f), context.dp(11f), context.dp(10f), context.dp(11f))
                background = context.rounded(Palette.SURFACE, 12f, Palette.BORDER, 1f)
                setOnClickListener { editSection(song, section) }
            }
            val dot = View(context).apply { background = context.rounded(sectionColorCompat(section.name), 50f) }
            row.addView(dot, LayoutParams(context.dp(10f), context.dp(10f)).apply {
                marginEnd = context.dp(10f)
            })
            row.addView(TextView(context).apply {
                text = section.name
                setTextColor(Palette.TEXT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            row.addView(TextView(context).apply {
                text = formatMs(section.startMs)
                setTextColor(Palette.ACCENT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
            })
            sectionsList.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(6f)
            })
        }
    }

    private fun updateState() {
        val song = currentSong
        if (song == null) {
            badge.visibility = View.GONE
            restoreButton.visibility = View.GONE
            return
        }
        badge.visibility = if (song.hasLocalEdits) View.VISIBLE else View.GONE
        restoreButton.visibility = if (song.hasLocalEdits && song.syncId.isNotBlank()) View.VISIBLE else View.GONE
        status.text = if (song.syncId.isBlank()) {
            "Música local. As edições ficam salvas neste aparelho."
        } else {
            "Sincronizada. As edições são locais e não serão sobrescritas pelo desktop."
        }
    }

    private fun updateTransport() {
        val active = player
        playButton.text = when {
            active == null -> "Tocar"
            !prepared -> "Carregando..."
            runCatching { active.isPlaying }.getOrDefault(false) -> "Pausar"
            else -> "Tocar"
        }
    }

    private fun togglePlayback() {
        val song = currentSong ?: return
        val active = player
        if (active == null || playerSongId != song.id) {
            preparePlayer(song, startWhenReady = true)
            return
        }
        if (!prepared) {
            startWhenPrepared = true
            updateTransport()
            return
        }
        if (runCatching { active.isPlaying }.getOrDefault(false)) {
            runCatching { active.pause() }
        } else {
            if (runCatching { active.currentPosition.toLong() }.getOrDefault(0L) >= durationMs) {
                runCatching { active.seekTo(0) }
            }
            runCatching { active.start() }
        }
        updateTransport()
    }

    private fun preparePlayer(song: Song, startWhenReady: Boolean) {
        releasePlayer()
        val file = File(song.path)
        if (!file.exists()) {
            toast("Arquivo de áudio não encontrado.")
            return
        }
        val media = MediaPlayer()
        try {
            media.setDataSource(file.absolutePath)
        } catch (error: Exception) {
            runCatching { media.release() }
            toast("Não foi possível abrir o áudio: ${error.message}")
            return
        }
        startWhenPrepared = startWhenReady
        media.setOnPreparedListener { ready ->
            if (player !== ready) return@setOnPreparedListener
            prepared = true
            val actualDuration = runCatching { ready.duration.toLong() }.getOrDefault(0L)
            if (actualDuration > 0L) {
                db.updateSongDuration(song.id, actualDuration)
                durationMs = maxOf(durationMs, actualDuration)
                timeline.setData(durationMs, currentSections)
            }
            if (startWhenPrepared) {
                runCatching { ready.start() }
                startWhenPrepared = false
            }
            updateTransport()
        }
        media.setOnCompletionListener {
            if (player === it) {
                startWhenPrepared = false
                timeline.updatePosition(durationMs)
                timeLabel.text = "${formatMs(durationMs)} / ${formatMs(durationMs)}"
                updateTransport()
            }
        }
        media.setOnErrorListener { _, _, _ ->
            toast("Não foi possível tocar o áudio.")
            releasePlayer()
            updateTransport()
            true
        }
        player = media
        playerSongId = song.id
        prepared = false
        media.prepareAsync()
        updateTransport()
    }

    private fun releasePlayer() {
        handler.removeCallbacks(ticker)
        player?.let { media ->
            runCatching { if (media.isPlaying) media.stop() }
            runCatching { media.reset() }
            runCatching { media.release() }
        }
        player = null
        playerSongId = null
        prepared = false
        startWhenPrepared = false
        if (::playButton.isInitialized) updateTransport()
    }

    private fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceIn(0L, durationMs)
        val active = player
        if (active != null && prepared && playerSongId == currentSong?.id) {
            runCatching { active.seekTo(clamped.toInt()) }
        }
        timeline.updatePosition(clamped)
        timeLabel.text = "${formatMs(clamped)} / ${formatMs(durationMs)}"
    }

    private fun addSectionAtCurrent() {
        val song = currentSong ?: return
        val layout = dialogLayout()
        val name = EditText(context).apply {
            hint = "Intro, Verso, Refrão..."
            setTextColor(Palette.TEXT)
        }
        val time = EditText(context).apply {
            hint = "Início (mm:ss)"
            setText(formatMs(currentPosition()))
            setTextColor(Palette.ACCENT)
            inputType = InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME
        }
        layout.addView(name)
        layout.addView(time)
        AlertDialog.Builder(context)
            .setTitle("Nova seção")
            .setView(layout)
            .setPositiveButton("Salvar") { _, _ ->
                val startMs = parseTimeMs(time.text.toString())
                if (startMs == null) {
                    toast("Tempo inválido. Use mm:ss.")
                } else {
                    db.addSection(song.id, name.text.toString().ifBlank { "Seção" }, startMs, null)
                    refreshAfterEdit(song.id)
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun editSection(song: Song, section: Section) {
        val layout = dialogLayout()
        val name = EditText(context).apply {
            setText(section.name)
            hint = "Nome da seção"
            setTextColor(Palette.TEXT)
        }
        val time = EditText(context).apply {
            setText(formatMs(section.startMs))
            hint = "Início (mm:ss)"
            setTextColor(Palette.ACCENT)
            inputType = InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME
        }
        layout.addView(name)
        layout.addView(time)
        AlertDialog.Builder(context)
            .setTitle("Editar seção")
            .setView(layout)
            .setPositiveButton("Salvar") { _, _ ->
                val startMs = parseTimeMs(time.text.toString())
                if (startMs == null) {
                    toast("Tempo inválido. Use mm:ss.")
                } else {
                    db.updateSection(section.id, name.text.toString().ifBlank { section.name }, startMs, section.endMs)
                    refreshAfterEdit(song.id)
                }
            }
            .setNeutralButton("Excluir") { _, _ ->
                db.deleteSection(section.id)
                refreshAfterEdit(song.id)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun editMetadata() {
        val song = currentSong ?: return
        val layout = dialogLayout()
        val title = EditText(context).apply {
            setText(song.title)
            hint = "Título"
            setTextColor(Palette.TEXT)
        }
        val artist = EditText(context).apply {
            setText(song.artist)
            hint = "Artista"
            setTextColor(Palette.TEXT)
        }
        val bpm = EditText(context).apply {
            setText(song.bpm.toString())
            hint = "BPM"
            inputType = InputType.TYPE_CLASS_NUMBER
            setTextColor(Palette.TEXT)
        }
        val key = EditText(context).apply {
            setText(song.musicalKey)
            hint = "Tom"
            setTextColor(Palette.TEXT)
        }
        val notes = EditText(context).apply {
            setText(song.stageNotes)
            hint = "Notas de palco"
            setTextColor(Palette.GOLD)
            minLines = 2
            gravity = Gravity.TOP
        }
        listOf(title, artist, bpm, key, notes).forEach { layout.addView(it) }
        AlertDialog.Builder(context)
            .setTitle("Editar música")
            .setView(ScrollView(context).apply { addView(layout) })
            .setPositiveButton("Salvar") { _, _ ->
                db.updateSong(
                    song.id,
                    title.text.toString(),
                    artist.text.toString(),
                    bpm.text.toString().toIntOrNull() ?: 120,
                    key.text.toString(),
                    notes.text.toString()
                )
                refreshAfterEdit(song.id)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun confirmRestore() {
        val song = currentSong ?: return
        AlertDialog.Builder(context)
            .setTitle("Restaurar do desktop")
            .setMessage("As edições locais de metadados, seções e cifras serão liberadas. Sincronize em seguida para buscar a versão do desktop.")
            .setPositiveButton("Restaurar") { _, _ ->
                db.clearLocalModifications(song.id)
                toast("Edições locais liberadas. Sincronize para restaurar do desktop.")
                refreshAfterEdit(song.id)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun moveMarker(section: Section, startMs: Long) {
        db.updateSection(section.id, section.name, startMs, section.endMs)
        reloadSections()
        onChanged?.invoke()
    }

    private fun refreshAfterEdit(songId: Long) {
        onChanged?.invoke()
        db.songs().firstOrNull { it.id == songId }?.let { currentSong = it }
        refresh()
    }

    private fun currentPosition(): Long {
        if (!prepared || playerSongId != currentSong?.id) return 0L
        return runCatching { player?.currentPosition?.toLong() }.getOrNull() ?: 0L
    }

    private fun dialogLayout(): LinearLayout = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(context.dp(20f), context.dp(4f), context.dp(20f), context.dp(4f))
    }

    private fun hint(text: String): TextView = TextView(context).apply {
        this.text = text
        setTextColor(Palette.MUTED)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setPadding(0, context.dp(6f), 0, context.dp(6f))
    }

    private fun actionButton(text: String, onClick: () -> Unit): Button = Button(context).apply {
        this.text = text
        isAllCaps = false
        setTextColor(Palette.TEXT)
        backgroundTintList = ColorStateList.valueOf(Palette.SURFACE)
        minHeight = 0
        minimumHeight = 0
        setPadding(context.dp(10f), context.dp(7f), context.dp(10f), context.dp(7f))
        setOnClickListener { onClick() }
    }

    private fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()

    private fun parseTimeMs(value: String): Long? {
        val parts = value.trim().split(":")
        if (parts.isEmpty() || parts.size > 3) return null
        var total = 0L
        for (part in parts) {
            val number = part.trim().toLongOrNull() ?: return null
            if (number < 0) return null
            total = total * 60 + number
        }
        return total * 1000
    }

    private fun sectionColorCompat(name: String): Int = android.graphics.Color.parseColor(
        when {
            name.lowercase().contains("intro") -> "#0891B2"
            name.lowercase().contains("verso") -> "#2563EB"
            name.lowercase().contains("refrão") || name.lowercase().contains("refrao") -> "#DC2626"
            name.lowercase().contains("pré") || name.lowercase().contains("pre") -> "#CA8A04"
            name.lowercase().contains("ponte") -> "#9333EA"
            name.lowercase().contains("interl") -> "#0891B2"
            name.lowercase().contains("solo") -> "#EA580C"
            name.lowercase().contains("final") || name.lowercase().contains("outro") -> "#475569"
            else -> "#64748B"
        }
    )
}
